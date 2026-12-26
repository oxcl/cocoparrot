// Hands the microphone's sound over in pieces of 10 ms (160 samples at 16 kHz).
class Pieces extends AudioWorkletProcessor {
	#piece = new Int16Array(160);
	#at = 0;
	process([[sound]]) {
		for (const sample of sound ?? []) {
			this.#piece[this.#at++] = Math.max(-1, Math.min(1, sample)) * 32767;
			if (this.#at === 160) {
				this.port.postMessage(this.#piece);
				this.#at = 0;
			}
		}
		return true;
	}
}
registerProcessor("pieces", Pieces);
