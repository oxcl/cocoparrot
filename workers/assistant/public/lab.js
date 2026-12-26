import { join, loud, RATE, Sentences, wav } from "./sound.js";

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
const json = (body) => ({ method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body) });
function form(asked, recording) {
	const body = new FormData();
	body.append("asked", JSON.stringify(asked));
	if (recording) body.append("file", recording, "audio.wav");
	return body;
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

// ---------- Settings, kept in this browser ----------

const USUAL = {
	setups: ["whisper-clef2", "nova-clef2", "nova-first", "omni-first"],
	follow: "nova-first",
	pause: 600,
	forCoco: 0.3,
	sure: 0.7,
	effort: "low",
	voice: "luna",
	away: false,
	character: "",
	languages: "en, fa",
	apps: "Telegram, WhatsApp, X (Twitter), Instagram, YouTube, Gmail, Maps, Chrome, Settings, Camera, Photos, Spotify, Clock, Files",
	screen: "",
};
const set = { ...USUAL, ...JSON.parse(localStorage.getItem("lab") ?? "{}") };
function change(changes) {
	Object.assign(set, changes);
	localStorage.setItem("lab", JSON.stringify(set));
}
const parts = (text, by = ",") => text.split(by).map((t) => t.trim()).filter(Boolean);
const moment = () => ({
	setups: set.setups,
	follow: set.follow,
	forCoco: set.forCoco,
	sure: set.sure,
	effort: set.effort,
	away: set.away,
	character: set.character,
	languages: parts(set.languages),
	apps: parts(set.apps),
	screen: parts(set.screen, "\n"),
	timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
});

const lab = await (await ask("/lab")).json();
set.setups = set.setups.filter((id) => lab.setups.some((s) => s.id === id));
if (!set.setups.length) set.setups = USUAL.setups;
if (!set.setups.includes(set.follow)) set.follow = set.setups[0];
const nameOf = (id) => lab.setups.find((s) => s.id === id)?.name ?? id;

// ---------- What Coco does, in words ----------

const WORDS = {
	ignore: "Not for Coco",
	unfinished: "Waits for the rest",
	think: "Asks ChatGPT",
	flashlight_on: "Flashlight on",
	flashlight_off: "Flashlight off",
	camera: "Camera",
	selfie: "Selfie",
	video: "Records a video",
	home: "Home screen",
	back: "Goes back",
	scroll_down: "Scrolls down",
	scroll_up: "Scrolls up",
	goodbye: "Goodbye",
	stop: "Stops talking",
};
function words(does) {
	const [what, which] = does.split(/:(.*)/s);
	if (what === "open_app") return which ? `Opens ${which}` : "Opens an app";
	if (what === "tap") return which ? `Presses “${parts(set.screen, "\n")[which - 1] ?? which}”` : "Presses something";
	return WORDS[what] ?? what;
}
const choices = () => [...Object.keys(WORDS), ...parts(set.apps).map((a) => `open_app:${a}`), ...parts(set.screen, "\n").map((_, i) => `tap:${i + 1}`)];
const percent = (n) => `${Math.round(n * 100)}%`;
const seconds = (ms) => `${(ms / 1000).toFixed(2)} s`;
const details = (d) => `for Coco ${percent(d.forCoco)} · ${d.want[0].replaceAll("_", " ")} ${percent(d.want[1])}${d.app[0] === "none" ? "" : ` · ${d.app[0]} ${percent(d.app[1])}`}${d.tap && d.tap[0] !== "none" ? ` · element ${d.tap[0]} ${percent(d.tap[1])}` : ""} · breaks off ${percent(d.cutOff)}`;

function picker(chosen, onchange) {
	const all = choices();
	if (chosen && !all.includes(chosen)) all.push(chosen);
	return el("select", { class: "input", "aria-label": "What Coco should do", onchange: (e) => onchange(e.target.value) }, all.map((c) => el("option", { value: c, selected: c === chosen }, words(c))));
}

// ---------- The voice ----------

let sound; // made at the first tap, as browsers want it
const context = () => (sound ??= new AudioContext());
let voiceJob = 0;
let playing;
let queue = Promise.resolve();
let spoken = "";
let speakingUntil = 0;
const speaking = () => playing != null || speechSynthesis.speaking || performance.now() < speakingUntil;

function hush() {
	voiceJob++;
	playing?.stop();
	playing = undefined;
	speechSynthesis.cancel();
	queue = Promise.resolve();
}
function say(text) {
	if (set.voice === "none") return;
	const job = voiceJob;
	// Fetched at once, played in turn.
	const latin = !/[^\u0000-\u024f\u2000-\u206f]/.test(text);
	const fetched = set.voice !== "browser" && latin ? ask("/say", json({ text, voice: set.voice })).then((r) => r.arrayBuffer()).then((b) => context().decodeAudioData(b)) : undefined;
	fetched?.catch(() => {});
	queue = queue.then(async () => {
		if (job !== voiceJob) return;
		spoken = `${spoken} ${text}`.slice(-600);
		if (fetched) {
			const buffer = await fetched;
			if (job !== voiceJob) return;
			await new Promise((over) => {
				const source = (playing = new AudioBufferSourceNode(context(), { buffer }));
				source.connect(context().destination);
				source.onended = over;
				source.start();
			});
			if (job === voiceJob) playing = undefined;
		} else
			await new Promise((over) => {
				const speech = new SpeechSynthesisUtterance(text);
				if (!latin) speech.lang = /[\u0600-\u06ff]/.test(text) ? "fa-IR" : "";
				speech.onend = speech.onerror = over;
				speechSynthesis.speak(speech);
			});
		speakingUntil = performance.now() + 400;
	}).catch((e) => problem(`The voice failed: ${e.message}`));
}
const plain = (text) => text.toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim().split(" ").filter(Boolean);
/** The loudspeaker was heard, not the user. */
function isEcho(text) {
	const said = new Set(plain(spoken));
	const heard = plain(text);
	return heard.length > 1 && heard.filter((w) => said.has(w)).length / heard.length >= 0.7;
}

// ---------- One sentence ----------

const turns = [];
let answering; // what is being answered now
let begun; // a sentence that waits for its rest

/** Sends a sentence to every setup, and shows what each makes of it. `heard`: samples or a text; `ended`: when the user stopped speaking. */
const hear = tried(async (heard, ended = performance.now(), whileSpeaking = false) => {
	if (begun && typeof heard !== "string" && ended - begun.at < 8000) heard = join([begun.samples, heard]);
	begun = undefined;
	const recording = typeof heard === "string" ? undefined : wav(heard);
	const rows = new Map(set.setups.map((id) => [id, el("tr", { class: id === set.follow ? "followed" : null }, el("th", { scope: "row" }, nameOf(id)), el("td", { class: "wait" }, "…"), el("td"))]));
	const title = el("p", { class: "said" }, typeof heard === "string" ? heard : "…");
	const answer = el("div", { class: "answer" });
	const keep = el("div", { class: "keep" });
	const card = el("article", { class: "card" }, el("div", { class: "top" }, title, recording && player(() => recording)), el("table", {}, el("tbody", {}, [...rows.values()])), answer, keep);
	$("feed").querySelector(".nothing")?.remove();
	$("feed").prepend(card);

	const mine = { stop: new AbortController(), text: typeof heard === "string" ? heard : "", said: "" };
	const best = typeof heard === "string" ? {} : { whisper: "", nova: "" };
	const id = crypto.randomUUID();
	const offer = (does) => {
		const save = (should) => tried(async () => {
			const text = title.textContent.slice(0, 300);
			await ask(`/samples/${id}`, { method: "PUT", body: form({ should, text }, recording) });
			lab.samples = [{ id, should, text, at: Date.now() }, ...lab.samples.filter((s) => s.id !== id)];
			keep.querySelector("button").textContent = "Kept";
			drawSamples();
		})();
		const select = picker(does, save);
		keep.replaceChildren(el("span", {}, "It should have been"), select, el("button", { type: "button", class: "button small", onclick: () => save(select.value) }, "Right, keep it"));
	};

	const body = form({ ...moment(), ...(typeof heard === "string" && { text: heard }), before: turns.slice(-10) }, recording);
	const r = await ask("/hear", { method: "POST", body, signal: mine.stop.signal });
	/** From the end of the sentence to now, as the user feels it. */
	const felt = () => performance.now() - ended;
	try {
		for await (const m of lines(r)) {
			if (m.type === "written") {
				best[m.ear] = m.text;
				mine.text = best.whisper || best.nova;
				title.textContent = mine.text || "(nothing was said)";
				title.title = Object.entries(best).filter(([, t]) => t).map(([ear, t]) => `${ear}: ${t}`).join("\n");
			} else if (m.type === "decided" || m.type === "failed") {
				const row = rows.get(m.setup);
				const failed = m.type === "failed";
				row.children[1].className = failed ? "failed" : "";
				row.children[1].replaceChildren(el("b", {}, failed ? "Failed" : words(m.does)), el("small", {}, failed ? m.reason : [m.text && m.text !== title.textContent ? `“${m.text}” · ` : "", m.by ? `by ${m.by} · ` : "", details(m)].join("")));
				row.children[2].textContent = seconds(m.ms);
				if (!keep.children.length) offer(m.does ?? "ignore");
				if (m.setup !== set.follow || failed) continue;
				offer(m.does);
				if (whileSpeaking && isEcho(m.text ?? mine.text)) {
					answer.append(el("p", { class: "note" }, "Coco heard itself. This is not acted on."));
					mine.stop.abort();
				} else if (m.does === "unfinished" && typeof heard !== "string") begun = { samples: heard, at: performance.now() };
				else if (m.does !== "ignore") {
					// The user has cut in, or asks for something new.
					answering?.stop.abort();
					hush();
					answering = mine;
					turns.push({ role: "user", text: m.text || mine.text || words(m.does) });
					if (m.does !== "think") {
						turns.push({ role: "assistant", text: `(${words(m.does)})` });
						answer.append(el("p", { class: "does" }, `${words(m.does)}, ${seconds(felt())} after you stopped`));
					} else answer.append(el("p", { class: "note thinking" }, "Thinking…"));
				}
			} else if (m.type === "uses") {
				answer.append(el("p", { class: "does" }, `Would use ${m.tool.replaceAll("_", " ")}: ${Object.values(m.args).join(", ")} (${seconds(felt())} after you stopped)`));
				mine.did = true;
			} else if (m.type === "says") {
				answer.querySelector(".thinking")?.remove();
				if (!mine.said) answer.append(el("p", { class: "note" }, `Began to answer ${seconds(felt())} after you stopped`), (mine.line = el("p", { class: "says", dir: "auto" })));
				mine.said = `${mine.said} ${m.text}`.trim();
				mine.line.textContent = mine.said;
				say(m.text);
			} else if (m.type === "answered") {
				answer.querySelector(".thinking")?.remove();
				if (!mine.said && !mine.did) answer.append(el("p", { class: "note" }, "It had nothing to say."));
			} else if (m.type === "unanswered") {
				answer.querySelector(".thinking")?.remove();
				answer.append(el("p", { class: "failed" }, m.reason));
			}
		}
	} catch (e) {
		if (e.name !== "AbortError") throw e;
		answer.querySelector(".thinking")?.replaceWith(el("p", { class: "note" }, "Stopped"));
	} finally {
		if (mine.said) turns.push({ role: "assistant", text: mine.said });
		if (answering === mine) answering = undefined;
		for (const row of rows.values()) if (row.children[1].className === "wait") row.children[1].textContent = "Stopped";
	}
});

async function* lines(r) {
	let buffer = "";
	for await (const text of streamed(r.body.pipeThrough(new TextDecoderStream()))) {
		buffer += text;
		const all = buffer.split("\n");
		buffer = all.pop();
		for (const line of all) if (line) yield JSON.parse(line);
	}
}
/** Not every browser can loop over a stream. */
async function* streamed(stream) {
	const reader = stream.getReader();
	for (let next; !(next = await reader.read()).done; ) yield next.value;
}

function player(get) {
	return el("button", { type: "button", class: "button small", "aria-label": "Play the recording", onclick: tried(async () => {
		const buffer = await context().decodeAudioData(await (await get()).arrayBuffer());
		const source = new AudioBufferSourceNode(context(), { buffer });
		source.connect(context().destination);
		source.start();
	}) }, "Play");
}

// ---------- The microphone ----------

let mic;
const listen = tried(async () => {
	if (mic) {
		mic.getTracks().forEach((t) => t.stop());
		void mic.context.close();
		mic = undefined;
		$("mic").textContent = "Start listening";
		$("state").textContent = "The microphone is off";
		$("level").style.width = "0";
		return;
	}
	context();
	const stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 } }).catch(() => {
		throw new Error("The browser doesn't give the microphone. Allow it for this page and try again.");
	});
	const own = (stream.context = new AudioContext({ sampleRate: RATE }));
	mic = stream;
	await own.audioWorklet.addModule("/mic.js");
	const pieces = new AudioWorkletNode(own, "pieces");
	const sentences = new Sentences(set.pause);
	let overVoice = false;
	let shown = 0;
	pieces.port.onmessage = ({ data }) => {
		sentences.pause = set.pause;
		const before = sentences.hearing;
		const said = sentences.hear(data);
		if (!before && sentences.hearing) overVoice = false;
		if (sentences.hearing && speaking()) overVoice = true;
		if (performance.now() - shown > 60) {
			shown = performance.now();
			$("level").style.width = `${Math.min(100, Math.max(0, (20 * Math.log10(loud(data) / 32768 + 1e-6) + 55) * 2.4))}%`;
			$("state").textContent = sentences.hearing ? "Hearing you" : speaking() ? "Coco is speaking" : "Listening";
		}
		// The pause that ended it is part of the wait.
		if (said) void hear(said, performance.now() - set.pause, overVoice);
	};
	own.createMediaStreamSource(stream).connect(pieces);
	$("mic").textContent = "Stop listening";
	$("state").textContent = "Listening";
});
$("mic").addEventListener("click", listen);
$("typed").addEventListener("submit", (e) => {
	e.preventDefault();
	const text = e.target.text.value.trim();
	if (!text) return;
	e.target.reset();
	context();
	void hear(text);
});

// ---------- The side ----------

function drawSetups() {
	$("setups").replaceChildren(
		...lab.setups.map((s) =>
			el("div", { class: "setup" },
				el("label", {}, el("input", { type: "checkbox", checked: set.setups.includes(s.id), onchange: (e) => {
					const setups = lab.setups.map((x) => x.id).filter((id) => (id === s.id ? e.target.checked : set.setups.includes(id)));
					if (!setups.length) return void (e.target.checked = true);
					change({ setups, follow: setups.includes(set.follow) ? set.follow : setups[0] });
					drawSetups();
				} }), el("span", {}, el("b", {}, s.name), el("small", {}, s.about))),
				el("input", { type: "radio", name: "follow", "aria-label": `Coco follows ${s.name}`, checked: set.follow === s.id, onchange: () => {
					change({ follow: s.id, setups: lab.setups.map((x) => x.id).filter((id) => id === s.id || set.setups.includes(id)) });
					drawSetups();
				} }),
			),
		),
	);
}

const results = new Map(); // setup → sample → { does, ms } or { failed }
function drawSamples() {
	$("run").hidden = !lab.samples.length;
	$("samples").replaceChildren(
		...lab.samples.map((s) =>
			el("div", { class: "sample" },
				el("p", { dir: "auto" }, s.text),
				picker(s.should, tried(async (should) => {
					await ask(`/samples/${s.id}`, { method: "PUT", body: form({ should, text: s.text }) });
					s.should = should;
					drawSamples();
				})),
				el("button", { type: "button", class: "button small", onclick: tried(async () => {
					await ask(`/samples/${s.id}`, { method: "DELETE" });
					lab.samples = lab.samples.filter((x) => x !== s);
					drawSamples();
				}) }, "Remove"),
				[...results].filter(([, all]) => all.has(s.id) && all.get(s.id).does !== s.should).map(([setup, all]) => el("small", { class: "failed" }, `${nameOf(setup)}: ${all.get(s.id).failed ?? words(all.get(s.id).does)}`)),
			),
		),
	);
	const rows = [...results].map(([setup, all]) => {
		const done = lab.samples.filter((s) => all.has(s.id)).map((s) => ({ ...all.get(s.id), should: s.should }));
		const right = done.filter((d) => d.does === d.should).length;
		// Slower than it could be, but the text model can still do it.
		const slower = done.filter((d) => d.does === "think" && !["think", "ignore", "unfinished"].includes(d.should)).length;
		const ms = done.filter((d) => d.ms).map((d) => d.ms).sort((a, b) => a - b);
		return el("tr", {}, el("th", { scope: "row" }, nameOf(setup)), el("td", {}, `${right}/${done.length}`), el("td", {}, slower), el("td", {}, done.length - right - slower), el("td", {}, ms.length ? seconds(ms[ms.length >> 1]) : "–"));
	});
	$("score").replaceChildren(...(rows.length ? [el("table", {}, el("thead", {}, el("tr", {}, ["Setup", "Right", "Left to ChatGPT", "Wrong", "Usual time"].map((t) => el("th", { scope: "col" }, t)))), el("tbody", {}, rows))] : []));
}
$("run").addEventListener("click", tried(async () => {
	const button = $("run");
	button.disabled = true;
	results.clear();
	for (const id of set.setups) results.set(id, new Map());
	const waiting = [...lab.samples];
	let done = 0;
	const work = async () => {
		for (let s; (s = waiting.shift()); ) {
			const r = await ask("/hear", { method: "POST", body: form({ ...moment(), sample: s.id }) });
			for await (const m of lines(r)) if (m.type === "decided" || m.type === "failed") results.get(m.setup)?.set(s.id, m.type === "failed" ? { failed: m.reason } : { does: m.does, ms: m.ms });
			button.textContent = `Tried ${++done} of ${lab.samples.length}`;
		}
	};
	try {
		await Promise.all([work(), work(), work()]);
	} finally {
		button.disabled = false;
		button.textContent = "Try them all";
		drawSamples();
	}
}));

function drawKnobs() {
	const field = (label, input, hint) => el("label", { class: "knob" }, el("span", {}, label), input, hint && el("small", {}, hint));
	const range = (key, min, max, step, show) => {
		const value = el("output", {}, show(set[key]));
		return el("span", { class: "range" }, el("input", { type: "range", min, max, step, value: set[key], oninput: (e) => {
			change({ [key]: Number(e.target.value) });
			value.textContent = show(set[key]);
		} }), value);
	};
	const text = (key, rows) => {
		const e = el("textarea", { class: "input", rows, onchange: () => change({ [key]: e.value }) });
		e.value = set[key];
		return e;
	};
	const select = (key, all) => el("select", { class: "input", onchange: (e) => change({ [key]: e.target.value }) }, all.map(([v, name]) => el("option", { value: v, selected: v === set[key] }, name)));
	$("knobs").replaceChildren(
		field("Pause that ends a sentence", range("pause", 200, 1500, 50, (v) => `${v} ms`), "Shorter answers sooner, but cuts you off more."),
		field("Counts as said to Coco from", range("forCoco", 0, 1, 0.05, percent)),
		field("Acts without ChatGPT from", range("sure", 0.3, 1, 0.05, percent), "How sure the decider must be."),
		field("Voice", select("voice", [...lab.voices.map((v) => [v, `${v[0].toUpperCase()}${v.slice(1)}, English`]), ["browser", "This browser's own"], ["none", "None"]]), "Other languages use the browser's own voice."),
		field("ChatGPT thinks", select("effort", [["none", "Not at all, fastest"], ["low", "A little"], ["medium", "Some"], ["high", "A lot"]])),
		field("Who Coco should be", text("character", 3)),
		field("Languages you speak", text("languages", 1)),
		field("Apps on the pretend phone", text("apps", 3)),
		field("On its screen, one thing a line", text("screen", 4), "For “press send” or “open the second chat”."),
		el("label", { class: "check" }, el("input", { type: "checkbox", checked: set.away, onchange: (e) => change({ away: e.target.checked }) }), el("span", {}, "Another app is in front")),
	);
}

function drawLogin(connecting) {
	$("chatgpt").open ||= !lab.connected;
	if (connecting)
		$("login").replaceChildren(el("p", {}, "Open ", el("a", { href: connecting.url, target: "_blank", rel: "noreferrer" }, "ChatGPT's sign-in page"), " and enter this code:"), el("p", { class: "code" }, connecting.userCode));
	else if (lab.connected)
		$("login").replaceChildren(el("p", {}, "Connected. Coco answers through your ChatGPT plan."), el("button", { type: "button", class: "button small", onclick: tried(async () => {
			await ask("/chatgpt", { method: "DELETE" });
			lab.connected = false;
			drawLogin();
		}) }, "Disconnect"));
	else
		$("login").replaceChildren(el("p", {}, "Connect your ChatGPT plan to get answers. The rest works without it."), el("button", { type: "button", class: "button small", onclick: tried(async () => {
			const code = await (await ask("/chatgpt/connect", { method: "POST" })).json();
			drawLogin(code);
			try {
				while (!lab.connected) {
					await new Promise((r) => setTimeout(r, code.intervalSec * 1000));
					({ connected: lab.connected } = await (await ask("/chatgpt/poll", { method: "POST" })).json());
				}
			} finally {
				drawLogin();
			}
		}) }, "Connect ChatGPT"));
}

drawSetups();
drawSamples();
drawKnobs();
drawLogin();
