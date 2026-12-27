// Whether what the microphone hears is what the assistant says: compares the two sounds, wherever in the last moments it was said.
const RATE = 4000; // plenty for a voice, and quick
/** The sound may come back so much later. */
export const LATEST_SECONDS = 0.6;
/** From so much alikeness it is the same. In the first recordings its own voice had 0.34 to 0.84, the user's into it mostly 0.1 to 0.25. */
const SAME = 0.32;

/** Fewer samples, and the differences between them: low tones are alike in all voices. */
function sharp(samples, rate) {
	const by = rate / RATE;
	const out = new Float32Array(Math.floor(samples.length / by));
	let before = 0;
	for (let i = 0; i < out.length; i++) {
		let sum = 0;
		for (let j = i * by; j < (i + 1) * by; j++) sum += samples[j];
		out[i] = sum / by - before;
		before = sum / by;
	}
	out[0] = 0;
	return out;
}
const energy = (samples) => samples.reduce((sum, s) => sum + s * s, 0);

/** `heard`: 16 kHz; `said`: 24 kHz, longer. From 0 to 1. */
export function alikeSounds(heard, said) {
	const [a, b] = [sharp(heard, 16_000), sharp(said, 24_000)];
	const mine = energy(a);
	// A quiet moment is like anything.
	const least = (energy(b) / b.length) * a.length * 0.09;
	let there = energy(b.subarray(0, a.length));
	let best = 0;
	for (let from = 0; from + a.length <= b.length; from++) {
		let sum = 0;
		for (let i = 0; i < a.length; i++) sum += a[i] * b[from + i];
		best = Math.max(best, Math.abs(sum) / Math.sqrt(mine * Math.max(there, least) || 1));
		there += (b[from + a.length] ?? 0) ** 2 - b[from] ** 2;
	}
	return best;
}
export const isSame = (alikeness) => alikeness >= SAME;
