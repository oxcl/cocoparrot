// Plays what comes in, so that it can hold its tongue in between and go on where it was. Hands over what was really heard, in pieces of 10 ms.
/** Quieter than this is a gap between words: they get shorter until it has caught up. */
const QUIET = 0.003;
const KEPT_BLOCKS = 3000; // 16 s

class Player extends AudioWorkletProcessor {
	#waiting = [];
	#state = "on"; // or "paused", or "dropped": what comes is never heard
	#piece = new Int16Array(sampleRate / 100);
	#at = 0;
	constructor() {
		super();
		this.port.onmessage = ({ data }) => {
			this.#state = data;
			if (data === "dropped") this.#waiting = [];
		};
	}
	process([[sound]], [[out]]) {
		if (sound && this.#state !== "dropped") this.#waiting.push(sound.slice());
		if (this.#waiting.length > KEPT_BLOCKS) this.#waiting.shift();
		if (this.#state === "on") {
			while (this.#waiting.length > 2 && this.#waiting[0].every((s) => Math.abs(s) < QUIET)) this.#waiting.shift();
			const next = this.#waiting.shift();
			if (next) out.set(next);
		}
		for (const sample of out) {
			this.#piece[this.#at++] = Math.max(-1, Math.min(1, sample)) * 32767;
			if (this.#at < this.#piece.length) continue;
			this.port.postMessage(this.#piece);
			this.#at = 0;
		}
		return true;
	}
}
registerProcessor("player", Player);
