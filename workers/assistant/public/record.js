// Records a test: what the microphone hears, what the assistant plays, and what was decided when. Without a recording nothing is kept.
import { join } from "./sound.js";

const EVERY_MS = 5000;
/** The last answer may go on after the microphone is off. */
const AFTER_MS = 10_000;

class Recording {
	#id = crypto.randomUUID();
	#began = performance.now();
	#waiting = { mic: [], voice: [], notes: [] };
	#parts = { mic: 0, voice: 0, notes: 0 };
	#heard = 0;
	#played = 0;
	#put;
	#timer = setInterval(() => this.flush(), EVERY_MS);
	constructor(put) {
		this.#put = put;
	}
	/** `mic`: how many samples of the microphone were there by then. */
	note(what, about) {
		this.#waiting.notes.push(`${JSON.stringify({ t: this.#since(performance.now()), mic: this.#heard, what, ...about })}\n`);
	}
	#since(when) {
		return Math.round(when - this.#began);
	}
	hear(piece) {
		this.#waiting.mic.push(piece);
		this.#heard += piece.length;
	}
	/** `when`: at which moment it sounds. */
	play(samples, when) {
		this.note("play", { at: this.#since(when), from: this.#played, samples: samples.length });
		this.#waiting.voice.push(Int16Array.from(samples, (s) => Math.max(-1, Math.min(1, s)) * 32767));
		this.#played += samples.length;
	}
	flush() {
		for (const [kind, all] of Object.entries(this.#waiting)) {
			if (!all.length) continue;
			const pieces = all.splice(0);
			const data = kind === "notes" ? pieces.join("") : join(pieces);
			const path = `/recordings/${this.#id}/${kind}/${this.#parts[kind]++}`;
			void this.#put(path, data).catch(() => this.#put(path, data)).catch((e) => console.error("recording", e));
		}
	}
	end() {
		clearInterval(this.#timer);
		this.flush();
	}
}

let recording;
/** `put(path, data)`: sends a part away. */
export function startRecording(put) {
	recording?.end();
	recording = new Recording(put);
}
export function stopRecording() {
	const now = recording;
	setTimeout(() => {
		now?.end();
		if (recording === now) recording = undefined;
	}, AFTER_MS);
}
export const note = (what, about) => recording?.note(what, about);
export const recordHeard = (piece) => recording?.hear(piece);
export const recordPlayed = (samples, when) => recording?.play(samples, when);
document.addEventListener("visibilitychange", () => document.hidden && recording?.flush());
