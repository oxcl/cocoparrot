// Makes a sound of the pieces it gets (16 kHz), as another microphone.
class Sender extends AudioWorkletProcessor {
	#pieces = [];
	#at = 0; // in the first piece
	#last = 0;
	constructor() {
		super();
		this.port.onmessage = ({ data }) => this.#pieces.push(data);
	}
	process(_, [[out]]) {
		const step = 16_000 / sampleRate;
		for (let i = 0; i < out.length && this.#pieces.length; i++) {
			const piece = this.#pieces[0];
			const before = Math.floor(this.#at);
			const from = before ? piece[before - 1] : this.#last;
			out[i] = (from + (piece[before] - from) * (this.#at - before)) / 32768;
			this.#at += step;
			if (this.#at < piece.length) continue;
			this.#at -= piece.length;
			this.#last = piece.at(-1);
			this.#pieces.shift();
		}
		return true;
	}
}
registerProcessor("sender", Sender);
