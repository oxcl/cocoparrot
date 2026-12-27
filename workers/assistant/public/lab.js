import { Live } from "./live.js";
import { join, loud, openMicrophone, pack, RATE, Sentences, unpack, wav } from "./sound.js";

const $ = (id) => document.getElementById(id);
/** An element: attributes, properties that start with "on" as listeners, and what is in it. */
function el(tag, attributes = {}, ...inside) {
	const e = document.createElement(tag);
	for (const [name, value] of Object.entries(attributes)) {
		if (name.startsWith("on")) e.addEventListener(name.slice(2), value);
		else if (value === true) e.setAttribute(name, "");
		else if (value !== false && value != null) e.setAttribute(name, value);
	}
	e.append(...inside.flat().filter((x) => x != null && x !== false));
	return e;
}
async function ask(path, options = {}) {
	const r = await fetch(`/api${path}`, options);
	if (r.status === 401) location.href = "/login";
	if (!r.ok) throw new Error((await r.json().catch(() => ({}))).message ?? `The server answered ${r.status}`);
	return r;
}
function problem(text) {
	$("problem").hidden = !text;
	$("problem").textContent = text ?? "";
}
const tried = (work) => async (...args) => {
	try {
		problem();
		await work(...args);
	} catch (e) {
		problem(e.message);
	}
};
const seconds = (ms) => `${(ms / 1000).toFixed(2)} s`;

// ---------- Settings, kept in this browser ----------

const LANGUAGES = [["", "Finds out by itself"], ["en", "English"], ["fa", "Persian"], ["hy", "Armenian"], ["de", "German"], ["ru", "Russian"], ["mixed", "Several in one sentence"]];
const set = {
	models: ["@cf/openai/whisper-large-v3-turbo", "@cf/deepgram/nova-3", "elevenlabs/scribe-v3", "openai/whisper-large-v3-turbo", "openai/gpt-4o-transcribe"],
	mode: "live",
	language: "",
	pause: 600, // that ends a sentence for the models to compare
	longest: 1200, // inside a sentence, for Live
	called: "Jarvis",
	listening: {},
	gate: "@cf/cloudflare/clef-2",
	enough: 0.5,
	answerer: "deepseek-flash",
	thinking: "none",
	...JSON.parse(localStorage.getItem("ears") ?? "{}"),
};
/** How Scribe v3 Live listens, unless changed: less to the background than ElevenLabs' own 0.4 and 100 ms. */
const SCRIBE = { guess: true, finished: 0.9, shortPause: 400, like: 0.4, boost: false, loudness: 0.65, minSpeech: 250, minSilence: 100, speakers: true, names: false, filter: false, tidy: false, words: [] };
set.listening = { ...SCRIBE, ...set.listening };
function change(changes) {
	Object.assign(set, changes);
	localStorage.setItem("ears", JSON.stringify(set));
}

const lab = await (await ask("/lab")).json();
const SERVICES = {
	elevenlabs: { name: "ElevenLabs", page: "https://elevenlabs.io/app/settings/api-keys" },
	openrouter: { name: "OpenRouter", page: "https://openrouter.ai/settings/keys" },
	deepseek: { name: "DeepSeek", page: "https://platform.deepseek.com/api_keys" },
};
const usable = (m) => m.from === "cloudflare" || lab.keys.includes(m.from);
const chosen = () => lab.models.filter((m) => set.models.includes(m.id) && usable(m));

// ---------- One sentence ----------

const times = new Map(); // model → how long it took each time
const usual = (id) => {
	const all = [...(times.get(id) ?? [])].sort((a, b) => a - b);
	return all.length ? all[all.length >> 1] : undefined;
};

/** `ended`: when the user stopped speaking, if they just did. */
const hear = tried(async (samples, ended) => {
	const models = chosen();
	if (!models.length) throw new Error("Tick at least one model.");
	if (models.length > lab.most) throw new Error(`Tick at most ${lab.most} models at once.`);
	const recording = wav(samples);
	const rows = new Map(models.map((m) => [m.id, el("div", { class: "wrote" }, el("small", {}, nameOf(m)), el("b", {}, "…"), el("p", { dir: "auto" }))]));
	const list = el("div", {}, [...rows.values()]);
	const card = el("article", { class: "card" },
		el("div", { class: "head" }, el("small", {}, `${seconds((samples.length / RATE) * 1000)} of sound`), el("span", {},
			el("button", { type: "button", class: "button small", onclick: tried(() => play(recording)) }, "Play"),
			el("button", { type: "button", class: "button small", onclick: () => hear(samples) }, "Try again"))),
		list);
	$("feed").querySelector(":scope > .nothing")?.remove();
	$("feed").prepend(card);

	const body = new FormData();
	body.append("language", set.language === "mixed" ? "" : set.language);
	for (const m of models) body.append("model", m.id);
	body.append("file", recording, "audio.wav");
	let done = 0;
	try {
		for await (const { model, text, failed, ms } of lines(await ask("/hear", { method: "POST", body }))) {
			const row = rows.get(model);
			rows.delete(model);
			row.children[1].textContent = failed ? "Failed" : seconds(ms);
			row.children[2].textContent = failed ?? (text || "(heard nothing)");
			if (failed || !text) row.children[2].className = failed ? "failed" : "nothing";
			if (failed) continue;
			times.set(model, [...(times.get(model) ?? []), ms]);
			list.insertBefore(row, list.children[done++]);
			if (ended) row.children[0].append(` · ${seconds(performance.now() - ended)} after you stopped`);
		}
	} finally {
		for (const row of rows.values()) row.children[1].textContent = "Failed";
		drawModels();
	}
});

async function* lines(r) {
	const reader = r.body.pipeThrough(new TextDecoderStream()).getReader();
	let buffer = "";
	for (let next; !(next = await reader.read()).done; ) {
		const all = (buffer + next.value).split("\n");
		buffer = all.pop();
		for (const line of all) if (line) yield JSON.parse(line);
	}
}

let sound; // made at the first tap, as browsers want it
async function play(recording) {
	sound ??= new AudioContext();
	const source = new AudioBufferSourceNode(sound, { buffer: await sound.decodeAudioData(await recording.arrayBuffer()) });
	source.connect(sound.destination);
	source.start();
}

// ---------- The microphone ----------

/** The microphone stops by itself after this long without a voice: Live costs as long as it is open. */
const FORGOTTEN_MS = 180_000;
let stopListening;
let shown = 0;
function showSound(piece, state) {
	if (performance.now() - shown < 60) return;
	shown = performance.now();
	$("level").style.width = `${Math.min(100, Math.max(0, (20 * Math.log10(loud(piece) / 32768 + 1e-6) + 55) * 2.4))}%`;
	$("state").textContent = state;
}
function silent() {
	$("mic").textContent = "Start listening";
	$("state").textContent = "The microphone is off";
	$("level").style.width = "0";
}

/** Each sentence to every ticked model. */
async function compare() {
	const sentences = new Sentences(set.pause);
	const close = await openMicrophone((piece) => {
		sentences.pause = set.pause;
		const said = sentences.hear(piece);
		// The pause that ended it is part of the wait.
		if (said) void hear(said, performance.now() - set.pause);
		showSound(piece, sentences.hearing ? "Hearing you" : "Listening");
	}, set.listening.boost);
	return () => {
		close();
		// In the middle of a sentence, that ends it, without the pause.
		const said = sentences.end();
		if (said) void hear(said, performance.now());
	};
}

/** Everything to Scribe v3 Live, while it is said. */
async function live() {
	const sentences = new Sentences(set.longest); // only to know when someone speaks
	const opened = performance.now();
	const early = []; // said before there is a connection
	let session;
	const pass = ask("/live", { method: "POST" }).then((r) => r.json());
	pass.catch(() => {});
	const close = await openMicrophone((piece) => {
		sentences.hear(piece);
		if (session) session.hear(piece);
		else early.push(piece);
		showSound(piece, sentences.hearing ? "Hearing you" : "Listening");
		if (performance.now() - Math.max(opened, sentences.spoke) > FORGOTTEN_MS) {
			stopListening?.();
			problem("Nobody spoke for three minutes, so the microphone was turned off.");
		}
	}, set.listening.boost);
	const { token } = await pass.catch((e) => {
		close();
		throw e;
	});
	session = new Live({
		token,
		language: set.language,
		longest: set.longest,
		scribe: set.listening,
		me: myVoice(),
		embed: (sound) => voiceOf(sound),
		like: () => set.listening.like,
		onUnknown: (why) => problem(`Your voice can't be recognised: ${why}`),
		onSaid: (said) => showSaid(said, performance.now() - sentences.spoke),
		onDraft: showDraft,
		onLost: (why) => {
			stopListening?.();
			problem(why);
		},
	});
	for (const piece of early) session.hear(piece);
	return () => {
		close();
		session.finish();
	};
}

$("mic").addEventListener("click", tried(async () => {
	if (stopListening) return stopListening();
	$("mic").disabled = true;
	for (const radio of modes) radio.disabled = true;
	try {
		const stop = await (set.mode === "live" ? live : compare)();
		stopListening = () => {
			stopListening = undefined;
			for (const radio of modes) radio.disabled = false;
			stop();
			silent();
		};
		$("mic").textContent = "Stop listening";
	} catch (e) {
		for (const radio of modes) radio.disabled = false;
		throw e;
	} finally {
		$("mic").disabled = false;
	}
}));

// ---------- Whose voice it is ----------

let voices; // the worker, once it is needed
const asked = new Map();
let voiceState = "";
function voiceOf(sound) {
	if (!voices) {
		voiceState = "Loading the voice model, 30 MB, only once…";
		voices = new Worker("/voice.js", { type: "module" });
		voices.onmessage = ({ data }) => {
			if (data.id === undefined) {
				voiceState = data.failed ? `The voice model failed: ${data.failed}` : "";
				return drawVoice();
			}
			const { done, failed } = asked.get(data.id);
			asked.delete(data.id);
			if (data.failed) failed(new Error(data.failed));
			else done(data);
		};
		voices.onerror = () => {
			voiceState = "The voice model can't run in this browser.";
			for (const { failed } of asked.values()) failed(new Error(voiceState));
			asked.clear();
			drawVoice();
		};
	}
	return new Promise((done, failed) => {
		const id = crypto.randomUUID();
		asked.set(id, { done, failed });
		voices.postMessage({ id, sound });
	});
}
let mine; // { sample, voice }: of the sample that is saved now
function myVoice() {
	const sample = localStorage.getItem("voice");
	if (!sample) return undefined;
	if (mine?.sample !== sample) {
		mine = { sample, voice: voiceOf(unpack(sample)).then((v) => v.voice) };
		mine.voice.catch(() => {});
	}
	return mine.voice;
}

// ---------- What Live wrote ----------

let draft;
function showDraft(text) {
	if (!text) return void (draft?.remove(), (draft = undefined));
	draft ??= el("article", { class: "card draft" }, el("p", { dir: "auto" }));
	draft.firstChild.textContent = text;
	if (!draft.isConnected) $("feed").prepend(draft);
}
/** What was said, oldest first: { said, at, forIt, answer }. The gate and whoever answers look back at it. */
const conversation = [];
const REMEMBERED_MS = 600_000;

/** `said` changes later, as the speakers are found out: it gets a `redraw`. */
function showSaid(said, waited) {
	$("feed").querySelector(":scope > .nothing")?.remove();
	const line = { said, at: Date.now(), ended: performance.now() - waited };
	conversation.push(line);
	const parts = el("div");
	const verdict = el("div", { class: "head" }, el("p", {}, "…"));
	line.shown = el("div", { class: "answer", hidden: true });
	const card = el("article", { class: "card" }, parts, verdict, line.shown, el("small", {}, `Written down ${seconds(waited)} after the last word`));
	said.redraw = () => {
		parts.replaceChildren(...said.parts().map(({ who, alikeness, text }) => el("div", { class: `spoken${who === "You" ? " you" : ""}` }, who && el("small", {}, alikeness === undefined ? who : `${who} · ${Math.round(Math.max(0, alikeness) * 100)}% like your voice`), el("p", { dir: "auto" }, text))));
		// It turned out later who spoke.
		if (line.byYou !== undefined && line.byYou !== byYou(said) && !line.corrected) void judge(line, card, verdict);
	};
	said.redraw();
	$("feed").prepend(card);
	void said.settled.then(() => judge(line, card, verdict));
}

/** Too short a word to know may be the user's. */
const maybeYou = (said, who) => !said.knowsYou || who === "You" || who === "Maybe you";
const byYou = (said) => said.parts().some(({ who }) => maybeYou(said, who));

/** Decides whether it was for the assistant. */
async function judge(line, card, verdict) {
	const { called: name, gate, enough } = set;
	line.byYou = byYou(line.said);
	const linesOf = ({ said, at, forIt }) => said.parts().map(({ who, text }) => ({ who: who === "You" ? "Your owner" : who === "Maybe you" ? "Someone, maybe your owner" : who, text, ago: (Date.now() - at) / 1000, forIt: maybeYou(said, who) ? forIt : false, mine: maybeYou(said, who) }));
	const show = (why) => {
		card.classList.toggle("for", line.forIt);
		verdict.replaceChildren(el("p", {}, el("b", {}, line.forIt ? `For ${name}` : `Not for ${name}`), el("small", {}, why)), el("button", { type: "button", class: "button small", onclick: () => {
			// The next sentences are judged by what it really was.
			line.forIt = !line.forIt;
			line.corrected = true;
			show("You corrected this");
			line.ended = undefined; // how long it took says nothing now
			reply(line);
		} }, "Wrong"));
	};
	const all = linesOf(line);
	const now = all.filter((l) => l.mine);
	if (!now.length) {
		line.forIt = false;
		reply(line);
		return show("Someone else spoke");
	}
	const before = conversation.slice(0, conversation.indexOf(line)).filter((l) => Date.now() - l.at < REMEMBERED_MS);
	try {
		const { sure, ms } = await (await ask("/gate", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ name, gate, before: [...before.flatMap((l) => [...linesOf(l), ...(l.answer ? [{ who: "You", text: l.answer, ago: (Date.now() - l.answered) / 1000 }] : [])]), ...all.filter((l) => !l.mine)], now }) })).json();
		if (line.corrected) return;
		line.forIt = sure >= enough;
		show(`${Math.round(sure * 100)}% sure it is, decided in ${seconds(ms)}`);
		reply(line);
	} catch (e) {
		verdict.replaceChildren(el("p", { class: "failed" }, `Couldn't decide: ${e.message}`));
	}
}

/** The answer that is being written. */
let answering;
/** Has a sentence answered if it was for the assistant, once, and takes the answer back if it wasn't. */
async function reply(line) {
	if (line.forIt === !!line.reply) return;
	if (!line.forIt) {
		line.reply.abort();
		line.reply = line.answer = undefined;
		line.shown.hidden = true;
		return;
	}
	const { called, answerer, thinking } = set;
	const mine = (l) => l.said.parts().filter(({ who }) => maybeYou(l.said, who)).map(({ text }) => text.trim()).join(" ");
	const turns = conversation.slice(0, conversation.indexOf(line) + 1).filter((l) => l.forIt).flatMap((l) => [{ role: "user", text: mine(l) }, ...(l !== line && l.answer ? [{ role: "assistant", text: l.answer }] : [])]);
	// Whoever says more before the answer is there gets one answer to all of it.
	answering?.abort();
	const stop = (answering = line.reply = new AbortController());
	const text = el("p", { dir: "auto" }, "…");
	const about = el("small", {}, lab.answerers.find((a) => a.id === answerer).name);
	line.shown.replaceChildren(el("small", {}, called), text, about);
	line.shown.hidden = false;
	const began = performance.now();
	let answer = "";
	try {
		const r = await ask("/answer", { method: "POST", signal: stop.signal, headers: { "content-type": "application/json" }, body: JSON.stringify({ name: called, model: answerer, thinking, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone, turns }) });
		for await (const m of lines(r)) {
			if (m.failed) throw new Error(m.failed);
			if (!m.text) continue;
			if (!answer) about.append(` · first words after ${seconds(performance.now() - began)}${line.ended === undefined ? "" : `, ${seconds(performance.now() - line.ended)} after you stopped`}`);
			text.textContent = answer += m.text;
		}
		if (!answer) throw new Error("It answered nothing");
		line.answer = answer;
		line.answered = Date.now();
		about.append(` · done after ${seconds(performance.now() - began)}`);
	} catch (e) {
		if (stop.signal.aborted) {
			if (line.reply === stop) text.textContent = answer ? `${answer} …` : "You went on";
			return;
		}
		text.className = "failed";
		text.textContent = `No answer: ${e.message}`;
	} finally {
		if (answering === stop) answering = undefined;
	}
}

$("answerer").append(...lab.answerers.map(({ id, name }) => el("option", { value: id, selected: id === set.answerer }, name)));
$("answerer").addEventListener("change", (e) => {
	change({ answerer: e.target.value });
	drawChatGpt();
});
$("thinking").value = set.thinking;
$("thinking").addEventListener("change", (e) => change({ thinking: e.target.value }));

/** What the chosen model still needs. `code`: a sign-in at ChatGPT that has begun. */
function drawChatGpt(code) {
	const { from } = lab.answerers.find((a) => a.id === set.answerer);
	const button = (name, onclick) => el("button", { type: "button", class: "button small", onclick: tried(onclick) }, name);
	const connect = async () => {
		const code = await (await ask("/chatgpt/connect", { method: "POST" })).json();
		drawChatGpt(code);
		try {
			while (!lab.connected) {
				await new Promise((done) => setTimeout(done, code.intervalSec * 1000));
				({ connected: lab.connected } = await (await ask("/chatgpt/poll", { method: "POST" })).json());
			}
		} finally {
			drawChatGpt();
		}
	};
	const disconnect = async () => {
		await ask("/chatgpt", { method: "DELETE" });
		lab.connected = false;
		drawChatGpt();
	};
	let parts = [];
	if (from === "deepseek") parts = lab.keys.includes("deepseek") ? [] : [el("p", {}, "It needs your DeepSeek key, under Keys.")];
	else if (lab.connected) parts = [el("p", {}, "Answers on your ChatGPT plan."), button("Disconnect ChatGPT", disconnect)];
	else if (code) parts = [el("p", {}, "Open ", el("a", { href: code.url, target: "_blank", rel: "noreferrer" }, "ChatGPT's sign-in page"), " and enter this code:"), el("p", { class: "code" }, code.userCode)];
	else parts = [el("p", {}, "It needs your ChatGPT plan."), button("Connect ChatGPT", connect)];
	$("chatgpt").hidden = !parts.length;
	$("chatgpt").replaceChildren(...parts);
}
drawChatGpt();

$("name").value = set.called;
$("name").addEventListener("change", (e) => {
	change({ called: e.target.value.trim() || "Jarvis" });
	e.target.value = set.called;
});
$("gate").append(...lab.gates.map(({ id, name }) => el("option", { value: id, selected: id === set.gate }, name)));
$("gate").addEventListener("change", (e) => change({ gate: e.target.value }));
const showEnough = () => ($("enoughs").textContent = `${Math.round(set.enough * 100)}%`);
$("enough").value = set.enough;
$("enough").addEventListener("input", (e) => {
	change({ enough: Number(e.target.value) });
	showEnough();
});
showEnough();
$("forget").addEventListener("click", () => {
	answering?.abort();
	conversation.length = 0;
	$("feed").replaceChildren();
	draft = undefined;
});

// ---------- Scribe's settings ----------

function drawScribe() {
	const now = set.listening;
	const save = (changes) => change({ listening: { ...set.listening, ...changes } });
	const about = (name, text) => el("span", {}, name, el("small", {}, text));
	const check = (key, name, text, also = {}) =>
		el("label", { class: "check" }, el("input", { type: "checkbox", checked: now[key], onchange: (e) => {
			save({ [key]: e.target.checked, ...(e.target.checked && also) });
			drawScribe();
		} }), about(name, text));
	const range = (key, min, max, step, show, name, text) => {
		const value = el("output", {}, show(now[key]));
		return el("label", { class: "knob" }, about(name, text), el("span", { class: "range" }, el("input", { type: "range", min, max, step, value: now[key], oninput: (e) => {
			save({ [key]: Number(e.target.value) });
			value.textContent = show(set.listening[key]);
		} }), value));
	};
	const percent = (v) => `${Math.round(v * 100)}%`;
	const ms = (v) => `${v} ms`;
	const words = el("div", { class: "words" });
	const drawWords = () =>
		words.replaceChildren(...set.listening.words.map((word) => el("button", { type: "button", class: "button small", "aria-label": `Remove ${word}`, onclick: () => {
			save({ words: set.listening.words.filter((w) => w !== word) });
			drawWords();
		} }, `${word} ×`)));
	drawWords();
	const addWord = (e) => {
		e.preventDefault();
		const typed = e.target.word.value.split(/[,،]/).map((w) => w.trim()).filter(Boolean);
		save({ words: [...new Set([...set.listening.words, ...typed])].slice(0, 100) });
		e.target.reset();
		drawWords();
	};
	$("settings").replaceChildren(
		el("small", {}, "They count from the next time you press Start listening."),
		check("guess", "Guess when you have finished", "From what you say, not only from the pause."),
		...(now.guess
			? [
					range("finished", 0.7, 0.95, 0.01, percent, "Ends the sentence when this sure", "Lower is faster, and cuts you off more."),
					range("shortPause", 100, 2500, 50, ms, "Pause that is enough if you seem finished", "For short answers like “yes”."),
				]
			: []),
		check("boost", "Boost quiet sound", "Hears you from further away, and everyone else too."),
		range("like", 0.2, 0.7, 0.01, percent, "Counts as you from", "Lower if it doesn't know you, higher if it takes others for you."),
		range("loudness", 0.1, 0.9, 0.05, percent, "Counts as speech from", "Higher ignores more noise, and quiet speech."),
		range("minSpeech", 50, 2000, 50, ms, "Shortest speech", "Anything shorter is ignored."),
		range("minSilence", 50, 2000, 50, ms, "Shortest silence", "Anything shorter isn't a pause."),
		check("speakers", "Tell people apart", "Speaker 1, Speaker 2. Your own voice is known without it.", { filter: false }),
		...(now.speakers ? [check("names", "Guess people's names", "From what is said, like “Hi Sara”.")] : []),
		check("filter", "Ignore voices in the background", "Can't be used together with telling people apart.", { speakers: false }),
		check("tidy", "Leave out “um” and repeated words", "Writes it down cleaner than it was said."),
		el("form", { class: "knob", onsubmit: addWord },
			about("Words to listen for", "Type one and press Enter. Costs about $0.08 more an hour if there are any."),
			words,
			el("span", { class: "range" }, el("input", { name: "word", class: "input", maxlength: 50, autocomplete: "off", enterkeyhint: "done", "aria-label": "Word to listen for" }), el("button", { class: "button small" }, "Add"))),
		el("button", { type: "button", class: "button small", onclick: () => {
			save(SCRIBE);
			drawScribe();
		} }, "Back to the usual"),
	);
}

// ---------- Your voice ----------

const SAMPLE_SECONDS = 12;
function drawVoice() {
	const has = localStorage.getItem("voice");
	const learn = tried(async () => {
		if (stopListening) throw new Error("Stop listening first.");
		const pieces = [];
		$("mic").disabled = true;
		const left = el("p", { class: "count", role: "status" });
		$("teach").replaceChildren(el("p", {}, "Speak now, the way you always do, about anything and in any language. Only you should speak."), left);
		try {
			await new Promise((done, failed) => {
				let close;
				openMicrophone((piece) => {
					pieces.push(piece);
					left.textContent = `${Math.ceil(SAMPLE_SECONDS - pieces.length / 100)} s left`;
					if (pieces.length >= SAMPLE_SECONDS * 100 && close) done(close());
				}, set.listening.boost).then((c) => (close = c), failed);
			});
			const voiced = pieces.filter((p) => loud(p) > 150).length;
			if (voiced < pieces.length / 4) throw new Error("There was hardly any voice in it. Try again, a little louder.");
			localStorage.setItem("voice", pack(join(pieces)));
			myVoice();
		} finally {
			$("mic").disabled = false;
			drawVoice();
		}
	});
	$("teach").replaceChildren(
		el("p", {}, has ? "Saved in this browser, where it is compared with whoever speaks. The assistant listens only to you." : `Speak for ${SAMPLE_SECONDS} seconds, and the assistant listens only to you. Without it, anyone can command it.`),
		...(voiceState ? [el("p", { role: "status" }, voiceState)] : []),
		el("div", { class: "buttons" },
			el("button", { type: "button", class: "button small", onclick: learn }, has ? "Record again" : "Record my voice"),
			has && el("button", { type: "button", class: "button small", onclick: tried(() => play(wav(unpack(has)))) }, "Play"),
			has && el("button", { type: "button", class: "button small", onclick: () => {
				const url = URL.createObjectURL(wav(unpack(has)));
				el("a", { href: url, download: "my-voice.wav" }).click();
				setTimeout(() => URL.revokeObjectURL(url), 60_000);
			} }, "Download"),
			has && el("button", { type: "button", class: "button small", onclick: () => {
				localStorage.removeItem("voice");
				drawVoice();
			} }, "Remove")),
	);
}

// ---------- What to try ----------

$("language").append(...LANGUAGES.map(([code, name]) => el("option", { value: code, selected: code === set.language }, name)));
$("language").addEventListener("change", (e) => change({ language: e.target.value }));
const modes = [...document.querySelectorAll("input[name=mode]")];
function drawMode() {
	const isLive = set.mode === "live";
	for (const radio of modes) radio.checked = radio.value === set.mode;
	$("voice").hidden = $("assistant").hidden = $("scribe").hidden = !isLive;
	$("list").hidden = isLive;
	$("pausing").textContent = isLive ? "Longest pause in a sentence" : "Pause that ends a sentence";
	const pause = $("pause");
	[pause.min, pause.max] = isLive ? [500, 3000] : [200, 1500];
	pause.value = isLive ? set.longest : set.pause;
	$("paused").textContent = seconds(pause.value);
	const intro = $("intro");
	if (intro)
		intro.textContent = !isLive
			? "Say something. Every model you ticked writes down the same sentence, and you see what each wrote and how long it took, the fastest first."
			: lab.keys.includes("elevenlabs")
				? "Press Start listening and talk. It writes down who said what, and decides whether each sentence was for the assistant. It costs $0.22 an hour for as long as the microphone is on, also while nobody speaks."
				: "Live runs on ElevenLabs. Give your key under Keys first.";
}
for (const radio of modes)
	radio.addEventListener("change", () => {
		change({ mode: radio.value });
		drawMode();
	});
$("pause").addEventListener("input", (e) => {
	change({ [set.mode === "live" ? "longest" : "pause"]: Number(e.target.value) });
	$("paused").textContent = seconds(e.target.value);
});

// On a phone the sentences come right after it.
$("list").open = matchMedia("(min-width: 62rem)").matches;
const nameOf = (m) => (m.from === "openrouter" ? m.name : `${m.name} (${SERVICES[m.from]?.name ?? "Cloudflare"})`);
const count = () => ($("ticked").textContent = `${chosen().length} ticked`);
function drawModels() {
	count();
	const find = $("find").value.trim().toLowerCase();
	const found = lab.models.filter((m) => nameOf(m).toLowerCase().includes(find));
	const one = (m) => {
		const ms = usual(m.id);
		return el("label", { class: usable(m) ? null : "off" },
			el("input", { type: "checkbox", checked: usable(m) && set.models.includes(m.id), disabled: !usable(m), onchange: (e) => {
				change({ models: e.target.checked ? [...set.models, m.id] : set.models.filter((id) => id !== m.id) });
				count();
			} }),
			el("span", {}, m.name, ms !== undefined && el("small", {}, `Usually ${seconds(ms)}`)));
	};
	const group = (title, all) => (all.length ? [el("h3", {}, title), ...all.map(one)] : []);
	const of = (from, name) => {
		const all = found.filter((m) => m.from === from);
		return group(`On ${name}${all.length && !usable(all[0]) ? ", once you gave a key" : ""}`, all);
	};
	const parts = [...of("cloudflare", "Cloudflare"), ...Object.entries(SERVICES).flatMap(([id, { name }]) => of(id, name))];
	$("models").replaceChildren(...(parts.length ? parts : [el("p", { class: "nothing" }, "No model is called that.")]));
}
$("find").addEventListener("input", drawModels);

function drawKeys() {
	$("keys").replaceChildren(...Object.entries(SERVICES).map(([id, { name, page }]) => {
		const has = lab.keys.includes(id);
		const now = (keys) => {
			lab.keys = keys;
			drawKeys();
			drawModels();
			drawMode();
			drawChatGpt();
		};
		if (has)
			return el("div", { class: "head" }, el("p", {}, `${name}: saved`), el("button", { type: "button", class: "button small", "aria-label": `Remove the ${name} key`, onclick: tried(async () => {
				await ask(`/keys/${id}`, { method: "DELETE" });
				now(lab.keys.filter((k) => k !== id));
			}) }, "Remove"));
		const failed = el("p", { class: "failed", role: "alert" });
		return el("form", { onsubmit: async (e) => {
			e.preventDefault();
			const button = e.target.querySelector("button");
			button.disabled = true;
			failed.textContent = "";
			try {
				await ask(`/keys/${id}`, { method: "PUT", headers: { "content-type": "application/json" }, body: JSON.stringify({ key: e.target.key.value }) });
				// The first is what the key was given for.
				const all = lab.models.filter((m) => m.from === id);
				if (id === "elevenlabs" && !set.models.includes(all[0].id)) change({ models: [...set.models, all[0].id] });
				now([...lab.keys, id]);
			} catch (problem) {
				failed.textContent = problem.message;
				button.disabled = false;
			}
		} }, el("p", {}, `${name}: `, el("a", { href: page, target: "_blank", rel: "noreferrer" }, "get a key")), el("span", {}, el("input", { name: "key", class: "input", type: "password", required: true, autocomplete: "off", "aria-label": `${name} key` }), el("button", { class: "button small" }, "Save")), failed);
	}), el("small", {}, "Kept on the server and never shown again. Every sentence uses a little of the credit there."));
}
drawMode();
drawScribe();
myVoice();
drawVoice();
drawModels();
drawKeys();
