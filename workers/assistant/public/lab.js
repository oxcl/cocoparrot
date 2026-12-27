import { MOST } from "./embed.js";
import { Live } from "./live.js";
import { join, loud, openMicrophone, pack, Speech, unpack, wav } from "./sound.js";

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
	// The settings lie over the page.
	$("problem").textContent = $("wrong").textContent = text ?? "";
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
	language: "",
	called: "Jarvis",
	listening: {},
	gate: "@cf/cloudflare/clef-2",
	enough: 0.5,
	early: true,
	finished: 0.5,
	answerer: "@cf/deepseek-ai/deepseek-v4.1-flash-1214",
	thinking: "none",
	...JSON.parse(localStorage.getItem("ears") ?? "{}"),
};
/** How Scribe v3 Live listens, unless changed: less to the background than ElevenLabs' own 0.4 and 100 ms. */
const SCRIBE = { guess: true, finished: 0.9, shortPause: 400, longest: 1200, alike: 0.35, boost: false, loudness: 0.65, minSpeech: 250, minSilence: 100, speakers: true, names: false, filter: false, tidy: false, words: [] };
set.listening = { ...SCRIBE, ...set.listening };
function change(changes) {
	Object.assign(set, changes);
	localStorage.setItem("ears", JSON.stringify(set));
}

const lab = await (await ask("/lab")).json();
const SERVICES = {
	elevenlabs: { name: "ElevenLabs", about: "hears you", page: "https://elevenlabs.io/app/settings/api-keys" },
	deepseek: { name: "DeepSeek", about: "for DeepSeek Flash with your own key", page: "https://platform.deepseek.com/api_keys" },
};
const answerer = () => lab.answerers.find((a) => a.id === set.answerer);

// ---------- What is still missing ----------

function openSettings(part) {
	if (part) $(part).open = true;
	if (!$("sheet").open) $("sheet").showModal();
}
/** What to do before the first word, or what to say. */
function drawStart() {
	const { from, name } = answerer();
	const steps = [
		[lab.keys.includes("elevenlabs"), "Give your ElevenLabs key", "It writes down what you say.", "accounts"],
		[from === "cloudflare" || (from === "chatgpt" ? lab.connected : lab.keys.includes(from)), from === "chatgpt" ? "Connect ChatGPT" : "Give your DeepSeek key", `${name} answers with it. You can pick another one at the top.`, "accounts"],
		[!!localStorage.getItem("voice"), "Record your voice", "So that it listens only to you.", "voice"],
	].filter(([done]) => !done);
	$("start").hidden = !steps.length && conversation.length > 0;
	$("start").replaceChildren(
		...(steps.length
			? [el("h1", {}, "Before you start"), ...steps.map(([, what, why, part]) => el("button", { type: "button", class: "step", onclick: () => openSettings(part) }, el("b", {}, what), el("small", {}, why)))]
			: [el("h1", {}, `Talk to ${set.called}`), el("p", {}, `Tap the microphone and say “${set.called}, …”. Under each answer you see where the time went.`)]),
	);
}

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
	const level = Math.min(1, Math.max(0, ((20 * Math.log10(loud(piece) / 32768 + 1e-6) + 55) * 2.4) / 100));
	$("mic").style.boxShadow = `0 0 0 ${(level * 0.9).toFixed(2)}rem color-mix(in srgb, var(--accent) 30%, transparent)`;
	if ($("state").textContent !== state) $("state").textContent = state;
}
function drawMic() {
	$("mic").setAttribute("aria-pressed", String(!!stopListening));
	$("mic").setAttribute("aria-label", stopListening ? "Stop listening" : "Start listening");
	$("mic").style.boxShadow = "";
	$("state").textContent = stopListening ? "Listening, tap to stop" : "Tap to talk";
}

/** Everything to Scribe v3 Live, while it is said. */
async function live() {
	const speech = new Speech();
	const opened = performance.now();
	quietFor = () => performance.now() - speech.spoke;
	const early = []; // said before there is a connection
	let session;
	const pass = ask("/live", { method: "POST" }).then((r) => r.json());
	pass.catch(() => {});
	const close = await openMicrophone((piece) => {
		speech.hear(piece);
		if (session) session.hear(piece);
		else early.push(piece);
		showSound(piece, speech.going ? "Hearing you" : "Listening, tap to stop");
		if (performance.now() - Math.max(opened, speech.spoke) > FORGOTTEN_MS) {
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
		longest: set.listening.longest,
		scribe: set.listening,
		me: myVoice(),
		embed: (sound) => voiceOf(sound),
		like: () => set.listening.alike,
		onUnknown: (why) => problem(`Your voice can't be recognised: ${why}`),
		quiet: () => performance.now() - speech.spoke,
		ask: (text) => {
			const first = unfinished();
			return decide([{ who: "Your owner", text: [first && textOf(first), text].filter(Boolean).join(" ") }], first);
		},
		forIt: ({ sure }) => set.early && sure >= set.enough,
		finished: ({ finished }) => finished >= set.finished,
		onSaid: (said, verdict) => showSaid(said, speech.spoke, verdict),
		onTakenBack: takeBack,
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
	if (!lab.keys.includes("elevenlabs")) return openSettings("accounts");
	$("mic").disabled = true;
	$("state").textContent = "Starting…";
	try {
		const stop = await live();
		stopListening = () => {
			stopListening = undefined;
			stop();
			drawMic();
		};
	} finally {
		$("mic").disabled = false;
		drawMic();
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
		// The model takes only a few seconds at once: together they say more.
		const sound = unpack(sample);
		const pieces = [];
		for (let at = 0; at + MOST / 2 <= sound.length; at += MOST) pieces.push(sound.slice(at, at + MOST));
		mine = { sample, voice: Promise.all(pieces.map(voiceOf)).then((all) => {
			const sum = all.flatMap(({ voice }) => (voice ? [voice] : [])).reduce((a, b) => a.map((v, i) => v + b[i]));
			const length = Math.hypot(...sum);
			return sum.map((v) => v / length);
		}) };
		mine.voice.catch(() => {});
	}
	return mine.voice;
}

// ---------- The conversation ----------

/** Does something to the page, and stays at its end if that is where one was. */
function atEnd(change) {
	const page = document.documentElement;
	const was = page.scrollHeight - page.scrollTop - innerHeight < 120;
	change();
	if (was) page.scrollTop = page.scrollHeight;
}

let draft;
function showDraft(text) {
	atEnd(() => {
		if (!text) return void (draft?.remove(), (draft = undefined));
		draft ??= el("div", { class: "said mine draft" }, el("p", { class: "bubble", dir: "auto" }));
		draft.firstChild.textContent = text;
		$("feed").append(draft);
	});
}
/** What was said, oldest first: { said, at, times, forIt, answer }. The gate and whoever answers look back at it. */
const conversation = [];
const REMEMBERED_MS = 600_000;

/** For how long nobody spoke, while the microphone is on. */
let quietFor = () => Infinity;
/** Less than this, by the gate, and a sentence waits for its rest. */
const UNFINISHED = 0.3;
const REST_MS = 1200;
const textOf = (line) => line.said.parts().map(({ text }) => text.trim()).join(" ");
/** The user's last sentence, if Scribe ended it in the middle. `line`: the one after it. */
function unfinished(line) {
	const last = conversation[(line ? conversation.indexOf(line) : conversation.length) - 1];
	return last?.byYou && last.gate?.finished < UNFINISHED && !last.answer && !last.corrected && Date.now() - last.at < 10_000 ? last : undefined;
}
/** Makes one sentence of it and the one before, if that wasn't over. */
function joinUp(line) {
	const first = unfinished(line);
	if (!first) return;
	conversation.splice(conversation.indexOf(first), 1);
	first.reply?.abort();
	first.reply = undefined;
	first.shown.hidden = true;
	first.card.remove();
	line.first = first;
	const own = line.said.parts;
	line.said.parts = () => {
		const [start, rest] = [first.said.parts(), own()];
		return start.at(-1).who === rest[0].who ? [...start.slice(0, -1), { ...rest[0], text: `${start.at(-1).text.trim()} ${rest[0].text.trim()}` }, ...rest.slice(1)] : [...start, ...rest];
	};
	line.said.redraw();
}
/** The user went on: what was taken for a whole sentence wasn't one. */
function takeBack(said) {
	const at = conversation.findIndex((l) => l.said === said);
	if (at < 0) return;
	const [line] = conversation.splice(at, 1);
	line.reply?.abort();
	if (line.first) {
		line.first.at = Date.now();
		conversation.splice(at, 0, line.first);
		line.card.replaceWith(line.first.card);
	} else line.card.remove();
}

/** `said` changes later, as the speakers are found out: it gets a `redraw`. `ended`: when the last word was over. `early`: what was
 *  decided before ElevenLabs said that the sentence is over. */
function showSaid(said, ended, early) {
	const line = { said, at: Date.now(), times: { ended, drafted: Math.max(ended, said.drafted ?? performance.now()), written: performance.now() }, verdict: el("div", { class: "verdict" }, el("small", {}, "…")), shown: el("div", { class: "answer", hidden: true }) };
	conversation.push(line);
	const parts = el("div", { class: "parts" });
	line.card = el("article", {}, parts, line.verdict, line.shown);
	said.redraw = () => {
		parts.replaceChildren(...said.parts().map(({ who, alikeness, text }) => {
			const mine = maybeYou(said, who);
			const about = [who === "You" ? undefined : who, alikeness !== undefined && `${Math.round(Math.max(0, alikeness) * 100)}% like your voice`].filter(Boolean).join(" · ");
			return el("div", { class: `said${mine ? " mine" : ""}` }, about && el("small", {}, about), el("p", { class: "bubble", dir: "auto" }, text));
		}));
		// It turned out later who spoke.
		if (conversation.includes(line) && line.byYou !== undefined && line.byYou !== byYou(said) && !line.corrected) void judge(line);
	};
	said.redraw();
	atEnd(() => {
		$("feed").append(line.card);
		drawStart();
	});
	if (early) {
		line.times = { ended, drafted: Math.max(ended, early.drafted) };
		line.byYou = byYou(said);
		joinUp(line);
		return showVerdict(line, early);
	}
	void said.settled.then(() => {
		line.times.known = performance.now();
		if (byYou(said)) joinUp(line);
		return judge(line);
	});
}

/** Too short a word to know may be the user's. */
const maybeYou = (said, who) => !said.knowsYou || who === "You" || who === "Maybe you";
const byYou = (said) => said.parts().some(({ who }) => maybeYou(said, who));

/** What someone said, for the gate. */
const linesOf = ({ said, at, forIt }) => said.parts().map(({ who, text }) => ({ who: who === "You" ? "Your owner" : who === "Maybe you" ? "Someone, maybe your owner" : who, text, ago: (Date.now() - at) / 1000, forIt: maybeYou(said, who) ? forIt : false, mine: maybeYou(said, who) }));
/** Asks the gate about what was just said. `line`: where it stands, if it is in the conversation already. */
async function decide(now, line, others = []) {
	const before = (line ? conversation.slice(0, conversation.indexOf(line)) : conversation).filter((l) => Date.now() - l.at < REMEMBERED_MS);
	const said = before.flatMap((l) => [...linesOf(l), ...(l.answer ? [{ who: "You", text: l.answer, ago: (Date.now() - l.answered) / 1000 }] : [])]);
	return (await ask("/gate", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ name: set.called, gate: set.gate, before: [...said, ...others], now }) })).json();
}

/** `why`: what the gate says, or words. */
function showVerdict(line, why) {
	const { called: name } = set;
	const show = (why) => {
		line.card.classList.toggle("for", line.forIt);
		line.verdict.replaceChildren(el("small", {}, `${line.forIt ? `For ${name}` : `Not for ${name}`} · ${why}`), el("button", { type: "button", onclick: () => {
			// The next sentences are judged by what it really was.
			line.forIt = !line.forIt;
			line.corrected = true;
			line.times = {}; // how long it took says nothing now
			show("you said so");
			reply(line);
		} }, line.forIt ? "It wasn't" : "It was"));
		line.verdict.classList.toggle("mine", line.byYou);
	};
	if (typeof why === "object") {
		const { sure, finished } = why;
		line.forIt = sure >= set.enough;
		line.gate = why;
		const percent = (n) => `${Math.round(n * 100)}%`;
		show(`${percent(sure)} sure${line.forIt ? "" : `, needs ${percent(set.enough)}`} · ${percent(finished)} finished`);
		if (line.forIt && !line.reply && finished < UNFINISHED) return void setTimeout(waitForRest, REST_MS, line);
	} else {
		line.forIt = false;
		show(why);
	}
	reply(line);
}

/** Answers a sentence that seemed unfinished when nothing more comes. */
function waitForRest(line) {
	if (!conversation.includes(line) || !line.forIt) return;
	// Scribe writes a word down half a second after it was said.
	if (draft || quietFor() < 900) setTimeout(waitForRest, 300, line);
	else reply(line);
}

/** Decides whether it was for the assistant. */
async function judge(line) {
	const judging = (line.judging = {});
	line.byYou = byYou(line.said);
	const all = linesOf(line);
	const now = all.filter((l) => l.mine);
	if (!now.length) return showVerdict(line, "someone else spoke");
	try {
		// It may have been asked at the pause already. If others spoke too, it is another question.
		const answer = now.length === all.length ? line.said.answer : undefined;
		const verdict = await (answer?.catch(() => undefined) ?? undefined) ?? (await decide(now, line, all.filter((l) => !l.mine)));
		if (!line.corrected && line.judging === judging && conversation.includes(line)) showVerdict(line, verdict);
	} catch (e) {
		line.verdict.replaceChildren(el("small", { class: "failed" }, `Couldn't decide: ${e.message}`));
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
	const { called, thinking } = set;
	const { id: model } = answerer();
	const mine = (l) => l.said.parts().filter(({ who }) => maybeYou(l.said, who)).map(({ text }) => text.trim()).join(" ");
	const turns = conversation.slice(0, conversation.indexOf(line) + 1).filter((l) => l.forIt).flatMap((l) => [{ role: "user", text: mine(l) }, ...(l !== line && l.answer ? [{ role: "assistant", text: l.answer }] : [])]);
	// Whoever says more before the answer is there gets one answer to all of it.
	answering?.abort();
	const stop = (answering = line.reply = new AbortController());
	const text = el("p", { dir: "auto" }, "…");
	const chart = el("div", { class: "times", hidden: true });
	const { times } = line;
	times.asked = performance.now();
	times.first = undefined;
	atEnd(() => {
		line.shown.replaceChildren(text, chart);
		line.shown.hidden = false;
	});
	let answer = "";
	try {
		const r = await ask("/answer", { method: "POST", signal: stop.signal, headers: { "content-type": "application/json" }, body: JSON.stringify({ name: called, model, thinking, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone, turns }) });
		for await (const m of lines(r)) {
			if (m.failed) throw new Error(m.failed);
			if (!m.text) continue;
			times.first ??= performance.now();
			atEnd(() => (text.textContent = answer += m.text));
		}
		if (!answer) throw new Error("It answered nothing");
		times.done = performance.now();
		line.answer = answer;
		line.answered = Date.now();
		atEnd(() => drawTimes(chart, times, called));
	} catch (e) {
		if (stop.signal.aborted) {
			if (line.reply === stop) text.textContent = answer ? `${answer} …` : "You went on, so it answers below.";
			return;
		}
		text.className = "failed";
		text.textContent = `No answer: ${e.message}`;
	} finally {
		if (answering === stop) answering = undefined;
	}
}

/** Where the time went, one bar after the other; the one the first word waited for longest stands out. */
function drawTimes(chart, { ended, drafted, written, known, asked, first, done }, called) {
	const from = ended ?? asked;
	const steps = [
		...(ended === undefined ? [] : !written ? [["Scribe writes it", ended, drafted], ["Clef and pause", drafted, asked]] : [["Scribe writes it", ended, drafted], ["Scribe waits", drafted, written], ["Voice check", written, known], [`For ${called}?`, known, asked]]),
		["First word", asked, first],
	];
	const slowest = steps.reduce((a, b) => (b[2] - b[1] > a[2] - a[1] ? b : a));
	const whole = done - from;
	chart.replaceChildren(
		el("p", {}, el("b", {}, seconds(first - from)), ended === undefined ? " until the first word" : " from your last word to its first"),
		el("ul", {}, [...steps, ["The rest", first, done]].map((step) => {
			const [what, begins, ends] = step;
			const bar = el("i");
			bar.style.marginInlineStart = `${((begins - from) / whole) * 100}%`;
			bar.style.width = `${((ends - begins) / whole) * 100}%`;
			return el("li", { class: step === slowest ? "slowest" : null }, el("span", {}, what), el("span", { class: "track" }, bar), el("span", { class: "took" }, seconds(ends - begins)));
		})),
	);
	chart.hidden = false;
}

$("forget").addEventListener("click", () => {
	answering?.abort();
	conversation.length = 0;
	$("feed").replaceChildren();
	draft = undefined;
	drawStart();
});

// ---------- Settings ----------

$("open").addEventListener("click", () => openSettings());
$("close").addEventListener("click", () => $("sheet").close());
$("sheet").addEventListener("click", (e) => e.target === $("sheet") && $("sheet").close());
const choice = (id, options, key, then) => {
	$(id).append(...options.map(([value, name]) => el("option", { value }, name)));
	$(id).value = set[key];
	$(id).addEventListener("change", (e) => {
		change({ [key]: e.target.value });
		then?.();
	});
};
const named = (all) => all.map(({ id, name }) => [id, name]);
choice("answerer", named(lab.answerers), "answerer", drawStart);
choice("gate", named(lab.gates), "gate");
choice("language", LANGUAGES, "language");
choice("thinking", [], "thinking");
$("name").value = set.called;
$("name").addEventListener("change", (e) => {
	change({ called: e.target.value.trim() || "Jarvis" });
	e.target.value = set.called;
	drawStart();
});
for (const key of ["enough", "finished"]) {
	const show = () => ($(`${key}s`).textContent = `${Math.round(set[key] * 100)}%`);
	$(key).value = set[key];
	$(key).addEventListener("input", (e) => {
		change({ [key]: Number(e.target.value) });
		show();
	});
	show();
}
$("early").checked = set.early;
$("early").addEventListener("change", (e) => change({ early: e.target.checked }));

/** `code`: a sign-in at ChatGPT that has begun. */
function drawChatGpt(code) {
	const button = (name, onclick) => el("button", { type: "button", class: "button small", onclick: () => onclick().catch((e) => ($("chatgpt").lastChild.textContent = e.message)) }, name);
	const failed = el("p", { class: "failed", role: "alert" });
	const connect = async () => {
		const code = await (await ask("/chatgpt/connect", { method: "POST" })).json();
		drawChatGpt(code);
		try {
			while (!lab.connected) {
				await new Promise((done) => setTimeout(done, code.intervalSec * 1000));
				({ connected: lab.connected } = await (await ask("/chatgpt/poll", { method: "POST" })).json());
			}
			drawChatGpt();
		} catch (e) {
			drawChatGpt();
			throw e;
		}
	};
	const disconnect = async () => {
		await ask("/chatgpt", { method: "DELETE" });
		lab.connected = false;
		drawChatGpt();
	};
	$("chatgpt").replaceChildren(
		...(lab.connected
			? [el("div", { class: "head" }, el("p", {}, "ChatGPT: connected"), button("Disconnect", disconnect))]
			: code
				? [el("p", {}, "Open ", el("a", { href: code.url, target: "_blank", rel: "noreferrer" }, "ChatGPT's sign-in page"), " and enter this code:"), el("p", { class: "code" }, code.userCode)]
				: [el("div", { class: "head" }, el("p", {}, "ChatGPT: for GPT-6 Luna"), button("Connect", connect))]),
		failed,
	);
	drawStart();
}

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
	$("knowing").replaceChildren(range("alike", 0.2, 0.7, 0.01, percent, "Counts as you from", "Lower if it doesn't know you, higher if it takes others for you."));
	$("settings").replaceChildren(
		el("small", {}, "These count from the next time you turn the microphone on."),
		check("guess", "Guess when you have finished", "From what you say, not only from the pause."),
		...(now.guess
			? [
					range("finished", 0.7, 0.95, 0.01, percent, "Ends the sentence when this sure", "Lower is faster, and cuts you off more."),
					range("shortPause", 100, 2500, 50, ms, "Pause that is enough if you seem finished", "For short answers like “yes”."),
				]
			: []),
		check("boost", "Boost quiet sound", "Hears you from further away, and everyone else too."),
		range("longest", 500, 3000, 50, ms, "Longest pause in a sentence", "After this it always counts as finished."),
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
			drawStart();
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
				drawStart();
			} }, "Remove")),
	);
}

function drawKeys() {
	$("keys").replaceChildren(...Object.entries(SERVICES).map(([id, { name, page, about }]) => {
		const has = lab.keys.includes(id);
		const now = (keys) => {
			lab.keys = keys;
			drawKeys();
			drawStart();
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
				now([...lab.keys, id]);
			} catch (problem) {
				failed.textContent = problem.message;
				button.disabled = false;
			}
		} }, el("p", {}, `${name}: ${about}, `, el("a", { href: page, target: "_blank", rel: "noreferrer" }, "get a key")), el("span", {}, el("input", { name: "key", class: "input", type: "password", required: true, autocomplete: "off", "aria-label": `${name} key` }), el("button", { class: "button small" }, "Save")), failed);
	}), el("small", {}, "Keys are kept on the server and never shown again."));
}
drawScribe();
myVoice();
drawVoice();
drawKeys();
drawChatGpt();
