// Makes speech faster without making it higher (WSOLA): it leaves out short pieces, where the sound before and after them fits best.
const STEP = 480; // 20 ms at 24 kHz, given out at a time
const REACH = 300; // how far from its place a piece may be taken

const fade = Float32Array.from({ length: STEP }, (_, i) => 0.5 - 0.5 * Math.cos((Math.PI * (i + 0.5)) / STEP));

export class Faster {
	#speed;
	#sound = new Float32Array(0);
	#at = REACH; // where the next piece should come from
	#next = 0; // what would follow the last piece
	constructor(speed) {
		this.#speed = speed;
	}

	/** Takes more sound and gives back what is ready. */
	push(more) {
		const sound = new Float32Array(this.#sound.length + more.length);
		sound.set(this.#sound);
		sound.set(more, this.#sound.length);
		const out = [];
		while (Math.max(this.#at + REACH, this.#next) + 2 * STEP <= sound.length) {
			const from = this.#best(sound, Math.round(this.#at));
			for (let i = 0; i < STEP; i++) out.push(sound[this.#next + i] * (1 - fade[i]) + sound[from + i] * fade[i]);
			this.#next = from + STEP;
			this.#at += STEP * this.#speed;
		}
		// What is behind both isn't needed any more.
		const gone = Math.max(0, Math.min(this.#next, Math.floor(this.#at) - REACH));
		this.#sound = sound.slice(gone);
		this.#next -= gone;
		this.#at -= gone;
		return Float32Array.from(out);
	}
	/** The rest. */
	end() {
		const rest = this.#sound.slice(this.#next);
		this.#sound = new Float32Array(0);
		this.#next = 0;
		return rest;
	}

	#best(sound, at) {
		let best = at;
		let most = -Infinity;
		for (let from = at - REACH; from <= at + REACH; from += 2) {
			let alike = 0;
			let power = 1e-6;
			for (let i = 0; i < STEP; i += 2) {
				alike += sound[this.#next + i] * sound[from + i];
				power += sound[from + i] ** 2;
			}
			const score = alike / Math.sqrt(power);
			if (score > most) [most, best] = [score, from];
		}
		return best;
	}
}
