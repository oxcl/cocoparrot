// The microphone, and WAV files.
export const RATE = 16_000;

/** Notices when someone speaks. Takes pieces of 10 ms. */
export class Speech {
	#last = [];
	#room = 100;
	/** When the last loud enough piece came. */
	spoke = 0;

	hear(piece) {
		const loudness = loud(piece);
		// How loud the room is by itself: a quieter moment counts at once, a louder one only slowly.
		this.#room = loudness < this.#room ? Math.max(loudness, 1) : this.#room * 1.0005;
		const speaks = loudness >= Math.min(Math.max(this.#room * 4, 150), 900);
		if (speaks) this.spoke = performance.now();
		this.#last.push(speaks);
		if (this.#last.length > 30) this.#last.shift();
	}
	/** Now, and not only a click. */
	get going() {
		return this.#last.filter(Boolean).length >= 10;
	}
}

/** Opens the microphone and hands over its pieces of 10 ms. Gives back what closes it. `onSettings`: gets what the browser really does to the sound. Quiet sound isn't made louder: people far away would be too. */
export async function openMicrophone(onPiece, onSettings) {
	const stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: false, channelCount: 1 } }).catch(() => {
		throw new Error("The browser doesn't give the microphone. Allow it for this page and try again.");
	});
	onSettings?.(stream.getAudioTracks()[0].getSettings());
	const context = new AudioContext({ sampleRate: RATE });
	const close = () => {
		stream.getTracks().forEach((t) => t.stop());
		void context.close();
	};
	try {
		await context.audioWorklet.addModule("/mic.js");
	} catch (e) {
		close();
		throw e;
	}
	const pieces = new AudioWorkletNode(context, "pieces");
	pieces.port.onmessage = ({ data }) => onPiece(data);
	context.createMediaStreamSource(stream).connect(pieces);
	return () => {
		pieces.port.onmessage = null;
		close();
	};
}

/** Samples as text, and back. */
export function pack(samples) {
	const bytes = new Uint8Array(samples.buffer, samples.byteOffset, samples.byteLength);
	let text = "";
	for (let i = 0; i < bytes.length; i += 0x8000) text += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
	return btoa(text);
}
export const unpack = (text) => new Int16Array(Uint8Array.from(atob(text), (c) => c.charCodeAt(0)).buffer);

export const loud = (piece) => Math.sqrt(piece.reduce((sum, s) => sum + s * s, 0) / piece.length);

export function join(pieces) {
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
