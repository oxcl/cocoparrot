// The microphone, cut into sentences, and WAV files.
export const RATE = 16_000;

/** Finds what someone says: from a moment before the first word until a pause. Takes pieces of 10 ms. */
export class Sentences {
	#before = [];
	#words = null;
	#quiet = 0;
	#room = 100;

	/** `pause`: how long someone is silent when they have finished, in ms. */
	constructor(pause) {
		this.pause = pause;
	}
	get hearing() {
		return this.#words !== null;
	}
	/** The whole sentence, when this piece ends it. */
	hear(piece) {
		const loudness = loud(piece);
		// How loud the room is by itself: a quieter moment counts at once, a louder one only slowly.
		this.#room = loudness < this.#room ? Math.max(loudness, 1) : this.#room * 1.0005;
		const speaks = loudness >= Math.min(Math.max(this.#room * 4, 150), 900);
		if (!this.#words) {
			this.#before.push({ piece, speaks });
			if (this.#before.length > 40) this.#before.shift();
			if (this.#before.slice(-20).filter((p) => p.speaks).length >= 10) {
				this.#words = this.#before.map((p) => p.piece);
				this.#before = [];
				this.#quiet = 0;
			}
			return null;
		}
		this.#words.push(piece);
		this.#quiet = speaks ? 0 : this.#quiet + 1;
		return this.#quiet * 10 < this.pause && this.#words.length < 5900 ? null : this.end();
	}
	/** What was said so far, as it ends now. */
	end() {
		const said = this.#words && join(this.#words);
		this.#words = null;
		return said;
	}
}

export const loud = (piece) => Math.sqrt(piece.reduce((sum, s) => sum + s * s, 0) / piece.length);

function join(pieces) {
	const all = new Int16Array(pieces.reduce((n, p) => n + p.length, 0));
	let at = 0;
	for (const p of pieces) {
		all.set(p, at);
		at += p.length;
	}
	return all;
}

export function wav(samples) {
	const out = new DataView(new ArrayBuffer(44 + samples.length * 2));
	const text = (at, s) => [...s].forEach((c, i) => out.setUint8(at + i, c.charCodeAt(0)));
	text(0, "RIFF");
	out.setUint32(4, 36 + samples.length * 2, true);
	text(8, "WAVEfmt ");
	out.setUint32(16, 16, true);
	out.setUint16(20, 1, true);
	out.setUint16(22, 1, true);
	out.setUint32(24, RATE, true);
	out.setUint32(28, RATE * 2, true);
	out.setUint16(32, 2, true);
	out.setUint16(34, 16, true);
	text(36, "data");
	out.setUint32(40, samples.length * 2, true);
	samples.forEach((s, i) => out.setInt16(44 + i * 2, s, true));
	return new Blob([out], { type: "audio/wav" });
}
