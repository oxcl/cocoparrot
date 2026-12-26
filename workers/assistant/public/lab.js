import { loud, RATE, Sentences, wav } from "./sound.js";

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

const LANGUAGES = [["", "The model finds out"], ["en", "English"], ["fa", "Persian"], ["hy", "Armenian"], ["de", "German"], ["ru", "Russian"]];
const set = {
	models: ["@cf/openai/whisper-large-v3-turbo", "@cf/deepgram/nova-3", "elevenlabs/scribe-v3", "openai/whisper-large-v3-turbo", "openai/gpt-4o-transcribe"],
	language: "",
	pause: 600,
	...JSON.parse(localStorage.getItem("ears") ?? "{}"),
};
function change(changes) {
	Object.assign(set, changes);
	localStorage.setItem("ears", JSON.stringify(set));
}

const lab = await (await ask("/lab")).json();
const usable = (m) => lab.connected || !m.openRouter;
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
	body.append("language", set.language);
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

let stopListening;
$("mic").addEventListener("click", tried(async () => {
	if (stopListening) return stopListening();
	$("mic").disabled = true;
	try {
		const stream = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 } }).catch(() => {
			throw new Error("The browser doesn't give the microphone. Allow it for this page and try again.");
		});
		const context = new AudioContext({ sampleRate: RATE });
		await context.audioWorklet.addModule("/mic.js");
		const pieces = new AudioWorkletNode(context, "pieces");
		const sentences = new Sentences(set.pause);
		let shown = 0;
		pieces.port.onmessage = ({ data }) => {
			if (!stopListening) return;
			sentences.pause = set.pause;
			const said = sentences.hear(data);
			// The pause that ended it is part of the wait.
			if (said) void hear(said, performance.now() - set.pause);
			if (performance.now() - shown < 60) return;
			shown = performance.now();
			$("level").style.width = `${Math.min(100, Math.max(0, (20 * Math.log10(loud(data) / 32768 + 1e-6) + 55) * 2.4))}%`;
			$("state").textContent = sentences.hearing ? "Hearing you" : "Listening";
		};
		stopListening = () => {
			stopListening = undefined;
			stream.getTracks().forEach((t) => t.stop());
			void context.close();
			$("mic").textContent = "Start listening";
			$("state").textContent = "The microphone is off";
			$("level").style.width = "0";
			// In the middle of a sentence, that ends it, without the pause.
			const said = sentences.end();
			if (said) void hear(said, performance.now());
		};
		context.createMediaStreamSource(stream).connect(pieces);
		$("mic").textContent = "Stop listening";
		$("state").textContent = "Listening";
	} finally {
		$("mic").disabled = false;
	}
}));

// ---------- What to try ----------

$("language").append(...LANGUAGES.map(([code, name]) => el("option", { value: code, selected: code === set.language }, name)));
$("language").addEventListener("change", (e) => change({ language: e.target.value }));
const showPause = () => ($("paused").textContent = seconds(set.pause));
$("pause").value = set.pause;
$("pause").addEventListener("input", (e) => {
	change({ pause: Number(e.target.value) });
	showPause();
});
showPause();

// On a phone the sentences come right after it.
$("list").open = matchMedia("(min-width: 62rem)").matches;
const nameOf = (m) => `${m.name}${m.openRouter ? "" : " (Cloudflare)"}`;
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
	const parts = [...group("On Cloudflare", found.filter((m) => !m.openRouter)), ...group(lab.connected ? "On OpenRouter" : "On OpenRouter, once you gave your key", found.filter((m) => m.openRouter))];
	$("models").replaceChildren(...(parts.length ? parts : [el("p", { class: "nothing" }, "No model is called that.")]));
}
$("find").addEventListener("input", drawModels);

function drawKey() {
	if (lab.connected)
		return $("key").replaceChildren(el("p", {}, "Your key is saved. Each sentence costs a little of your credit for every OpenRouter model you ticked."), el("button", { type: "button", class: "button small", onclick: tried(async () => {
			await ask("/openrouter", { method: "DELETE" });
			lab.connected = false;
			drawKey();
			drawModels();
		}) }, "Remove the key"));
	const failed = el("p", { class: "failed", role: "alert" });
	$("key").replaceChildren(el("p", {}, "Paste a key from ", el("a", { href: "https://openrouter.ai/settings/keys", target: "_blank", rel: "noreferrer" }, "openrouter.ai"), " to use its models. It is kept on the server and never shown again."), el("form", { onsubmit: async (e) => {
		e.preventDefault();
		const button = e.target.querySelector("button");
		button.disabled = true;
		failed.textContent = "";
		try {
			await ask("/openrouter", { method: "PUT", headers: { "content-type": "application/json" }, body: JSON.stringify({ key: e.target.key.value }) });
			lab.connected = true;
			drawKey();
			drawModels();
		} catch (problem) {
			failed.textContent = problem.message;
			button.disabled = false;
		}
	} }, el("input", { name: "key", class: "input", type: "password", required: true, autocomplete: "off", "aria-label": "OpenRouter key" }), el("button", { class: "button small" }, "Save")), failed);
}
drawModels();
drawKey();
