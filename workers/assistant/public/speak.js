// Says the answers aloud with ElevenLabs' Eleven v4 Turbo: the words go there as they are written, and the sound is played as it comes.
import { Faster } from "./faster.js";
import { note, recordPlayed } from "./record.js";

const RATE = 24_000;
const KEEP_MS = 15_000; // it closes after 20 s without a word
/** So long after the last sound the microphone may still bring it. */
const ECHO_MS = 300;
/** The first sounds are short and come with pauses, longer ones on a slow network: so much is gathered before it begins, or goes on after a hole. */
const GATHERED_SECONDS = 0.35;
const LEAD_SECONDS = 0.03;
/** How fast it speaks, roughly: for an answer that was stopped before all of its sound was there. */
const CHARACTERS_A_SECOND = 19;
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
	#gathered = []; // sound that waits for more
	#sounds = []; // { at, samples }
	#seconds = 0; // of sound so far
	#whole = false; // whether that is all of it
	#half = []; // the first byte of a sample whose second one hasn't come
	#unsent = "";
	#began = false;
	#stopped = false;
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
	/** `onCut(heard)`: gets as much of the text as was said by then, if that isn't all. */
	stop() {
		const left = this.until - this.context.currentTime;
		if (this.begun && !this.#stopped && (left > 0 || !this.over)) {
			const played = Math.max(0, this.#seconds - Math.max(0, left));
			const heard = this.text.slice(0, Math.round(played * (this.#whole ? this.text.length / this.#seconds : CHARACTERS_A_SECOND)));
			// Only whole words.
			const words = heard.length < this.text.length ? heard.replace(/\S*$/, "").trim() : heard;
			note("cut", { heard: words, played, of: this.#seconds });
			this.#stopped = true;
			this.onCut?.(words);
		}
		this.#gathered = [];
		for (const source of this.#sources) source.stop();
		this.until = Math.min(this.until, this.context.currentTime);
		this.#end();
	}

	#hears(m) {
		if (this.over) return;
		if (m.error) return this.#end(`${m.message ?? m.error} (voice, ${m.error})`);
		if (m.audio) this.#hold(this.#faster.push(this.#samples(m.audio)));
		if (m.is_final) {
			this.#gathered.push(this.#faster.end());
			this.#release();
			this.#whole = true;
			this.#end();
		}
	}
	#samples(audio) {
		const bytes = [...this.#half, ...Uint8Array.from(atob(audio), (c) => c.charCodeAt(0))];
		this.#half = bytes.length % 2 ? [bytes.pop()] : [];
		return Float32Array.from(new Int16Array(Uint8Array.from(bytes).buffer), (s) => s / 32768);
	}
	#hold(samples) {
		this.#gathered.push(samples);
		const seconds = this.#gathered.reduce((n, s) => n + s.length, 0) / RATE;
		if (this.until > this.context.currentTime || seconds >= GATHERED_SECONDS) this.#release();
	}
	#release() {
		for (const samples of this.#gathered.splice(0)) this.#play(samples);
	}
	#play(samples) {
		if (!samples.length) return;
		const buffer = this.context.createBuffer(1, samples.length, RATE);
		buffer.getChannelData(0).set(samples);
		const source = new AudioBufferSourceNode(this.context, { buffer });
		source.connect(this.context.destination);
		const now = this.context.currentTime;
		const at = this.until > now ? this.until : now + LEAD_SECONDS;
		source.start(at);
		this.#sounds.push({ at, samples });
		recordPlayed(samples, performance.now() + (at - now) * 1000);
		if (!this.#sources.length) this.onSound?.(performance.now() + LEAD_SECONDS * 1000);
		this.#sources.push(source);
		this.until = at + buffer.duration;
		this.#seconds += buffer.duration;
	}
	/** What sounded in the last seconds, and 0.1 s more: the clock isn't exact. */
	last(seconds) {
		const all = new Float32Array(Math.round((seconds + 0.1) * RATE));
		const from = this.context.currentTime - seconds;
		while (this.#sounds.length && this.#sounds[0].at + this.#sounds[0].samples.length / RATE < from) this.#sounds.shift();
		for (const { at, samples } of this.#sounds) {
			const to = Math.round((at - from) * RATE);
			if (to >= all.length) break;
			const skipped = Math.max(0, -to);
			all.set(samples.subarray(skipped, all.length - to), to + skipped);
		}
		return all;
	}
	#end(failed) {
		if (this.over) return;
		this.over = true;
		this.#release();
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
	paused = false;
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
		this.goOn();
	}
	/** Holds its tongue until it goes on or stops. */
	pause() {
		this.paused = true;
		void this.#context?.suspend();
	}
	goOn() {
		if (!this.paused) return;
		this.paused = false;
		void this.#context.resume();
	}
	/** The answer that the microphone may be hearing now. */
	get echo() {
		return this.#now?.until && this.#now.until + ECHO_MS / 1000 > this.#context.currentTime ? this.#now : undefined;
	}
}
