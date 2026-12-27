// Says the answers aloud with ElevenLabs' Eleven v4 Turbo: the words go there as they are written, and the sound is played as it comes.
import { Faster } from "./faster.js";
import { note, recordPlayed } from "./record.js";

const RATE = 24_000;
const KEEP_MS = 15_000; // it closes after 20 s without a word
/** So long after the last sound the microphone may still bring it. */
const ECHO_MS = 1500;
/** How much faster it speaks; the model itself has no such setting. */
const SPEED = 1.2;
/** Whole sentences, so many characters at least: from half a sentence it makes a whole one, and "for you" comes after a pause. The first
 *  ones are said at once; the rest is one piece, unless it gets long. */
const FIRST = 20;
const MORE = 250;
const SENTENCES = /^[\s\S]*[.!?؟։…]["”»)]?\s/;

/** One answer said aloud. The connection is made before there is anything to say, so that nobody waits for it then. */
class Utterance {
	text = "";
	begun = false; // whether it is used
	over = false;
	until = 0; // when its last sound ends, in the time of `context`
	#socket;
	#waiting = [];
	#sources = [];
	#half = []; // the first byte of a sample whose second one hasn't come
	#unsent = "";
	#began = false;
	#faster = new Faster(SPEED);
	#keep;
	constructor(context, { pass, voice, onFailed }) {
		this.context = context;
		this.voice = voice;
		this.onFailed = onFailed;
		pass().then((token) => {
			if (this.over) return;
			this.#socket = new WebSocket(`wss://api.elevenlabs.io/v1/text-to-dialogue/stream-input?${new URLSearchParams({ model_id: "eleven_v4_turbo", output_format: `pcm_${RATE}`, single_use_token: token })}`);
			this.#socket.onopen = () => {
				this.#waiting.unshift({ voices: [voice] });
				for (const message of this.#waiting.splice(0)) this.#send(message);
				this.#keep = setInterval(() => this.#send({ keep_alive: true }), KEEP_MS);
			};
			this.#socket.onmessage = ({ data }) => this.#hears(JSON.parse(data));
			this.#socket.onclose = ({ reason }) => this.#end(this.begun ? reason || "The connection to ElevenLabs ended." : undefined);
		}).catch((e) => this.#end(e.message));
	}
	#send(message) {
		if (this.#socket?.readyState === WebSocket.OPEN) this.#socket.send(JSON.stringify(message));
		else this.#waiting.push(message);
	}

	add(text) {
		if (this.over) return;
		this.text += text;
		this.#unsent += text;
		const [whole = ""] = SENTENCES.exec(this.#unsent) ?? [];
		if (whole.trim().length < (this.#began ? MORE : FIRST)) return;
		this.#began = true;
		this.#say(whole);
		this.#unsent = this.#unsent.slice(whole.length);
		this.#send({ flush: true });
	}
	#say(text) {
		note("say", { text });
		this.#send({ inputs: [{ text, voice_id: this.voice }] });
	}
	/** That was all of it. */
	finish() {
		if (this.over) return;
		if (this.#unsent.trim()) this.#say(this.#unsent);
		this.#send({ close_socket: true });
	}
	stop() {
		if (this.until > this.context.currentTime) note("stopped");
		for (const source of this.#sources) source.stop();
		this.until = Math.min(this.until, this.context.currentTime);
		this.#end();
	}

	#hears(m) {
		if (this.over) return;
		if (m.error) return this.#end(`${m.message ?? m.error} (voice, ${m.error})`);
		if (m.audio) this.#play(this.#faster.push(this.#samples(m.audio)));
		if (m.is_final) {
			this.#play(this.#faster.end());
			this.#end();
		}
	}
	#samples(audio) {
		const bytes = [...this.#half, ...Uint8Array.from(atob(audio), (c) => c.charCodeAt(0))];
		this.#half = bytes.length % 2 ? [bytes.pop()] : [];
		return Float32Array.from(new Int16Array(Uint8Array.from(bytes).buffer), (s) => s / 32768);
	}
	#play(samples) {
		if (!samples.length) return;
		const buffer = this.context.createBuffer(1, samples.length, RATE);
		buffer.getChannelData(0).set(samples);
		const source = new AudioBufferSourceNode(this.context, { buffer });
		source.connect(this.context.destination);
		const at = Math.max(this.until, this.context.currentTime + 0.04);
		source.start(at);
		recordPlayed(samples, performance.now() + (at - this.context.currentTime) * 1000);
		if (!this.#sources.length) this.onSound?.(performance.now() + 40);
		this.#sources.push(source);
		this.until = at + buffer.duration;
	}
	#end(failed) {
		if (this.over) return;
		this.over = true;
		clearInterval(this.#keep);
		this.#socket?.close();
		if (failed) this.onFailed(failed);
		this.onEnd?.();
	}
}

export class Mouth {
	#options;
	#context;
	#next; // ready for the next answer
	#now;
	#ready = false;
	/** `pass()`: lets it speak once; `voice()`: whose, if any; `onFailed(why)`. */
	constructor(options) {
		this.#options = options;
	}
	/** At a tap: browsers let nothing sound before. */
	wake() {
		this.#context ??= new AudioContext();
		void this.#context.resume();
	}
	/** Whether to keep a connection open for the next answer. */
	ready(ready) {
		this.#ready = ready;
		if (ready) this.#prepare();
		else if (this.#next) {
			this.#next.stop();
			this.#next = undefined;
		}
	}
	#prepare() {
		const voice = this.#options.voice();
		if (this.#next && (this.#next.over || this.#next.voice !== voice)) {
			this.#next.stop();
			this.#next = undefined;
		}
		if (!voice || !this.#context) return undefined;
		const { pass, onFailed } = this.#options;
		return (this.#next ??= new Utterance(this.#context, { pass, voice, onFailed }));
	}
	/** Begins an answer in place of what is being said; undefined if there is no voice. `onSound(when)`: its first sound. */
	begin(onSound) {
		this.stop();
		const now = this.#prepare();
		if (!now) return undefined;
		this.#next = undefined;
		now.begun = true;
		note("speaker", { voice: now.voice, latency: this.#context.outputLatency, base: this.#context.baseLatency });
		now.onSound = onSound;
		this.#now = now;
		if (this.#ready) this.#prepare();
		return now;
	}
	stop() {
		this.#now?.stop();
	}
	/** The answer that the microphone may be hearing now. */
	get echo() {
		return this.#now?.until && this.#now.until + ECHO_MS / 1000 > this.#context.currentTime ? this.#now : undefined;
	}
}
