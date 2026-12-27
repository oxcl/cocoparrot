// Not named after GPT: ad blockers take gpt.js for Google's ads, and then the page has nothing.
// GPT Live: one model that hears, decides, thinks and speaks. The sound goes straight to and from OpenAI (WebRTC); src/gptlive.ts begins the call and
// tells what is said.
import { Faster } from "./faster.js";
import { recordPlayed } from "./record.js";
import { join, loud, openMicrophone, RATE } from "./sound.js";

const VOICE_RATE = 24_000;
/** So many pieces of 10 ms of its voice are recorded at once. */
const TOGETHER = 50;
/** It speaks when it is this loud, begins to after so many quiet pieces, and the microphone may still bring it for so long. */
const AUDIBLE = 60;
const QUIET_PIECES = 30;
const ECHO_MS = 300;
const KEPT_PIECES = 200;
/** After it was interrupted it isn't heard until that answer is over, but no longer than this. */
const DROPPED_MS = 6000;
/** What the user said while it was being found out who they are comes late. It is made this much faster, and pauses are left out, until it has caught
 *  up. */
const HURRY = 1.4;
const LATE_MS = 80;
const PAUSE_LOUDNESS = 100;

/** What GPT Live says. */
class Voice {
	paused = false;
	#player;
	#saying; // what it says now, one piece of speech after another
	#spoke = -Infinity;
	#quiet = QUIET_PIECES;
	#pieces = [];
	#unrecorded = [];
	#onSound;
	#timer;
	constructor(onSound) {
		this.#onSound = onSound;
	}
	async open(context, sound) {
		await context.audioWorklet.addModule("/player.js");
		this.#player = new AudioWorkletNode(context, "player", { channelCount: 1, channelCountMode: "explicit", outputChannelCount: [1] });
		this.#player.port.onmessage = ({ data }) => this.#hears(data);
		context.createMediaStreamSource(sound).connect(this.#player).connect(context.destination);
	}
	#hears(piece) {
		this.#pieces.push(piece);
		if (this.#pieces.length > KEPT_PIECES) this.#pieces.shift();
		const audible = loud(piece) >= AUDIBLE;
		if (audible) {
			this.#spoke = performance.now();
			if (this.#quiet >= QUIET_PIECES) {
				this.#saying = { last: (seconds) => this.#last(seconds) };
				this.#onSound();
			}
		}
		this.#quiet = audible ? 0 : this.#quiet + 1;
		this.#unrecorded.push(piece);
		if (this.#unrecorded.length < TOGETHER) return;
		const samples = join(this.#unrecorded.splice(0));
		if (this.#quiet < TOGETHER) recordPlayed(Float32Array.from(samples, (s) => s / 32768), performance.now() - (samples.length / VOICE_RATE) * 1000);
	}
	/** What sounded in the last seconds, and 0.1 s more: the clock isn't exact. */
	#last(seconds) {
		const all = new Float32Array(Math.round((seconds + 0.1) * VOICE_RATE));
		const samples = join(this.#pieces.slice(-Math.ceil(seconds * 100)));
		const from = Math.round(seconds * VOICE_RATE) - samples.length;
		samples.forEach((s, i) => (all[from + i] = s / 32768));
		return all;
	}
	/** The speech that the microphone may be hearing now. */
	get saying() {
		return this.paused || performance.now() - this.#spoke < ECHO_MS ? this.#saying : undefined;
	}
	/** Holds its tongue until it goes on or is dropped. */
	pause() {
		this.paused = true;
		this.#player?.port.postMessage("paused");
	}
	goOn() {
		if (!this.paused) return;
		this.#open();
	}
	/** What it was saying isn't heard any more, until `next`. */
	drop() {
		this.paused = false;
		this.#player?.port.postMessage("dropped");
		clearTimeout(this.#timer);
		this.#timer = setTimeout(() => this.#open(), DROPPED_MS);
	}
	/** That answer is over. */
	next() {
		if (!this.paused) this.#open();
	}
	#open() {
		clearTimeout(this.#timer);
		this.paused = false;
		this.#player?.port.postMessage("on");
	}
}

/** What GPT Live hears. */
class Microphone {
	#context = new AudioContext();
	#sender;
	#until = 0; // when all that was sent will have been heard
	#faster;
	async open() {
		await this.#context.audioWorklet.addModule("/sender.js");
		this.#sender = new AudioWorkletNode(this.#context, "sender", { numberOfInputs: 0, outputChannelCount: [1] });
		const out = this.#context.createMediaStreamDestination();
		this.#sender.connect(out);
		return out.stream.getAudioTracks()[0];
	}
	send(pieces) {
		for (const piece of pieces) {
			const late = this.#until - performance.now() > LATE_MS;
			if (late && loud(piece) < PAUSE_LOUDNESS) continue;
			if (late) this.#put((this.#faster ??= new Faster(HURRY)).push(piece));
			else {
				if (this.#faster) this.#put(this.#faster.end());
				this.#faster = undefined;
				this.#put(piece);
			}
		}
	}
	#put(samples) {
		if (!this.#sender || !samples.length) return;
		this.#sender.port.postMessage(samples);
		this.#until = Math.max(this.#until, performance.now()) + (samples.length / RATE) * 1000;
	}
	close() {
		void this.#context.close();
	}
}

/** `begin(sdp, signal)`: starts the call and gives back its messages. `onOpen`: gets the microphone. `guard(voice, send)`: makes what decides which pieces
 *  of the microphone GPT Live hears, and gives back what takes them. `onText(role, text)`: a piece of what is being said; `onWhole(role, text)`: the
 *  whole turn; `onSound()`: it begins to be heard. Gives back what hangs up. */
export async function callGpt({ begin, guard, onOpen, onConnected, onText, onWhole, onSound, onLost }) {
	const stop = new AbortController();
	const link = new RTCPeerConnection();
	// Chrome gives the sound of a call only while something plays it.
	const silent = new Audio();
	silent.muted = true;
	const context = new AudioContext({ sampleRate: VOICE_RATE });
	const voice = new Voice(onSound);
	const microphone = new Microphone();
	const hear = guard(voice, (pieces) => microphone.send(pieces));
	let closeMicrophone;
	const close = () => {
		if (stop.signal.aborted) return;
		stop.abort();
		link.close();
		silent.srcObject = null;
		void context.close();
		microphone.close();
		closeMicrophone?.();
	};
	const lost = (why) => {
		if (stop.signal.aborted) return;
		close();
		onLost(why);
	};
	link.onconnectionstatechange = () => {
		if (link.connectionState === "connected") onConnected();
		else if (link.connectionState === "failed") lost("The connection to GPT Live was lost.");
	};
	link.ontrack = ({ track }) => {
		const sound = new MediaStream([track]);
		silent.srcObject = sound;
		void silent.play().catch(() => {});
		void voice.open(context, sound).catch((e) => lost(`Its voice can't be played: ${e.message}`));
	};
	try {
		// The microphone and the call are opened side by side.
		const heard = link.addTransceiver("audio", { direction: "sendrecv" });
		link.createDataChannel("oai-events");
		const opening = openMicrophone(hear, onOpen).then((c) => (stop.signal.aborted ? c() : (closeMicrophone = c)));
		const sending = microphone.open().then((track) => stop.signal.aborted || heard.sender.replaceTrack(track));
		opening.catch(() => {});
		sending.catch(() => {});
		// It needn't wait for this device's addresses: OpenAI's are public.
		await link.setLocalDescription(await link.createOffer());
		const messages = await begin(link.localDescription.sdp, stop.signal);
		const first = (await messages.next()).value;
		if (!first?.sdp) throw new Error(first?.failed ?? "GPT Live didn't answer");
		await link.setRemoteDescription({ type: "answer", sdp: first.sdp });
		await Promise.all([opening, sending]);
		void (async () => {
			try {
				for await (const { role, text, whole, failed } of messages) {
					if (failed) return lost(failed);
					if (text) onText(role, text);
					else onWhole(role, whole);
				}
				lost("GPT Live hung up.");
			} catch (e) {
				lost(`GPT Live was lost: ${e.message}`);
			}
		})();
	} catch (e) {
		close();
		throw e;
	}
	return close;
}
