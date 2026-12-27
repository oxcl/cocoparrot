// Stands between the microphone and a model that hears everything (call.js): it gets nothing while only it speaks itself, hears the user clearly as soon
// as they speak into it, and doesn't hear other people for longer than it takes to know their voice.
import { ALIKE, UNSURE, whose } from "./embed.js";
import { Into } from "./into.js";
import { note } from "./record.js";
import { join } from "./sound.js";

/** After so much silence it is another breath, perhaps of somebody else. */
const RESTED_MS = 1500;
const PAUSE_MS = 100;
/** The voice is told from the last pieces of 10 ms, again after so many with speech, or at a pause after fewer. */
const LATEST_PIECES = 250;
const FRESH_PIECES = 60;
const FEWEST_PIECES = 12;
/** While it still sounds, the phone distorts the voice of whoever speaks into it: that much after the pause is left out too. */
const DISTORTED_PIECES = 20;
/** A word that short doesn't tell whose it is. This much of it after the pause is enough. */
const WORD_PIECES = 15;
/** While somebody else has been speaking, so much tells that it is them again. */
const AGAIN_SECONDS = 0.5;
const OTHER = 0.05;
/** Words that are written down so soon after somebody spoke into it are what they said. */
const WRITTEN_MS = 4000;
/** For so long after somebody else spoke, nothing passes before it is known that it is the user. So many pieces are kept for then. */
const WARY_MS = 15_000;
const HELD_PIECES = 200;

export class Guard {
	#options;
	#into;
	#breath = []; // the last pieces of what is being said
	#clean = Infinity; // how many of the next pieces are from after the pause
	#speech = 0; // how many pieces with speech are in it
	#fresh = 0; // so many of them since the voice was found out
	#heard; // { seconds, alikeness }
	#asking = false;
	#shut = false; // whether what is said is kept from it
	#held = []; // what the user said meanwhile, if it is them
	#over = false; // whether it was begun while the model spoke, which distorts it
	#stranger = -Infinity; // when somebody else spoke last
	#asked = false; // whether the user said something that has no answer yet
	#before = false; // the same, before this breath
	#spokenInto = -Infinity; // when somebody spoke into it last
	#words = false; // whether it wrote down words since somebody spoke into it

	/** `me`: the user's voice, a promise, if it is known; `embed`: finds the voice in some sound; `quiet()`: for how long nobody spoke; `voice`: what the
	 *  model says (call.js); `send(pieces)`: to the model; `onInterrupted()`: the user spoke into it; `onStranger()`: somebody else speaks. */
	constructor(options) {
		this.#options = options;
		const { voice, quiet } = options;
		this.#into = new Into({
			quiet,
			saying: () => voice.saying,
			paused: () => voice.paused,
			user: () => this.#heard,
			words: () => this.#words,
			onSpokenInto: () => {
				this.#words = false;
				this.#spokenInto = performance.now();
				this.#begin();
				this.#over = true;
				voice.pause();
			},
			onSomebody: (_, since) => (this.#clean = Math.max(1, since - DISTORTED_PIECES)),
			onInterrupted: () => this.#interrupted(),
			onNobody: () => {
				if (this.#speech >= WORD_PIECES && !this.#shut) this.#interrupted();
				else voice.goOn();
			},
		});
	}

	hear(piece) {
		const { quiet, send } = this.#options;
		const pieces = this.#into.hear(piece);
		if (!pieces) return send([new Int16Array(piece.length)]);
		if (quiet() > RESTED_MS && this.#breath.length && !this.#options.voice.paused) this.#begin();
		const clean = pieces.slice(-this.#clean);
		this.#clean = Infinity;
		this.#breath.push(...clean);
		if (this.#breath.length > LATEST_PIECES) this.#breath.splice(0, this.#breath.length - LATEST_PIECES);
		if (quiet() < PAUSE_MS) {
			this.#speech += clean.length;
			this.#fresh += clean.length;
			if (!this.#shut) this.#asked = true;
		}
		void this.#recognise();
		if (!this.#shut) return send(pieces);
		this.#held.push(...pieces);
		this.#held.splice(0, this.#held.length - HELD_PIECES);
		send([new Int16Array(piece.length)]);
	}
	/** The model begins to speak: false if that can only be an answer to somebody else. */
	mayAnswer() {
		const may = this.#asked || performance.now() - this.#stranger > WARY_MS;
		this.#asked = this.#before = false;
		return may;
	}
	/** The model wrote down words of the user. */
	wrote() {
		this.#words = true;
		const { voice } = this.#options;
		if (!this.#shut && voice.saying && performance.now() - this.#spokenInto < WRITTEN_MS) this.#interrupted();
	}

	#begin() {
		this.#breath = [];
		this.#speech = this.#fresh = 0;
		this.#heard = undefined;
		this.#over = false;
		this.#held = [];
		this.#before = this.#asked;
		this.#shut = !!this.#options.me && performance.now() - this.#stranger < WARY_MS;
	}
	#interrupted() {
		this.#spokenInto = -Infinity;
		this.#asked = true;
		// What was spoken into it is distorted: from here on the voice is clear.
		this.#breath = [];
		this.#speech = this.#fresh = 0;
		this.#shut = false;
		this.#options.onInterrupted();
	}
	async #recognise() {
		const { me, embed, quiet, onUnknown } = this.#options;
		if (this.#asking || this.#fresh < (quiet() < PAUSE_MS ? FRESH_PIECES : FEWEST_PIECES)) return;
		if (!me) return void (this.#heard = { seconds: this.#speech / 100, alikeness: 1 });
		const breath = this.#breath;
		this.#fresh = 0;
		this.#asking = true;
		try {
			const { seconds, voice } = await embed(join(breath));
			const mine = await me;
			const alikeness = voice ? voice.reduce((sum, v, i) => sum + v * mine[i], 0) : 0;
			note("voice", { seconds, alikeness, shut: this.#shut });
			if (breath === this.#breath) this.#know({ seconds, alikeness });
		} catch (e) {
			onUnknown(e.message);
		} finally {
			this.#asking = false;
		}
	}
	#know(heard) {
		const { voice, send, onStranger } = this.#options;
		this.#heard = heard;
		const { is } = whose(heard, heard.seconds);
		if (is === "You" || (is && heard.alikeness >= ALIKE - UNSURE)) {
			if (is === "You") this.#stranger = -Infinity;
			if (!this.#shut) return;
			this.#shut = false;
			this.#asked = true;
			send(this.#held.splice(0));
		} else if (!is || (this.#shut && heard.seconds >= AGAIN_SECONDS && heard.alikeness < OTHER)) {
			// A distorted voice can be the user's after all: that keeps out only this breath.
			if (!this.#over) this.#stranger = performance.now();
			if (!this.#shut) note("stranger");
			this.#shut = true;
			this.#held = [];
			this.#asked = this.#before;
			voice.goOn();
			onStranger();
		}
	}
}
