// Scribe v3 Live: the microphone goes straight to ElevenLabs, and the words come back while someone speaks. Whether it is the user
// who speaks is found out here, from the same sound.
import { alikeSounds, isSame, LATEST_SECONDS } from "./echo.js";
import { alike } from "./embed.js";
import { note } from "./record.js";
import { join, loud, pack, RATE } from "./sound.js";

const LANGUAGES = ["en", "fa", "hy", "de", "ru"];
const LAST_WORDS_MS = 3000;
/** Longer than this nobody waits to learn who spoke. */
const SPEAKERS_MS = 3000;
/** From how alike a voice on it is the user's. Two people came to 0.39 at most, the same one to 0.46 at least; short speech comes out lower. */
const ALIKE = 0.35;
/** After this much silence Scribe ends a sentence, whatever it thinks. */
const LONGEST_MS = 1200;
/** Less speech than this doesn't tell whose it is. */
const ENOUGH_SECONDS = 1.2;
/** From so little it may come out that much lower than it is. */
const UNSURE = 0.12;
const KEPT_SECONDS = 90;
/** So much is as good as more. */
const PLENTY_SECONDS = 2.5;
/** Silence after which it is asked whether the sentence is over; and the same for words that don't change, as others may be talking. */
const PAUSE_MS = 100;
const STILL_MS = 400;
/** At a pause Scribe gets this much silence at once: it counts silence in sound, not in time, and holds the last words back until then. */
const HURRY_MS = 500;
const HURRY_AFTER_MS = 250;
/** So much of a voice is enough to begin with. */
const FIRST_SECONDS = 0.6;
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
/** Scribe gets silence while only the assistant speaks. When somebody speaks into it, it gets so many pieces of what was before. */
const HELD_PIECES = 50;
const LOUD_SHARE = 0.4;
const LOUD_LEAST = 350;
const LOUD_MOST = 900;
const USUAL = 1500;
/** After so much silence it is another breath. */
const RESTED_MS = 1500;
/** It goes on if nobody says anything for this long. */
const NOBODY_MS = 900;
/** So much of the user's voice is enough to stop it for good. */
const SURE_SECONDS = 0.6;
/** Between languages it may end an English question with the Persian mark. */
const tidy = (text) => (/\p{Script=Arabic}/u.test(text.replace(/[؟،]/g, "")) ? text : text.replaceAll("؟", "?").replaceAll("،", ",")).trim();
/** What was said, without what is only written differently. */
const bare = (text) => text.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim();
/** Whether it says the same, a few words heard differently aside. */
function same(a, b) {
	const [x, y] = [bare(a).split(" "), bare(b).split(" ")];
	return x.length === y.length && x.filter((word, i) => word !== y[i]).length <= x.length / 3;
}

export class Live {
	ready = false;
	#socket;
	#options;
	#waiting = [];
	#said = new Map(); // by segment_index
	#merged = new Map(); // a speaker → who they turned out to be
	#names = {};
	#voices = new Map(); // a speaker → { sum, seconds }: how they sounded so far
	#draft = "";
	#drafted = 0; // when it last changed
	#drafting = ""; // the same, until the sentence is over
	#asked; // { text, answer, verdict }: what the gate says about a draft
	#speaks; // where the sound of the sentence begins
	#heard; // { voice, seconds, alikeness, whole, to }: the voice in it so far
	#following; // finding that out: a promise, while it lasts
	#usual = USUAL; // how loud the user is
	#last = []; // how loud the last pieces were, while the assistant speaks
	#held = []; // the last pieces, while it does
	#compared = 0; // so many pieces ago
	#alike = Infinity; // so many pieces ago it was its own voice
	#others = 0; // so many comparisons since said otherwise
	#paused; // { pieces, loud }: since it paused, while it isn't known whether that was for itself
	#committedAt = 0;
	#interrupted; // the answer somebody spoke into
	#settled = false; // whether it is known who that was
	#hurried = true; // whether Scribe got its silence in this pause
	#early; // what was given out before ElevenLabs said that the sentence is over
	#earlyAt = 0;
	#rested = false; // whether nobody spoke for a while
	#done; // the same, when it is over without that
	#finishing = false;
	#over = false;
	// The sound that was sent, as { at, samples }, and where the sentence began that is spoken now. Counted in samples.
	#sound = [];
	#sent = 0;
	#from = 0;

	/** `me`: the user's voice, a promise, if it is known; `embed`: finds the voice in some sound; `words`: to listen for;
	 *  `quiet()`: for how long nobody spoke; `ask(text)`: what the gate says about a draft; `forIt(verdict, surely)`, `surely`: it is the user's voice, and
	 *  `finished(verdict)`: what that means, `patience`: after so many ms without a word it counts as finished; `saying()`: the answer that the assistant says aloud now, if any, and whether it is `paused()`;
	 *  `onSpokenInto()`: somebody speaks meanwhile, `onInterrupted()`: it is the user, `onNobody()`: it was nothing. */
	constructor(options) {
		this.#options = options;
		const { token, language, words } = options;
		const asked = new URLSearchParams({
			model_id: "scribe_v3_live",
			token,
			audio_format: "pcm_16000",
			commit_strategy: "turn_prediction",
			// What is added at a pause doesn't count.
			vad_silence_threshold_secs: String((LONGEST_MS + HURRY_MS) / 1000),
			// Less to the background than ElevenLabs' own 0.4 and 100 ms.
			vad_threshold: "0.65",
			min_speech_duration_ms: "250",
			min_silence_duration_ms: "100",
			diarize: "true",
			end_of_turn_threshold: "0.9",
			end_of_turn_silence_ms: "400",
		});
		for (const term of words) asked.append("keyterms", term);
		if (language === "mixed") asked.set("multilang_mode", "true");
		else if (language) asked.set("language_code", language);
		else {
			asked.set("language_code", LANGUAGES[0]);
			for (const l of LANGUAGES.slice(1)) asked.append("secondary_languages", l);
		}
		this.#socket = new WebSocket(`wss://api.elevenlabs.io/v1/speech-to-text/realtime?${asked}`);
		this.#socket.onmessage = ({ data }) => this.#hears(JSON.parse(data));
		this.#socket.onclose = ({ reason }) => this.#lost(reason || "The connection to ElevenLabs ended.");
	}

	/** A piece of 10 ms. What comes before the connection waits. */
	hear(piece) {
		if (this.#finishing) return;
		const only = this.ready && this.#onlyIt(piece);
		if (only) this.#waiting.push(new Int16Array(piece.length));
		else this.#waiting.push(...this.#held.splice(0), piece);
		if (this.ready && this.#waiting.length >= 10) this.#flush();
		if (!this.ready) return;
		const quiet = this.#options.quiet();
		if (this.#early && performance.now() - this.#earlyAt > 2000 && (only || quiet > RESTED_MS)) this.#endEarly();
		if (only) {
			if (!this.#draft && !this.#early) this.#speaks = this.#heard = undefined;
			return;
		}
		if (quiet > RESTED_MS) this.#rested = true;
		if (quiet < 50) {
			// Whatever Scribe hasn't ended yet: what they say now is told by its own sound, not by a hum from before.
			if (this.#rested && !this.#early) this.#speaks = this.#heard = undefined;
			this.#rested = false;
			this.#speaks ??= Math.max(this.#from, this.#sent - 0.4 * RATE);
			this.#hurried = false;
		} else if (quiet >= HURRY_AFTER_MS && !this.#hurried) {
			this.#hurried = true;
			this.#flush();
			this.#send(new Int16Array((HURRY_MS / 1000) * RATE));
		}
		// It was only a noise, or someone far away.
		if (quiet > RESTED_MS && !this.#draft) this.#speaks = this.#heard = undefined;
		this.#follow();
		this.#consider();
	}
	/** At a pause: whether what was said so far is for the assistant and over. If so it is given out at once; should the user go on, it is
	 *  taken back. */
	#consider() {
		if (!this.#draft || this.#early || this.#over) return;
		const { quiet, ask, forIt, finished, patience, onDraft, onSaid } = this.#options;
		const now = performance.now();
		const silent = quiet();
		const still = now - this.#drafted;
		const heard = this.#heard;
		if (!this.#answers(this.#draft)) {
			// Nothing is asked about others.
			if ((silent < PAUSE_MS && still < STILL_MS) || (heard && !this.#whose(heard, heard.seconds).is)) return;
			const asked = (this.#asked = { text: this.#draft, answer: ask(this.#draft) });
			asked.answer.then((verdict) => (asked.verdict = verdict), () => {});
			return;
		}
		const { verdict } = this.#asked;
		if (!verdict || !forIt(verdict, heard && this.#whose(heard, heard.seconds).is === "You")) return;
		const over = finished(verdict) || (still >= patience && silent >= patience) || still >= 3 * patience;
		if (!over || (this.#options.me && !heard)) return;
		const said = this.#make(this.#draft);
		if (heard) said.voices.set(undefined, this.#whose(heard, heard.seconds));
		if (heard && !said.voices.get(undefined).is) return;
		said.settle();
		this.#early = said;
		this.#earlyAt = now;
		note("early", { text: said.text, silent, still });
		onDraft("");
		onSaid(said, { ...verdict, drafted: this.#drafted });
	}

	/** Whether what the gate says holds for this too. If it wasn't finished, a word heard differently or a full stop may be what was missing:
	 *  Scribe writes "Hey, Jarvis-" before "Hey, Jarvis." */
	#answers(text, asked = this.#asked) {
		if (!asked) return false;
		return asked.text === text || (same(asked.text, text) && !!asked.verdict && this.#options.finished(asked.verdict));
	}
	/** Finds out whose voice it is while they still speak, so that nobody has to wait for that afterwards. */
	#follow() {
		const { me, quiet } = this.#options;
		if (!me || this.#following || this.#speaks === undefined || this.#heard?.seconds >= PLENTY_SECONDS) return;
		const fresh = this.#sent - (this.#heard?.to ?? this.#speaks);
		// Once more when they stop: a short sentence is over before there was enough of it.
		if (fresh < (quiet() < PAUSE_MS || this.#heard?.whole ? RATE * FIRST_SECONDS : RATE / 10)) return;
		const from = this.#speaks;
		this.#following = this.#listen(from, this.#sent, quiet() >= PAUSE_MS).then((heard) => {
			this.#following = undefined;
			if (from === this.#speaks) this.#heard = heard;
			return heard;
		});
	}
	/** Whether only the assistant speaks, so that what is heard is its own voice. Notices when somebody speaks into it, and who. */
	#onlyIt(piece) {
		const { me, quiet, saying, paused, onSpokenInto, onInterrupted, onNobody } = this.#options;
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
		if (this.#interrupted === answer && !this.#settled && !paused()) this.#interrupted = undefined;
		if (this.#interrupted === answer && this.#paused) return this.#wasItself(piece, loudness);
		if (this.#interrupted !== answer) {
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
			this.#interrupted = answer;
			this.#settled = false;
			this.#heard = undefined;
			this.#last = [];
			this.#paused = { pieces: 0, loud: 0 };
			note("spoken into", { least });
			onSpokenInto();
			return true;
		} else if (!this.#settled) {
			if (me && this.#heard?.seconds >= SURE_SECONDS && this.#heard.alikeness >= ALIKE) {
				this.#settled = true;
				note("interrupted", { alikeness: this.#heard.alikeness });
				onInterrupted();
			} else if (quiet() > NOBODY_MS && !this.#draft && !this.#early && performance.now() - this.#committedAt > 2000) {
				this.#interrupted = undefined;
				note("nobody");
				onNobody();
			}
		}
		return false;
	}
	/** After it paused: whether it had only heard itself, or that isn't known yet. */
	#wasItself(piece, loudness) {
		const paused = this.#paused;
		this.#held.push(piece);
		if (++paused.pieces > GONE_PIECES && loudness >= HEARD_LEAST) paused.loud++;
		const heard = paused.loud >= HEARD_PIECES;
		if (!heard && paused.pieces < SETTLED_PIECES) return true;
		this.#paused = undefined;
		if (!heard && this.#alike < DOUBT_PIECES) {
			note("itself");
			this.#held = [];
			this.#interrupted = undefined;
			this.#options.onNobody();
			return true;
		}
		// Somebody, or a word so short that it was over by then.
		note("somebody", { heard });
		this.#flush();
		// This piece comes after the held ones.
		this.#held.pop();
		this.#speaks = this.#sent + Math.max(0, this.#held.length - paused.pieces - AMONG_PIECES) * piece.length;
		return false;
	}
	async #listen(from, to, whole) {
		const { me, embed, onUnknown } = this.#options;
		try {
			const { seconds, voice } = await embed(join(this.#cut(from, to)));
			const alikeness = voice ? alike(voice, await me) : 0;
			// Both in seconds before now.
			note("voice", { from: (from - this.#sent) / RATE, to: (to - this.#sent) / RATE, seconds, alikeness });
			return { seconds, whole, to, alikeness };
		} catch (e) {
			onUnknown(e.message);
			return undefined;
		}
	}
	/** Whose voice a whole sentence is, by what was found out meanwhile. */
	async #settle(said, heard) {
		if (heard) {
			said.voices.set(undefined, this.#whose(heard, heard.seconds));
			said.redraw();
			said.settle();
		} else await this.#recognise(said);
	}
	#flush() {
		while (this.#waiting.length) this.#send(join(this.#waiting.splice(0, 100)));
	}
	#send(samples, commit = false) {
		if (this.#socket.readyState !== WebSocket.OPEN) return;
		this.#sound.push({ at: this.#sent, samples });
		this.#sent += samples.length;
		while (this.#sound[0].at < this.#sent - KEPT_SECONDS * RATE) this.#sound.shift();
		this.#socket.send(JSON.stringify({ message_type: "input_audio_chunk", audio_base_64: pack(samples), sample_rate: RATE, commit }));
	}

	/** The microphone is off: what was said last is still written down. */
	finish() {
		if (this.#over) return;
		this.#finishing = true;
		if (this.ready) this.#sendLast();
	}
	#sendLast() {
		this.#flush();
		this.#send(new Int16Array(RATE / 10), true);
		setTimeout(() => this.#end(), LAST_WORDS_MS);
	}
	#end() {
		if (this.#over) return;
		this.#over = true;
		this.#socket.close();
		if (this.#draft && !this.#early) void this.#recognise(this.#add(this.#draft));
		this.#options.onDraft("");
	}
	#lost(why) {
		if (this.#over) return;
		const finishing = this.#finishing;
		this.#end();
		if (!finishing) this.#options.onLost(why);
	}

	#hears(m) {
		if (this.#over) return;
		note("scribe", { message: m });
		if (m.message_type === "session_started") {
			this.ready = true;
			if (this.#finishing) this.#sendLast();
		} else if (m.message_type === "partial_transcript") {
			const text = this.#withoutDone(tidy(m.text));
			if (bare(text) !== bare(this.#draft)) this.#drafted = performance.now();
			// Someone too quiet to be noticed here.
			if (text) this.#speaks ??= Math.max(this.#from, this.#sent - 2 * RATE);
			this.#draft = text;
			this.#drafting = text;
			this.#takeBack(text);
			if (!this.#early) this.#options.onDraft(text);
		} else if (m.message_type === "committed_transcript") {
			const done = this.#done && same(this.#done.text, m.text) ? this.#done : undefined;
			if (done) this.#said.set(m.segment_index, done);
			let text = this.#withoutDone(tidy(m.text));
			const skipped = m.text.split(/\s+/).length - text.split(/\s+/).length;
			// Now and then Scribe takes back all of a sentence that the user did say.
			if (!m.text && this.#heard?.alikeness >= ALIKE && this.#heard.seconds >= ENOUGH_SECONDS) text = this.#drafting;
			this.#done = undefined;
			this.#draft = "";
			this.#options.onDraft("");
			this.#takeBack(text);
			const [asked, heard] = [this.#asked, this.#heard ?? this.#following];
			this.#asked = this.#heard = this.#speaks = undefined;
			if (text) {
				this.#committedAt = performance.now();
				const said = this.#early ?? this.#make(text);
				// When the words were there, before it was sure that they are all.
				said.drafted = same(this.#drafting, text) ? this.#drafted : performance.now();
				said.text = text;
				said.skipped = skipped;
				said.to = this.#sent;
				if (this.#early) said.redraw();
				else {
					if (this.#answers(text, asked)) said.answer = asked.answer;
					// While it is still being found out whose voice it is.
					else if (heard?.alikeness === undefined || this.#whose(heard, heard.seconds).is) (said.answer = this.#options.ask(text)).catch(() => {});
					this.#options.onSaid(said);
				}
				this.#early = undefined;
				this.#said.set(m.segment_index, said);
				void Promise.resolve(heard).then((h) => this.#settle(said, h));
			}
			this.#drafting = "";
			this.#from = this.#sent;
			if (this.#finishing && !text) this.#end();
		} else if (m.message_type === "diarized_transcript") {
			const said = this.#said.get(m.segment_index);
			if (!said) return;
			let left = said.skipped ?? 0;
			said.words = m.words.filter((w) => left <= 0 || (w.type === "word" && left-- <= 0)).map((w) => ({ ...w, text: /\p{Script=Arabic}/u.test(said.text) ? w.text : w.text.replaceAll("؟", "?") }));
			said.redraw();
			void this.#recognise(said);
			if (this.#finishing) this.#end();
		} else if (m.message_type === "speakers_merged") {
			this.#merged.set(m.from_speaker_id, m.to_speaker_id);
			for (const said of this.#said.values()) said.redraw();
		} else if (m.message_type === "speaker_names") {
			this.#names = m.speaker_names;
			for (const said of this.#said.values()) said.redraw();
		} else if (m.error) this.#lost(`ElevenLabs: ${m.error}`);
	}

	/** Scribe hasn't ended the sentence, but what comes now is another one. */
	#endEarly() {
		note("ended", { text: this.#early.text });
		this.#done = this.#early;
		this.#early = this.#asked = this.#heard = this.#speaks = undefined;
		this.#draft = this.#drafting = "";
	}
	#withoutDone(text) {
		if (!this.#done) return text;
		if (same(this.#done.text, text)) return "";
		const words = text.split(/\s+/);
		const count = this.#done.text.split(/\s+/).length;
		return same(this.#done.text, words.slice(0, count).join(" ")) ? words.slice(count).join(" ") : text;
	}
	/** What was given out early wasn't all of it. */
	#takeBack(text) {
		if (!this.#early || same(this.#early.text, text)) return;
		note("taken back", { text });
		this.#options.onTakenBack(this.#early);
		this.#early = undefined;
	}

	/** Compares each voice in a sentence with the user's. */
	async #recognise(said) {
		const { me, embed } = this.#options;
		try {
			const mine = await me;
			if (!mine) return;
			for (const [speaker, sound] of this.#soundOf(said)) {
				const { seconds, voice } = await embed(sound);
				const known = this.#voices.get(speaker) ?? { sum: new Float32Array(mine.length), seconds: 0 };
				if (voice) {
					known.sum = known.sum.map((v, i) => v + voice[i] * seconds);
					known.seconds += seconds;
					if (speaker) this.#voices.set(speaker, known);
				}
				// A short word tells little: then it counts how this speaker sounded before.
				const short = seconds < ENOUGH_SECONDS;
				const alikeness = short ? alike(known.sum, mine) / (Math.hypot(...known.sum) || 1) : alike(voice, mine);
				said.voices.set(speaker, this.#whose({ alikeness }, short ? Math.max(known.seconds, seconds) : seconds));
			}
		} catch (e) {
			this.#options.onUnknown(e.message);
		} finally {
			said.redraw?.();
			said.settle();
		}
	}
	#whose({ alikeness }, seconds) {
		const maybe = seconds < ENOUGH_SECONDS || (seconds < PLENTY_SECONDS && alikeness >= ALIKE - UNSURE);
		return { alikeness, is: alikeness >= ALIKE ? "You" : maybe ? "Maybe you" : undefined };
	}
	#cut(from, to) {
		return this.#sound.filter((s) => s.at < to && s.at + s.samples.length > from).map((s) => s.samples.subarray(Math.max(0, from - s.at), to - s.at));
	}
	/** The sound of each speaker in a sentence. */
	#soundOf(said) {
		const words = (said.words ?? []).filter((w) => w.type === "word");
		const timed = words.length > 0 && words.every((w) => typeof w.start === "number" && typeof w.end === "number");
		// Their times count from the start of the connection, or of the sentence.
		const whole = timed && words[0].start * RATE >= said.from - RATE && words.at(-1).end * RATE <= said.to + RATE;
		const all = new Map();
		for (const w of words) {
			const speaker = this.#who(w.speaker_id);
			if (!all.has(speaker)) all.set(speaker, []);
			if (timed) all.get(speaker).push(...this.#cut(Math.round(w.start * RATE) + (whole ? 0 : said.from), Math.round(w.end * RATE) + (whole ? 0 : said.from)));
		}
		if (all.size === 0) all.set(undefined, []);
		return [...all].map(([speaker, pieces]) => [speaker, join(pieces.length ? pieces : this.#cut(said.from, said.to))]);
	}

	#who(speaker) {
		while (this.#merged.has(speaker)) speaker = this.#merged.get(speaker);
		return speaker ?? undefined;
	}
	#nameOf(said, id) {
		// Found out for the speaker as they were called then, or for all of it before there were speakers.
		const voice = said.voices.get(id) ?? said.voices.get(this.#who(id)) ?? said.voices.get(undefined);
		const speaker = this.#who(id);
		const name = speaker ? (this.#names[speaker] ?? `Speaker ${Number(speaker.replace(/\D/g, "")) + 1}`) : "Someone else";
		return { who: voice?.is ?? (voice || speaker ? name : undefined), alikeness: voice?.alikeness };
	}
	#add(text) {
		const said = this.#make(text);
		this.#options.onSaid(said);
		return said;
	}
	#make(text) {
		const said = { text, words: undefined, voices: new Map(), from: this.#from, to: this.#sent };
		/** What each one said, in turn; nobody's name before that is known. */
		said.parts = () => {
			const parts = [];
			for (const w of said.words ?? []) {
				// A space belongs to whoever spoke before it.
				const by = w.type === "word" ? this.#nameOf(said, w.speaker_id ?? undefined) : parts.at(-1);
				if (by && parts.length && by.who === parts.at(-1).who) parts.at(-1).text += w.text;
				else if (by) parts.push({ ...by, text: w.text });
			}
			return parts.length ? parts : [{ ...this.#nameOf(said), text: said.text }];
		};
		said.settled = new Promise((settle) => {
			said.settle = settle;
			setTimeout(settle, SPEAKERS_MS);
		});
		/** Whether the user's voice is known, so that everyone else is somebody else. */
		said.knowsYou = !!this.#options.me;
		return said;
	}
}
