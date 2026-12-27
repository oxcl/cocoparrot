// Plays what comes in, so that it can hold its tongue in between and go on where it was. Hands over what was really heard, in pieces of 10 ms (24 kHz).
/** Quieter than this is a gap between words: they get shorter until it has caught up. */
const QUIET = 0.003;
const KEPT_SECONDS = 16;
/** What was dropped is over after so much silence: between its words there is up to 0.5 s, before another answer much more. */
const OVER_SECONDS = 0.6;
const HEARD_RATE = 24_000;

class Player extends AudioWorkletProcessor {
	#waiting = [];
	#state = "on"; // or "paused", or "dropped": what comes is never heard until that answer is over
	#silence = 0; // seconds
	#piece = new Int16Array(HEARD_RATE / 100);
	#at = 0;
	#sum = 0;
	#count = 0;
	#part = 0;
	constructor() {
		super();
		this.port.onmessage = ({ data }) => {
			this.#state = data;
			if (data !== "dropped") return;
			this.#waiting = [];
			this.#silence = 0;
		};
	}
	process([[sound]], [[out]]) {
		const quiet = (block) => block.every((s) => Math.abs(s) < QUIET);
		if (this.#state === "dropped") {
			this.#silence = !sound || quiet(sound) ? this.#silence + out.length / sampleRate : 0;
			if (this.#silence >= OVER_SECONDS) {
				this.#state = "on";
				this.port.postMessage("over");
			}
		} else if (sound) this.#waiting.push(sound.slice());
		if (this.#waiting.length * out.length > KEPT_SECONDS * sampleRate) this.#waiting.shift();
		if (this.#state === "on") {
			while (this.#waiting.length > 2 && quiet(this.#waiting[0])) this.#waiting.shift();
			const next = this.#waiting.shift();
			if (next) out.set(next);
		}
		for (const sample of out) this.#tell(sample);
		return true;
	}
	#tell(sample) {
		this.#sum += sample;
		this.#count++;
		this.#part += HEARD_RATE;
		if (this.#part < sampleRate) return;
		this.#part -= sampleRate;
		this.#piece[this.#at++] = Math.max(-1, Math.min(1, this.#sum / this.#count)) * 32767;
		this.#sum = this.#count = 0;
		if (this.#at < this.#piece.length) return;
		this.port.postMessage(this.#piece);
		this.#at = 0;
	}
}
registerProcessor("player", Player);
