// Scribe v3 Live: the microphone goes straight to ElevenLabs, and the words come back while someone speaks.
import { join, pack, RATE } from "./sound.js";

const LANGUAGES = ["en", "fa", "hy", "de", "ru"];
/** After the sample of the user's voice, so that it counts as finished. */
const SILENCE_SECONDS = 2;
const LEARNING_MS = 10_000;
const LAST_WORDS_MS = 3000;
/** Longer than this nobody waits to learn who spoke. */
const SPEAKERS_MS = 1500;

export class Live {
	/** Whether what is said now is written down. */
	ready = false;
	#socket;
	#options;
	#waiting = [];
	#said = new Map(); // by segment_index
	#merged = new Map(); // a speaker → who they turned out to be
	#me;
	#names = {};
	#draft = "";
	#finishing = false;
	#over = false;

	/** `sample`: the user's voice; whoever it belongs to is "You". */
	constructor(options) {
		this.#options = options;
		const { token, language, longest, scribe } = options;
		const asked = new URLSearchParams({
			model_id: "scribe_v3_live",
			token,
			audio_format: "pcm_16000",
			commit_strategy: scribe.guess ? "turn_prediction" : "vad",
			vad_silence_threshold_secs: String(longest / 1000),
			vad_threshold: String(scribe.loudness),
			min_speech_duration_ms: String(scribe.minSpeech),
			min_silence_duration_ms: String(scribe.minSilence),
			diarize: String(scribe.speakers),
			infer_speaker_names: String(scribe.speakers && scribe.names),
			filter_background_audio: String(scribe.filter),
			no_verbatim: String(scribe.tidy),
		});
		if (scribe.guess) {
			asked.set("end_of_turn_threshold", String(scribe.finished));
			// It has to be shorter than the longest pause.
			asked.set("end_of_turn_silence_ms", String(Math.min(scribe.shortPause, longest - 50)));
		}
		for (const term of scribe.words) asked.append("keyterms", term);
		if (language === "mixed") asked.set("multilang_mode", "true");
		else if (language) asked.set("language_code", language);
		else {
			asked.set("language_code", LANGUAGES[0]);
			for (const l of LANGUAGES.slice(1)) asked.append("secondary_languages", l);
		}
		this.#socket = new WebSocket(`wss://api.elevenlabs.io/v1/speech-to-text/realtime?${asked}`);
		this.#socket.onmessage = ({ data }) => this.#hears(JSON.parse(data));
		this.#socket.onclose = ({ reason }) => this.#lost(reason || "The connection to ElevenLabs ended.");
	}

	/** A piece of 10 ms. What comes before it is ready waits. */
	hear(piece) {
		if (this.#finishing) return;
		this.#waiting.push(piece);
		if (this.ready && this.#waiting.length >= 10) this.#flush();
	}
	#flush() {
		while (this.#waiting.length) this.#send(join(this.#waiting.splice(0, 100)));
	}

	/** The microphone is off: what was said last is still written down. */
	finish() {
		if (this.#over) return;
		this.#finishing = true;
		if (this.ready) this.#sendLast();
	}
	#sendLast() {
		this.#flush();
		this.#send(new Int16Array(RATE / 10), true);
		setTimeout(() => this.#end(), LAST_WORDS_MS);
	}
	#getReady() {
		this.ready = true;
		if (this.#finishing) this.#sendLast();
	}

	#send(samples, commit = false) {
		if (this.#socket.readyState === WebSocket.OPEN) this.#socket.send(JSON.stringify({ message_type: "input_audio_chunk", audio_base_64: pack(samples), sample_rate: RATE, commit }));
	}

	#end() {
		if (this.#over) return;
		this.#over = true;
		this.#socket.close();
		if (this.#draft) this.#add({ text: this.#draft });
		this.#options.onDraft("");
	}
	#lost(why) {
		if (this.#over) return;
		const finishing = this.#finishing;
		this.#end();
		if (!finishing) this.#options.onLost(why);
	}

	#hears(m) {
		if (this.#over) return;
		if (m.message_type === "session_started") {
			const { sample, scribe } = this.#options;
			if (!sample || !scribe.speakers) return this.#getReady();
			for (let at = 0; at < sample.length; at += RATE) this.#send(sample.slice(at, at + RATE));
			for (let s = 0; s < SILENCE_SECONDS; s++) this.#send(new Int16Array(RATE));
			this.#learning = { committed: 0, words: [], timer: setTimeout(() => this.#learned(), LEARNING_MS) };
		} else if (m.message_type === "partial_transcript") {
			if (this.#learning) return this.#learnedSoon();
			this.#draft = m.text.trim();
			this.#options.onDraft(this.#draft);
		} else if (m.message_type === "committed_transcript") {
			if (this.#learning) return void this.#learning.committed++;
			this.#draft = "";
			this.#options.onDraft("");
			if (m.text.trim()) {
				const said = this.#add({ text: m.text.trim() });
				if (this.#options.scribe.speakers) return void this.#said.set(m.segment_index, said);
				said.settle();
			}
			if (this.#finishing && !this.#options.scribe.speakers) this.#end();
		} else if (m.message_type === "diarized_transcript") {
			if (this.#learning) {
				this.#learning.words.push(...m.words);
				this.#learning.committed--;
				return this.#learnedSoon();
			}
			const said = this.#said.get(m.segment_index);
			if (!said) return;
			said.words = m.words;
			said.redraw();
			said.settle();
			if (this.#finishing) this.#end();
		} else if (m.message_type === "speakers_merged") {
			this.#merged.set(m.from_speaker_id, m.to_speaker_id);
			for (const said of this.#said.values()) said.redraw();
		} else if (m.message_type === "speaker_names") {
			this.#names = m.speaker_names;
			for (const said of this.#said.values()) said.redraw();
		} else if (m.error) this.#lost(`ElevenLabs: ${m.error}`);
	}

	// While the sample is heard: { committed: how many sentences wait for their speakers, words, timer }
	#learning;
	/** The sample is done when nothing more comes. */
	#learnedSoon() {
		if (!this.#learning.words.length || this.#learning.committed > 0) return;
		clearTimeout(this.#learning.timer);
		this.#learning.timer = setTimeout(() => this.#learned(), 600);
	}
	#learned() {
		const spoken = new Map();
		for (const w of this.#learning.words) if (w.type === "word" && w.speaker_id) spoken.set(w.speaker_id, (spoken.get(w.speaker_id) ?? 0) + 1);
		this.#me = [...spoken].sort((a, b) => b[1] - a[1])[0]?.[0];
		this.#learning = undefined;
		this.#getReady();
		if (!this.#me) this.#options.onLost("Live didn't find your voice in the sample. Record it again.");
	}

	#who(speaker) {
		while (this.#merged.has(speaker)) speaker = this.#merged.get(speaker);
		return speaker;
	}
	#nameOf(speaker) {
		if (!speaker) return "Someone";
		return this.#me && speaker === this.#who(this.#me) ? "You" : this.#names[speaker] ?? `Speaker ${Number(speaker.replace(/\D/g, "")) + 1}`;
	}
	#add(said) {
		/** What each one said, in turn; nobody's name before that is known. */
		said.parts = () => {
			const parts = [];
			for (const w of said.words ?? []) {
				// A space belongs to whoever spoke before it.
				const who = w.type === "word" ? this.#nameOf(this.#who(w.speaker_id)) : parts.at(-1)?.who;
				if (who && who === parts.at(-1)?.who) parts.at(-1).text += w.text;
				else if (who) parts.push({ who, text: w.text });
			}
			return parts.length ? parts : [{ text: said.text }];
		};
		said.settled = new Promise((settle) => {
			said.settle = settle;
			setTimeout(settle, SPEAKERS_MS);
		});
		/** Whether the user's voice is known, so that everyone else is somebody else. */
		said.knowsYou = !!this.#me;
		this.#options.onSaid(said);
		return said;
	}
}
