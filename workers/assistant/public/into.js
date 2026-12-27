// Notices when somebody speaks into what the assistant says, and whether it was only the assistant's own voice.
import { alikeSounds, isSame, LATEST_SECONDS } from "./echo.js";
import { ALIKE } from "./embed.js";
import { note } from "./record.js";
import { join, loud, RATE } from "./sound.js";

/** While the assistant speaks, the phone takes its voice out of the sound almost wholly, and with it the likeness of the user's own, so only
 *  loudness tells that somebody speaks: this many pieces of 10 ms among the last ones, this loud beside the user's usual loudness. */
const LOUD_PIECES = 10;
const AMONG_PIECES = 20;
/** Its own voice, where the phone leaves something of it, is told by its sound: from so many pieces, again after so many. */
const COMPARED_PIECES = 30;
const COMPARED_EVERY = 5;
/** After it sounded like its own voice that recently, so many comparisons in a row have to say otherwise. */
const DOUBT_PIECES = 40;
const DOUBT_TIMES = 3;
/** Then it pauses, which settles it: its own voice is gone from the microphone 0.2 s later, whoever speaks goes on. From and to so many pieces
 *  after the pause, so many have to be this loud. */
const GONE_PIECES = 25;
const SETTLED_PIECES = 50;
const HEARD_PIECES = 5;
const HEARD_LEAST = 150;
/** Whoever listens gets silence while only the assistant speaks. When somebody speaks into it, they get so many pieces of what was before. */
const HELD_PIECES = 50;
const LOUD_SHARE = 0.4;
const LOUD_LEAST = 350;
const LOUD_MOST = 900;
const USUAL = 1500;
/** It goes on if nobody says anything for this long. */
const NOBODY_MS = 900;
/** So much of the user's voice is enough to stop it for good. */
const SURE_SECONDS = 0.6;

export class Into {
	#options;
	#usual = USUAL; // how loud the user is
	#last = []; // how loud the last pieces were, while the assistant speaks
	#held = []; // the last pieces, while it does
	#compared = 0; // so many pieces ago
	#alike = Infinity; // so many pieces ago it was its own voice
	#others = 0; // so many comparisons since said otherwise
	#paused; // { pieces, loud }: since it paused, while it isn't known whether that was for itself
	#answer; // the one somebody spoke into
	#settled = false; // whether it is known who that was

	/** `quiet()`: for how long nobody spoke; `saying()`: what the assistant says aloud now, if anything, and whether it is `paused()`; `user()`: how
	 *  much of a voice was heard since, { seconds, alikeness }; `words()`: whether there are words. `onSpokenInto()`: somebody speaks meanwhile;
	 *  `onSomebody(skipped, since)`: it wasn't its own voice, and what is given back now begins with so many pieces from before; so many are from after the pause; `onInterrupted()`: it is the
	 *  user; `onNobody()`: it was nothing. */
	constructor(options) {
		this.#options = options;
	}

	/** Takes a piece of 10 ms and gives back what is to be listened to: nothing if only the assistant speaks. */
	hear(piece) {
		return this.#onlyIt(piece) ? undefined : [...this.#held.splice(0), piece];
	}

	#onlyIt(piece) {
		const { quiet, saying, paused, user, words, onSpokenInto, onInterrupted, onNobody } = this.#options;
		const answer = saying();
		const loudness = loud(piece);
		if (!answer) {
			if (loudness > 150) this.#usual += (loudness - this.#usual) * 0.005;
			this.#last = [];
			this.#paused = undefined;
			// The user may have begun just before it was over.
			this.#held.splice(0, this.#held.length - AMONG_PIECES);
			return false;
		}
		// It went on after somebody else had spoken.
		if (this.#answer === answer && !this.#settled && !paused()) this.#answer = undefined;
		if (this.#answer === answer && this.#paused) return this.#wasItself(piece, loudness);
		if (this.#answer !== answer) {
			this.#last.push(loudness);
			if (this.#last.length > AMONG_PIECES) this.#last.shift();
			const least = Math.min(LOUD_MOST, Math.max(LOUD_LEAST, this.#usual * LOUD_SHARE));
			this.#held.push(piece);
			if (this.#held.length > HELD_PIECES) this.#held.shift();
			this.#compared++;
			this.#alike++;
			if (this.#last.filter((l) => l >= least).length < LOUD_PIECES || this.#compared < COMPARED_EVERY) return true;
			this.#compared = 0;
			const heard = join(this.#held.slice(-COMPARED_PIECES));
			const alikeness = alikeSounds(heard, answer.last(heard.length / RATE + LATEST_SECONDS));
			note("compared", { alikeness });
			if (isSame(alikeness)) {
				this.#alike = this.#others = 0;
				return true;
			}
			if (++this.#others < DOUBT_TIMES && this.#alike < DOUBT_PIECES) return true;
			this.#others = 0;
			this.#answer = answer;
			this.#settled = false;
			this.#last = [];
			this.#paused = { pieces: 0, loud: 0 };
			note("spoken into", { least });
			onSpokenInto();
			return true;
		}
		if (!this.#settled) {
			const heard = user();
			if (heard?.seconds >= SURE_SECONDS && heard.alikeness >= ALIKE) {
				this.#settled = true;
				note("interrupted", { alikeness: heard.alikeness });
				onInterrupted();
			} else if (quiet() > NOBODY_MS && !words()) {
				this.#answer = undefined;
				note("nobody");
				onNobody();
			}
		}
		return false;
	}
	/** After it paused: whether it had only heard itself, or that isn't known yet. */
	#wasItself(piece, loudness) {
		const paused = this.#paused;
		if (++paused.pieces > GONE_PIECES && loudness >= HEARD_LEAST) paused.loud++;
		const heard = paused.loud >= HEARD_PIECES;
		if (!heard && paused.pieces < SETTLED_PIECES) {
			this.#held.push(piece);
			return true;
		}
		this.#paused = undefined;
		if (!heard && this.#alike < DOUBT_PIECES) {
			note("itself");
			this.#held = [];
			this.#answer = undefined;
			this.#options.onNobody();
			return true;
		}
		// Somebody, or a word so short that it was over by then.
		note("somebody", { heard });
		this.#options.onSomebody(Math.max(0, this.#held.length + 1 - paused.pieces - AMONG_PIECES), paused.pieces);
		return false;
	}
}
