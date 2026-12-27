// Whose voice it is, as numbers: the sound as WeSpeaker's CAM++ model wants it, and how alike two voices are.
// The features are those of Kaldi (80 mel bands, 25 ms windows every 10 ms), less their mean.
const WINDOW = 400;
const STEP = 160;
const SIZE = 512;
const BANDS = 80;
/** More than this tells little more, and takes longer. */
export const MOST = 16_000 * 3;

const shape = Float64Array.from({ length: WINDOW }, (_, i) => (0.5 - 0.5 * Math.cos((2 * Math.PI * i) / (WINDOW - 1))) ** 0.85);
const mel = (hz) => 1127 * Math.log(1 + hz / 700);
const filters = (() => {
	const low = mel(20);
	const width = (mel(8000) - low) / (BANDS + 1);
	return Array.from({ length: BANDS }, (_, band) => {
		const left = low + band * width;
		const weights = [];
		for (let k = 0; k < SIZE / 2; k++) {
			const at = (mel((k * 16_000) / SIZE) - left) / width;
			if (at > 0 && at < 2) weights.push([k, at <= 1 ? at : 2 - at]);
		}
		return weights;
	});
})();

/** In place, for a length that is a power of two. */
function fourier(re, im) {
	const n = re.length;
	for (let i = 1, j = 0; i < n; i++) {
		let bit = n >> 1;
		for (; j & bit; bit >>= 1) j ^= bit;
		j ^= bit;
		if (i < j) [re[i], re[j]] = [re[j], re[i]];
	}
	for (let size = 2; size <= n; size *= 2) {
		const half = size / 2;
		for (let k = 0; k < half; k++) {
			const c = Math.cos((-2 * Math.PI * k) / size);
			const s = Math.sin((-2 * Math.PI * k) / size);
			for (let i = k; i < n; i += size) {
				const r = re[i + half] * c - im[i + half] * s;
				const m = re[i + half] * s + im[i + half] * c;
				re[i + half] = re[i] - r;
				im[i + half] = im[i] - m;
				re[i] += r;
				im[i] += m;
			}
		}
	}
}

function features(samples) {
	const frames = Math.floor((samples.length - WINDOW) / STEP) + 1;
	const all = new Float32Array(frames * BANDS);
	for (let f = 0; f < frames; f++) {
		const re = new Float64Array(SIZE);
		const im = new Float64Array(SIZE);
		let mean = 0;
		for (let i = 0; i < WINDOW; i++) mean += samples[f * STEP + i] / 32768 / WINDOW;
		for (let i = 0; i < WINDOW; i++) re[i] = samples[f * STEP + i] / 32768 - mean;
		for (let i = WINDOW - 1; i >= 0; i--) re[i] = (re[i] - 0.97 * re[Math.max(0, i - 1)]) * shape[i];
		fourier(re, im);
		filters.forEach((weights, band) => {
			let sum = 0;
			for (const [k, w] of weights) sum += w * (re[k] ** 2 + im[k] ** 2);
			all[f * BANDS + band] = Math.log(Math.max(sum, 1.1920929e-7));
		});
	}
	for (let band = 0; band < BANDS; band++) {
		let mean = 0;
		for (let f = 0; f < frames; f++) mean += all[f * BANDS + band] / frames;
		for (let f = 0; f < frames; f++) all[f * BANDS + band] -= mean;
	}
	return { all, frames };
}

/** Only where someone speaks: pieces of 10 ms that aren't much quieter than the loud ones. */
export function voiced(samples) {
	const pieces = [];
	for (let at = 0; at + STEP <= samples.length; at += STEP) {
		const piece = samples.subarray(at, at + STEP);
		let sum = 0;
		for (const s of piece) sum += s * s;
		pieces.push({ piece, loud: Math.sqrt(sum / STEP) });
	}
	const loudest = pieces.map((p) => p.loud).sort((a, b) => a - b)[Math.floor(pieces.length * 0.9)] ?? 0;
	const kept = pieces.filter((p) => p.loud > loudest * 0.08);
	const out = new Int16Array(kept.length * STEP);
	kept.forEach((p, i) => out.set(p.piece, i * STEP));
	return out;
}

/** The voice in some sound, of length 1; undefined if there is too little of it. `seconds`: how much there was. */
export async function embed(ort, session, sound) {
	const speech = voiced(sound);
	const seconds = speech.length / 16_000;
	if (seconds < 0.3) return { seconds };
	const { all, frames } = features(speech.subarray(0, MOST));
	const out = await session.run({ [session.inputNames[0]]: new ort.Tensor("float32", all, [1, frames, BANDS]) });
	const voice = Float32Array.from(out[session.outputNames[0]].data);
	const length = Math.hypot(...voice);
	return { seconds, voice: voice.map((v) => v / length) };
}
/** 1 is the same voice, 0 has nothing to do with it. */
export const alike = (a, b) => a.reduce((sum, v, i) => sum + v * b[i], 0);

/** From how alike a voice on it is the user's. Two people came to 0.39 at most, the same one to 0.46 at least; short speech comes out lower. */
export const ALIKE = 0.35;
/** Less speech than this doesn't tell whose it is. */
export const ENOUGH_SECONDS = 1.2;
/** From so little it may come out that much lower than it is. */
export const UNSURE = 0.12;
/** So much is as good as more. */
export const PLENTY_SECONDS = 2.5;
/** `is`: "You", "Maybe you" or undefined for somebody else, from so much speech. */
export function whose({ alikeness }, seconds) {
	const maybe = seconds < ENOUGH_SECONDS || (seconds < PLENTY_SECONDS && alikeness >= ALIKE - UNSURE);
	return { alikeness, is: alikeness >= ALIKE ? "You" : maybe ? "Maybe you" : undefined };
}
