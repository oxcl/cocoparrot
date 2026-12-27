import { MOST } from "./embed.js";
import { callGpt } from "./call.js";
import { Guard } from "./guard.js";
import { Live } from "./live.js";
import { note, recordHeard, startRecording, stopRecording } from "./record.js";
import { Mouth } from "./speak.js";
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
const stored = JSON.parse(localStorage.getItem("ears") ?? "{}");
const set = {
	language: "",
	called: "Jarvis",
	words: [],
	gate: "@cf/cloudflare/clef-2",
	answerer: "@cf/deepseek-ai/deepseek-v4.1-flash-1214",
	thinking: "none",
	recorded: true,
	speaker: "JBFqnCBsd6RMkjVDRZzb",
};
for (const key in set) set[key] = stored[key] ?? set[key];
function change(changes) {
	Object.assign(set, changes);
	localStorage.setItem("ears", JSON.stringify(set));
}
// The words were among Scribe's settings, which are fixed now (live.js).
if (stored.listening) change({ words: stored.listening.words ?? [] });

/** It is for the assistant, and the user has finished, from this sure on. Tuned here from what happens in use, not by the user. */
const FOR_IT = 0.7;
/** Enough when it is surely the user's voice and the assistant answered so recently. In the first recordings the gate had 49% and 67% for what was
 *  meant for it. */
const FOR_IT_TALKING = 0.4;
const TALKING_MS = 30_000;
/** As sure the gate has to be that the user said all of it. Whoever hums or looks for words is left alone, but not longer than this. */
const FINISHED = 0.7;
const PATIENCE_MS = 10_000;

const lab = await (await ask("/lab")).json();
const SERVICES = {
	elevenlabs: { name: "ElevenLabs", about: "hears you and speaks", page: "https://elevenlabs.io/app/settings/api-keys" },
	deepseek: { name: "DeepSeek", about: "for DeepSeek Flash with your own key", page: "https://platform.deepseek.com/api_keys" },
};
const answerer = () => lab.answerers.find((a) => a.id === set.answerer);
/** Whether GPT Live does everything, instead of the parts below. */
const byGpt = () => set.answerer === lab.gptLive.id;

/** ElevenLabs' own voices: the old ones, free but only until 31 December 2026, and the ones it names in their place. */
const SPEAKERS = [
	["", "None, it only writes"],
	["JBFqnCBsd6RMkjVDRZzb", "George, British, free"],
	["Xb7hH8MSUJpSbSDYk0k2", "Alice, British, free"],
	["cjVigY5qzO86Huf0OWal", "Eric, American, free"],
	["EXAVITQu4vr4xnSDxMaL", "Sarah, American, free"],
	["6WwXjDDEMyNmFG95zycZ", "Eldrin, crisp British, paid"],
	["BFd5oBc2DDna33pSi4Gf", "Alicia, polished, paid"],
	["l7kNoIfnJKPg7779LI2t", "Eddie, natural, paid"],
	["OZ0L6eISlOejga3XjDFt", "Talia, warm and soft, paid"],
];
const mouth = new Mouth({
	pass: async () => (await (await ask("/pass/speak", { method: "POST" })).json()).token,
	voice: () => lab.keys.includes("elevenlabs") && set.speaker,
	onFailed: (why) => problem(`It can't speak: ${why}`),
});

// ---------- What is still missing ----------

function openSettings(part) {
	if (part) $(part).open = true;
	if (!$("sheet").open) $("sheet").showModal();
}
/** What to do before the first word, or what to say. */
function drawStart() {
	const { from, name } = byGpt() ? { from: "chatgpt", name: "GPT Live" } : answerer();
	const steps = [
		[lab.keys.includes("elevenlabs"), "Give your ElevenLabs key", "It writes down what you say.", "accounts"],
		[from === "cloudflare" || (from === "chatgpt" ? lab.connected : lab.keys.includes(from)), from === "chatgpt" ? "Connect ChatGPT" : "Give your DeepSeek key", `${name} answers with it. You can pick another one at the top.`, "accounts"],
		[!!localStorage.getItem("voice"), "Record your voice", "So that it listens only to you.", "voice"],
	].filter(([done, , , part], i) => !done && (!byGpt() || i > 0));
	$("start").hidden = !steps.length && $("feed").childElementCount > 0;
	$("start").replaceChildren(
		...(steps.length
			? [el("h1", {}, "Before you start"), ...steps.map(([, what, why, part]) => el("button", { type: "button", class: "step", onclick: () => openSettings(part) }, el("b", {}, what), el("small", {}, why)))]
			: [el("h1", {}, `Talk to ${set.called}`), el("p", {}, `Tap the microphone and say “${set.called}, …”. ${byGpt() ? "Under each answer you see how long it took." : "Under each answer you see where the time went."}`)]),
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
const listening = () => (set.recorded ? "Listening and recording, tap to stop" : "Listening, tap to stop");
function drawMic() {
	$("mic").setAttribute("aria-pressed", String(!!stopListening));
	$("mic").setAttribute("aria-label", stopListening ? "Stop listening" : "Start listening");
	$("mic").style.boxShadow = "";
	$("state").textContent = stopListening ? listening() : "Tap to talk";
}

/** Follows the microphone, whoever listens. `state()`: what is written over it while nobody speaks. */
function following(speech, state) {
	const opened = performance.now();
	return (piece) => {
		speech.hear(piece);
		recordHeard(piece);
		showSound(piece, speech.going ? "Hearing you" : state());
		if (performance.now() - Math.max(opened, speech.spoke) > FORGOTTEN_MS) {
			stopListening?.();
			problem("Nobody spoke for three minutes, so the microphone was turned off.");
		}
	};
}
const noteMicrophone = (stream) => note("microphone", { settings: stream.getAudioTracks()[0].getSettings(), browser: navigator.userAgent, answerer: set.answerer });

/** It writes what it says so much earlier than that is heard. */
const WRITTEN_AHEAD_MS = 600;
/** Everything to GPT Live, which does the rest, except knowing the user's voice and stopping for it (guard.js). */
async function gpt() {
	const speech = new Speech();
	let connected = false;
	const now = {}; // what is being said, by whom: { text, card, said, cut }
	let guard;
	let voice;
	let pausedAt = 0;
	let stranger = false; // whether somebody else speaks
	const tellGpt = (what) => void ask("/gpt-live/heard", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(what) }).catch((e) => console.error(e));
	/** What of its answer wasn't heard is struck through, and it doesn't think it was. */
	const draw = (line) => atEnd(() => (line.cut === undefined ? (line.text.textContent = line.said) : line.text.replaceChildren(line.cut, el("span", { class: "unsaid" }, line.said.slice(line.cut.length)))));
	const cutOff = (heard) => {
		voice.drop();
		const line = now.assistant;
		// All of it was written, and there was only a bit left to hear.
		if (!line) return;
		if (line.cut !== undefined) return;
		line.cut = heard ?? line.pieces.filter(({ at }) => at + WRITTEN_AHEAD_MS <= pausedAt).map(({ text }) => text).join("");
		note("cut", { heard: line.cut });
		tellGpt({ heard: line.cut });
		draw(line);
	};
	let sound; // when it last began to be heard, and how long after the user's last word
	const showWait = () => {
		const line = now.assistant;
		if (!sound || !line || line.waited) return;
		line.waited = true;
		const { waited } = sound;
		sound = undefined;
		note("answered after", { waited });
		atEnd(() => line.card.append(el("div", { class: "times" }, el("p", {}, el("b", {}, seconds(waited)), " from your last word to its first sound"))));
	};
	const lineOf = (role) => {
		if (now[role]) return now[role];
		const text = el("p", { dir: "auto" });
		const card = role === "user" ? el("article", { class: "for" }, el("div", { class: "said mine" }, text)) : el("article", {}, el("div", { class: "answer" }, text));
		if (role === "user") text.className = "bubble";
		atEnd(() => {
			$("feed").append(card);
			drawStart();
		});
		// A sound long before belongs to another answer.
		if (role === "assistant" && sound && performance.now() - sound.at > 3000) sound = undefined;
		// It can go on with what was interrupted as if it were another answer.
		return (now[role] = { text, card, said: "", pieces: [], cut: role === "assistant" && voice?.dropped ? "" : undefined });
	};
	const close = await callGpt({
		begin: async (sdp, signal) => lines(await ask("/gpt-live", { method: "POST", signal, headers: { "content-type": "application/json" }, body: JSON.stringify({ name: set.called, sdp, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone }) })),
		guard: (its, send) => {
			voice = its;
			guard = new Guard({
				me: myVoice(),
				embed: voiceOf,
				quiet: () => performance.now() - speech.spoke,
				voice: { get saying() { return its.saying; }, get paused() { return its.paused; }, goOn: () => its.goOn(), pause: () => {
					pausedAt = performance.now();
					its.pause();
				} },
				send,
				onInterrupted: () => cutOff(),
				onStranger: () => (stranger = true),
				onUnknown: (why) => problem(`Your voice can't be recognised: ${why}`),
			});
			const follow = following(speech, () => (connected ? listening() : "Connecting…"));
			return (piece) => {
				follow(piece);
				guard.hear(piece);
			};
		},
		onOpen: noteMicrophone,
		onConnected: () => {
			connected = true;
			note("connected");
		},
		onText: (role, text) => {
			note("gpt", { role, text });
			const line = lineOf(role);
			line.said += text;
			line.pieces.push({ text, at: performance.now() });
			draw(line);
			if (role === "assistant") showWait();
			else if (text.trim()) guard.wrote();
		},
		onWhole: (role, text) => {
			note("gpt turn", { role, text });
			if (!text && !now[role]) return;
			const line = lineOf(role);
			if (text) line.said = text;
			if (role === "user") {
				if (stranger) atEnd(() => {
					line.card.classList.remove("for");
					line.text.before(el("small", {}, "Someone else"));
				});
				stranger = false;
			}
			draw(line);
			if (role === "assistant") showWait();
			now[role] = undefined;
		},
		onSound: () => {
			// Only an answer that begins now can be meant for somebody else.
			const line = now.assistant;
			if (!line?.sounded && !guard.mayAnswer()) return cutOff("");
			if (line) line.sounded = true;
			if (!speech.spoke) return;
			sound = { at: performance.now(), waited: performance.now() - speech.spoke };
			showWait();
		},
		onLost: (why) => {
			stopListening?.();
			problem(why);
		},
	});
	return close;
}

/** Everything to Scribe v3 Live, while it is said. */
async function live() {
	const speech = new Speech();
	const follow = following(speech, listening);
	quietFor = () => performance.now() - speech.spoke;
	const early = []; // said before there is a connection
	let session;
	const pass = ask("/pass/live", { method: "POST" }).then((r) => r.json());
	pass.catch(() => {});
	const close = await openMicrophone((piece) => {
		follow(piece);
		if (session) session.hear(piece);
		else early.push(piece);
	}, noteMicrophone);
	const { token } = await pass.catch((e) => {
		close();
		throw e;
	});
	session = new Live({
		token,
		language: set.language,
		words: set.words,
		me: myVoice(),
		embed: (sound) => voiceOf(sound),
		onUnknown: (why) => problem(`Your voice can't be recognised: ${why}`),
		quiet: () => performance.now() - speech.spoke,
		ask: (text) => {
			const first = unanswered();
			return decide([{ who: "Your owner", text: [first && textOf(first), text].filter(Boolean).join(" ") }], first);
		},
		forIt: ({ sure }, surely) => sure >= needed(surely),
		finished: ({ finished }) => finished >= FINISHED,
		patience: PATIENCE_MS,
		onSaid: (said, verdict) => showSaid(said, speech.spoke, verdict),
		onTakenBack: takeBack,
		onDraft: showDraft,
		saying: () => mouth.echo,
		paused: () => mouth.paused,
		onSpokenInto: () => {
			spokenInto = true;
			mouth.pause();
		},
		onInterrupted: () => mouth.stop(),
		onNobody: goOn,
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

const listen = tried(async () => {
	const alone = byGpt();
	if (alone ? !lab.connected : !lab.keys.includes("elevenlabs")) return openSettings("accounts");
	$("mic").disabled = $("answerer").disabled = true;
	$("state").textContent = "Starting…";
	try {
		if (set.recorded) startRecording((path, body) => ask(path, { method: "PUT", body }));
		mouth.ready(!alone);
		const stop = await (alone ? gpt : live)().catch(async (e) => {
			stopRecording();
			mouth.ready(false);
			if (alone) await checkChatGpt();
			throw e;
		});
		stopListening = () => {
			stopListening = undefined;
			stop();
			mouth.ready(false);
			stopRecording();
			drawMic();
		};
	} finally {
		$("mic").disabled = $("answerer").disabled = false;
		drawMic();
	}
});
$("mic").addEventListener("click", () => {
	mouth.wake();
	if (!stopListening) return listen();
	mouth.stop();
	stopListening();
});
/** The other one listens from now on, or GPT Live from the beginning. */
function listenAnew() {
	if (!stopListening) return;
	mouth.stop();
	stopListening();
	void listen();
}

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
let draftedAt = 0;
function showDraft(text) {
	if (text && text !== draft?.textContent) draftedAt = Date.now();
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
const textOf = (line) => line.said.parts().map(({ text }) => text.trim()).join(" ");
/** Whether somebody spoke into its last answer. */
let spokenInto = false;
function goOn() {
	spokenInto = false;
	mouth.goOn();
}
/** How sure the gate has to be. `surely`: it is the user's voice. Who talks over the assistant means it, whatever the gate thinks. */
function needed(surely) {
	if (!surely) return FOR_IT;
	if (spokenInto) return 0;
	return conversation.some((l) => l.answer && Date.now() - l.answered < TALKING_MS) ? FOR_IT_TALKING : FOR_IT;
}
const surelyYou = (said) => said.parts().some(({ who }) => who === "You");
/** What the user said before `line`, or before now, that isn't being answered yet: until it is, all they say is one message. What others say in
 *  between doesn't matter. */
function unanswered(line) {
	const before = line ? conversation.slice(0, conversation.indexOf(line)) : conversation;
	const last = before.findLast((l) => l.byYou);
	return last && (last.forIt || last.gate?.finished < FINISHED) && !last.reply && !last.answer && !last.corrected && Date.now() - last.at < 4 * PATIENCE_MS ? last : undefined;
}
/** Makes one message of it and the one before, if that has no answer. */
function joinUp(line) {
	const first = !line.first && unanswered(line);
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
	note("verdict", { why, parts: line.said.parts() });
	const { called: name } = set;
	const show = (why) => {
		line.card.classList.toggle("for", line.forIt);
		line.verdict.replaceChildren(el("small", {}, `${line.forIt ? `For ${name}` : `Not for ${name}`} · ${why}`), el("button", { type: "button", onclick: () => {
			// The next sentences are judged by what it really was.
			line.forIt = !line.forIt;
			line.corrected = true;
			note("corrected", { forIt: line.forIt, text: textOf(line) });
			line.times = {}; // how long it took says nothing now
			show("you said so");
			reply(line);
		} }, line.forIt ? "It wasn't" : "It was"));
		line.verdict.classList.toggle("mine", line.byYou);
	};
	if (typeof why === "object") {
		const { sure, finished } = why;
		const least = needed(surelyYou(line.said));
		line.forIt = sure >= least;
		line.gate = why;
		const percent = (n) => `${Math.round(n * 100)}%`;
		show(`${percent(sure)} sure${line.forIt ? "" : `, needs ${percent(least)}`} · ${percent(finished)} finished${line.forIt && finished < FINISHED ? ", waiting for the rest" : ""}`);
		if (line.forIt && !line.reply && finished < FINISHED) {
			// Given out only now, it has waited already.
			line.silent = !!why.drafted;
			if (!line.silent) return waitForRest(line);
		}
	} else {
		line.forIt = false;
		show(why);
	}
	// Somebody spoke into its answer. The user is meant to be listened to; for others it goes on.
	if (!line.forIt && mouth.paused) surelyYou(line.said) ? mouth.stop() : goOn();
	reply(line);
}

/** Answers a sentence that seemed unfinished when nothing more comes. */
function waitForRest(line) {
	if (!conversation.includes(line) || !line.forIt) return;
	// Only a hum, while the answer to what they had said before was coming.
	if (conversation.some((l) => l !== line && l.answered > line.at)) return;
	// It counts from the last word or hum, whichever message that is in. A noise that never ends doesn't keep it for good.
	const waited = Date.now() - Math.max(line.at, draftedAt);
	if (waited < PATIENCE_MS || (quietFor() < PATIENCE_MS && waited < 3 * PATIENCE_MS) || conversation.slice(conversation.indexOf(line) + 1).some((l) => l.byYou === undefined)) return void setTimeout(waitForRest, 300, line);
	line.silent = true;
	reply(line);
}

/** Decides whether it was for the assistant. */
async function judge(line) {
	const judging = (line.judging = {});
	line.byYou = byYou(line.said);
	if (line.byYou) joinUp(line);
	const all = linesOf(line);
	const now = all.filter((l) => l.mine);
	if (!now.length) return showVerdict(line, "someone else spoke");
	try {
		// It may have been asked at the pause already. If others spoke too, it is another question.
		const answer = now.length === all.length ? line.said.answer : undefined;
		const verdict = await (answer?.catch(() => undefined) ?? undefined) ?? (await decide(now, line, all.filter((l) => !l.mine)));
		if (!line.corrected && line.judging === judging && conversation.includes(line)) showVerdict(line, verdict);
	} catch (e) {
		goOn();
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
	// What it says now ends here, and it remembers only that much of it.
	mouth.stop();
	spokenInto = false;
	const { called, thinking } = set;
	const { id: model } = answerer();
	const mine = (l) => l.said.parts().filter(({ who }) => maybeYou(l.said, who)).map(({ text }) => text.trim()).join(" ");
	const turns = conversation.slice(0, conversation.indexOf(line) + 1).filter((l) => l.forIt).flatMap((l) => [{ role: "user", text: mine(l) }, ...(l !== line && l.answer ? [{ role: "assistant", text: l.cut ? `${l.answer}—` : l.answer }] : [])]).reduce((all, turn) => {
		// They said it before the answer to the last one was there.
		if (turn.role === "user" && all.at(-1)?.role === "user") all.at(-1).text += ` ${turn.text}`;
		else all.push(turn);
		return all;
	}, []);
	// Whoever says more before the answer is there gets one answer to all of it.
	answering?.abort();
	const stop = (answering = line.reply = new AbortController());
	const spoken = mouth.begin((when) => {
		times.heard = when;
		draw();
	});
	stop.signal.addEventListener("abort", () => spoken?.stop());
	line.cut = false;
	const show = () => atEnd(() => (line.cut ? text.replaceChildren(line.answer, el("span", { class: "unsaid" }, answer.slice(line.answer.length))) : (text.textContent = answer)));
	if (spoken) spoken.onCut = (heard) => {
		line.cut = true;
		line.answer = heard;
		line.answered = Date.now();
		show();
	};
	const text = el("p", { dir: "auto" }, "…");
	let answer = "";
	const chart = el("div", { class: "times", hidden: true });
	const { times } = line;
	times.asked = performance.now();
	note("answer", { model, turns });
	times.first = times.heard = times.done = undefined;
	// If it is said aloud, the first sound is what one waits for.
	const draw = () => times.done && (!spoken || times.heard || spoken.over) && atEnd(() => drawTimes(chart, times, called));
	if (spoken) spoken.onEnd = draw;
	atEnd(() => {
		line.shown.replaceChildren(text, chart);
		line.shown.hidden = false;
	});
	try {
		const r = await ask("/answer", { method: "POST", signal: stop.signal, headers: { "content-type": "application/json" }, body: JSON.stringify({ name: called, model, thinking, timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone, turns, silent: line.silent }) });
		for await (const m of lines(r)) {
			if (m.failed) throw new Error(m.failed);
			if (!m.text) continue;
			times.first ??= performance.now();
			spoken?.add(m.text);
			answer += m.text;
			show();
		}
		if (!answer) throw new Error("It answered nothing");
		spoken?.finish();
		times.done = performance.now();
		note("answered", { answer });
		if (!line.cut) {
			line.answer = answer;
			line.answered = Date.now();
		}
		draw();
	} catch (e) {
		if (stop.signal.aborted) {
			if (line.reply === stop) answer ? show() : (text.textContent = "You went on, so it answers below.");
			return;
		}
		spoken?.stop();
		text.className = "failed";
		text.textContent = `No answer: ${e.message}`;
	} finally {
		if (answering === stop) answering = undefined;
	}
}

/** Where the time went, one bar after the other; the one the first word waited for longest stands out. */
function drawTimes(chart, { ended, drafted, written, known, asked, first, done, heard }, called) {
	const from = ended ?? asked;
	const steps = [
		...(ended === undefined ? [] : !written ? [["Scribe writes it", ended, drafted], ["Clef and pause", drafted, asked]] : [["Scribe writes it", ended, drafted], ["Scribe waits", drafted, written], ["Voice check", written, known], [`For ${called}?`, known, asked]]),
		["First word", asked, first],
		...(heard ? [["Voice", first, heard]] : []),
	];
	const slowest = steps.reduce((a, b) => (b[2] - b[1] > a[2] - a[1] ? b : a));
	const answered = heard ?? first;
	const all = heard ? steps : [...steps, ["The rest", first, done]];
	const whole = all.at(-1)[2] - from;
	chart.replaceChildren(
		el("p", {}, el("b", {}, seconds(answered - from)), ended === undefined ? " until the first word" : ` from your last word to its first${heard ? " sound" : ""}`),
		el("ul", {}, all.map((step) => {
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
	mouth.stop();
	conversation.length = 0;
	$("feed").replaceChildren();
	draft = undefined;
	drawStart();
	if (byGpt()) listenAnew();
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
let wasGpt = byGpt();
choice("answerer", named([...lab.answerers, lab.gptLive]), "answerer", () => {
	drawStart();
	if (wasGpt || byGpt()) listenAnew();
	wasGpt = byGpt();
});
choice("gate", named(lab.gates), "gate");
choice("language", LANGUAGES, "language");
choice("thinking", [], "thinking");
choice("speaker", SPEAKERS, "speaker", () => stopListening && mouth.ready(true));
$("try").addEventListener("click", tried(() => {
	mouth.wake();
	const said = mouth.begin();
	said?.add(`Hi, I'm ${set.called}. This is how I sound.`);
	said?.finish();
}));
$("recorded").checked = set.recorded;
$("recorded").addEventListener("change", (e) => {
	change({ recorded: e.target.checked });
	if (!set.recorded) stopRecording();
	drawMic();
});
$("erase").addEventListener("click", tried(async () => {
	await ask("/recordings", { method: "DELETE" });
	$("erased").textContent = "All deleted.";
}));
$("name").value = set.called;
$("name").addEventListener("change", (e) => {
	change({ called: e.target.value.trim() || "Jarvis" });
	e.target.value = set.called;
	drawStart();
});

/** The login may have ended: then the page asks for it again. */
async function checkChatGpt() {
	const now = await ask("/lab").then((r) => r.json(), () => lab);
	lab.connected = now.connected;
	drawChatGpt();
}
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
				: [el("div", { class: "head" }, el("p", {}, "ChatGPT: for GPT Live and GPT-6 Luna"), button("Connect", connect))]),
		failed,
	);
	drawStart();
}

// ---------- Words to listen for ----------

function drawWords() {
	$("words").replaceChildren(...set.words.map((word) => el("button", { type: "button", class: "button small", "aria-label": `Remove ${word}`, onclick: () => {
		change({ words: set.words.filter((w) => w !== word) });
		drawWords();
	} }, `${word} ×`)));
}
$("add").addEventListener("submit", (e) => {
	e.preventDefault();
	const typed = e.target.word.value.split(/[,،]/).map((w) => w.trim()).filter(Boolean);
	change({ words: [...new Set([...set.words, ...typed])].slice(0, 100) });
	e.target.reset();
	drawWords();
});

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
				}).then((c) => (close = c), failed);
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
drawWords();
myVoice();
drawVoice();
drawKeys();
drawChatGpt();
