// Search with AI: the server lets a model search the mail and streams its steps, then the messages it chose
// (docs/ai/API.md). They take the place of the ordinary results in the list; `st.ai` says how far it is.
import { renderList } from "./list.js";
import { keyOf, st } from "./state.js";
import { TZ } from "./filters.js";
import { ui } from "./shell.js";

const { h, icon } = coco;

let run = null;
let said; // always there, so that screen readers announce the steps and the arrival of the results

/** Ends a search that runs and forgets its results. The caller draws the list. */
export function dropAi() {
	run?.abort();
	run = null;
	st.ai = null;
}

/** Offered once there are words to search for, unless the server has no AI. */
export const aiOffered = () => !!st.q?.typed && !st.pending && !sessionStorage.aiOff;

/** What takes the focus in each state (null: the ordinary results again). */
const FOCUS = { running: "[data-stop]", done: ".ai-bar h1", failed: "[data-ai]", null: "[data-ai]" };

/** Draws the state; the focus follows what replaces the list's content, unless it is somewhere else. */
export function turnAi(next) {
	const here = document.activeElement === document.body || ui.scroller.contains(document.activeElement);
	st.ai = next;
	renderList();
	if (here) ui.scroller.querySelector(FOCUS[next?.state ?? null])?.focus();
	if (!said?.isConnected) document.body.append((said = h("div", { class: "sr-only", role: "status" })));
	// A failure is an alert of its own.
	said.textContent = !next ? "Normal results" : next.state === "done" ? `AI results: ${st.rows.length} found` : next.state === "running" ? "AI search started" : "";
}

/** The steps change only their own line: Stop stays the same button, with the focus if it has it, also over results. */
function running(stop) {
	const step = h("p", { class: "step" }, "Starting…");
	const node = h("div", { class: "ai-bar" }, h("div", { class: "spinner", "aria-hidden": "true" }), h("div", {}, step), h("button", { type: "button", class: "btn", "data-stop": true, onclick: stop }, "Stop"));
	return { state: "running", node, hits: new Map(), say: (text) => (step.textContent = said.textContent = `${text}…`) };
}

export async function startAi() {
	dropAi();
	const controller = (run = new AbortController());
	const show = (next) => {
		if (run !== controller) return;
		run = null;
		turnAi(next);
	};
	const failed = (message) => show({ state: "failed", message });
	const progress = running(() => (controller.abort(), progress.hits.size ? done("The search was stopped, so there may be more.") : show(null)));
	/** What was found becomes the list: opened, selected and changed like any other rows. */
	const list = () => Object.assign(st, { rows: [...progress.hits.values()].map((hit) => hit.item.data), hasMore: false, searchNext: null, error: "" });
	const done = (note) => show({ state: "done", note, hits: progress.hits });
	/** What was found stays, however the search ends. */
	const interrupted = (message) => (progress.hits.size ? done("The search was interrupted, so there may be more.") : failed(message));
	turnAi(progress);
	try {
		const { query: q, container } = st.q;
		const res = await fetch("/api/search/agent", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ q, tz: TZ, container }), signal: controller.signal });
		if (res.status === 401) return void (location.href = "/login.html");
		if (res.status === 501) return (sessionStorage.aiOff = "1"), show(null);
		if (!res.ok) return failed((await res.json().catch(() => ({}))).error || "The AI search failed.");
		const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
		let buffer = "";
		for (;;) {
			const { value, done: ended } = await reader.read();
			if (run !== controller) return;
			buffer += value ?? "";
			const lines = buffer.split("\n");
			buffer = ended ? "" : lines.pop();
			for (const line of lines) {
				if (!line.trim()) continue;
				const m = JSON.parse(line);
				if (m.type === "progress") progress.say(m.text);
				else if (m.type === "error") return interrupted(m.message);
				else if (m.type === "found") {
					if (!progress.hits.size) st.gen++; // a page of the ordinary results that is still on its way is dropped
					for (const hit of m.items) progress.hits.set(keyOf(hit.item.data), hit);
					list();
					renderList();
				} else if (m.type === "result") {
					if (!progress.hits.size) st.gen++, (ui.scroller.scrollTop = 0);
					progress.hits = new Map(m.items.map((hit) => [keyOf(hit.item.data), hit]));
					list();
					return done(m.note);
				}
			}
			if (ended) return interrupted("The AI search was interrupted.");
		}
	} catch {
		if (!controller.signal.aborted) interrupted("The AI search was interrupted. Check your connection.");
	}
}

export const aiButton = (cls, label = "Search with AI") => h("button", { type: "button", class: cls, "data-ai": true, onclick: startAi }, icon("sparkle"), label);

/** Why the AI chose a message, whole and with the words that matter marked; a sparkle says that the words are its own. */
export function aiPreview({ preview, highlights, written }) {
	const parts = [];
	let at = 0;
	for (const [start, end] of highlights) {
		if (start < at || end <= start || end > preview.length) continue;
		parts.push(preview.slice(at, start), h("mark", {}, preview.slice(start, end)));
		at = end;
	}
	return h("span", { class: "snippet full", dir: "auto" }, written ? h("span", { class: "spark", role: "img", "aria-label": "Preview written by AI", title: "Preview written by AI" }, icon("sparkle")) : null, parts, preview.slice(at));
}
