import { CALENDAR_JS } from "./calendar-script";
import { ICONS } from "./icons";
import { LIVE_JS } from "./live-script";
import { TINT_COUNT } from "./theme";

/**
 * `/coco.js`, the one script of every page. Everything is delegated from the document, so it also serves DOM built later.
 * Pages use it through attributes:
 *   data-confirm="…"         on a submit button: asks first (data-confirm-action names the button that goes ahead)
 *   data-live (with an id)   kept up to date by re-reading the page when something changes (`Page`'s `live`: the body's
 *                            data-changes and data-since); what is typed elsewhere stays
 *   data-scroll-end          starts scrolled to its end, and stays there as data-live content or a picture inside it grows
 *   label.files              a button that picks files: its <output> says how many are chosen
 *   data-close               the link Escape follows, unless something typed on the page would be lost
 *   data-agent               on a POST form: runs the agentic search here, showing its steps, into #results
 *   data-normal              the link back from AI results to the list's own
 *   data-day, data-cal       on an <output> in a form: the day chosen there (in that calendar), written in the other one
 * #results carries data-list (the address of the list it shows) and data-user. AI results are kept in this tab for that
 * person coming back to that list, follow what is then done to a conversation, and are dropped on the sign-in page.
 * The sidebar of narrow screens opens without this script (`details.nav-toggle`); here it also takes the focus, keeps it
 * out of the covered page, and closes on Escape.
 *   data-keep-nav            a button of the sidebar that leaves the narrow screen's sidebar open
 * Scripts of a page build with `coco.h` (text only, never markup) and use `coco.icon`, `coco.avatar`, `coco.tint`,
 * `coco.dialog`, `coco.modal`, `coco.confirm`, `coco.toast`, `coco.times` and `coco.live`.
 */
export const script = String.raw`"use strict";
const coco = (() => {
const ICONS = ${JSON.stringify(ICONS)};
${CALENDAR_JS}
${LIVE_JS}

/** h("tag", {attr: value, onclick: fn}, ...children): an element. Strings become text nodes, so nothing is ever markup. */
function h(tag, attrs, ...children) {
	const e = document.createElement(tag);
	for (const [k, v] of Object.entries(attrs || {})) {
		if (v === undefined || v === null || v === false) continue;
		if (k.startsWith("on")) e.addEventListener(k.slice(2), v);
		else if (k === "class") e.className = v;
		// Through the CSSOM: the pages' policy refuses style attributes.
		else if (k === "vars") for (const [name, value] of Object.entries(v)) e.style.setProperty(name, value);
		else e.setAttribute(k, v === true ? "" : String(v));
	}
	e.append(...children.flat(9).filter((c) => c !== null && c !== undefined && c !== false && c !== ""));
	return e;
}

function icon(name) {
	const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg");
	svg.setAttribute("class", "icon");
	svg.setAttribute("viewBox", "0 0 24 24");
	svg.setAttribute("aria-hidden", "true");
	for (const d of ICONS[name]) {
		const p = document.createElementNS(svg.namespaceURI, "path");
		p.setAttribute("d", d);
		svg.append(p);
	}
	return svg;
}

/** The tint of a name, the same number as theme.ts and the phone pick (a test keeps them equal). */
function tint(name) {
	let n = 0;
	const s = name.trim().toLowerCase();
	for (let i = 0; i < s.length; i++) n = (n * 31 + s.charCodeAt(i)) >>> 0;
	return n % ${TINT_COUNT};
}

/** Initials on the one quiet colour everyone has, like the Avatar component. */
function avatar(name) {
	const initials = (name.match(/\p{L}+/gu) || []).map((w) => [...w][0]);
	const text = initials.length > 1 ? initials[0] + initials[initials.length - 1] : initials[0];
	return h("span", { class: "avatar", "aria-hidden": "true" }, text || icon("user"));
}

/** Server times are UTC text; show them in the reader's own time zone, in lists as short as they stay clear. */
function times(scope) {
	const now = new Date();
	const day = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
	for (const t of scope.querySelectorAll("time[datetime]")) {
		const d = new Date(t.dateTime);
		const clock = d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
		const days = Math.round((day(now) - day(d)) / 86400000);
		if (days === 0) t.textContent = clock;
		else if (!t.classList.contains("short")) t.textContent = d.toLocaleString([], { dateStyle: "medium", timeStyle: "short" });
		else if (days === 1) t.textContent = "Yesterday";
		else if (d.getFullYear() === now.getFullYear()) t.textContent = d.toLocaleDateString([], { day: "numeric", month: "short" });
		else t.textContent = d.toLocaleDateString([], { dateStyle: "medium" });
		t.title = d.toLocaleString([], { dateStyle: "full", timeStyle: "short" });
	}
}

/** Asks in a dialog; resolves with the form's data when the person goes ahead, null when they don't. */
function dialog({ title, body, action, danger }) {
	return new Promise((resolve) => {
		const go = h("button", { class: danger ? "btn danger" : "btn primary", value: "go" }, action);
		const cancel = h("button", { class: "btn", type: "button", onclick: () => d.close() }, "Cancel");
		const form = h("form", { class: "stack", method: "dialog" }, h("h2", { id: "ask-title" }, title), body, h("div", { class: "actions end" }, cancel, go));
		const d = h("dialog", { class: "dialog ask", "aria-labelledby": "ask-title" }, form);
		d.addEventListener("close", () => {
			const data = d.returnValue === "go" ? new FormData(form) : null;
			d.remove();
			resolve(data);
		});
		document.body.append(d);
		d.showModal();
	});
}

const confirm = (message, action) => dialog({ title: message, body: [], action, danger: true }).then((data) => data !== null);

let modals = 0;
/**
 * A window over the page with a title and an X, for a page's own content. A docked one stands in the corner of a wide
 * screen and leaves the page usable. mayClose (may be async) can refuse the X and
 * Escape. Returns the <dialog>; it is gone once closed.
 */
function modal({ title, body, cls, mayClose, docked }) {
	const id = "modal-" + ++modals;
	const leave = async () => {
		if (!mayClose || (await mayClose())) d.close();
	};
	const close = h("button", { class: "icon-btn", type: "button", "aria-label": "Close", title: "Close", onclick: leave }, icon("close"));
	const d = h("dialog", { class: "dialog " + (cls || ""), "aria-labelledby": id }, h("header", {}, h("h2", { id }, title), close), body);
	d.addEventListener("cancel", (e) => {
		if (e.target !== d) return;
		e.preventDefault();
		leave();
	});
	d.addEventListener("close", (e) => {
		if (e.target === d) d.remove();
	});
	document.body.append(d);
	if (docked && matchMedia("(min-width:720px)").matches) {
		d.classList.add("docked");
		d.addEventListener("keydown", (e) => {
			if (e.key !== "Escape") return;
			e.stopPropagation();
			leave();
		});
		d.show();
	} else d.showModal();
	return d;
}

// Always there, so that screen readers announce what is put in it.
const toasts = h("div", { role: "status" });
document.body.append(toasts);
let toastTimer;
/**
 * Says what just happened, for a few seconds; an error stays until it is closed or replaced. action is the word of a
 * button that calls run (Undo).
 */
function toast(message, { error, action, run } = {}) {
	document.querySelector(".toast")?.remove();
	clearTimeout(toastTimer);
	if (!message) return;
	const box = h(
		"div",
		{ class: error ? "toast failed" : "toast" },
		icon(error ? "alert" : "check"),
		h("span", {}, message),
		action && h("button", { class: "btn secondary", type: "button", onclick: () => { box.remove(); run(); } }, action),
		h("button", { class: "icon-btn", type: "button", "aria-label": "Close" }, icon("close")),
	);
	// An open dialog covers the page and everything on it, so what is said while one is open is said in there.
	([...document.querySelectorAll("dialog[open]:not(.docked)")].pop() || toasts).append(box);
	if (!error) toastTimer = setTimeout(() => box.remove(), 8000);
}

const openNav = () => document.querySelector(".nav-toggle[open]");
const closeNav = () => {
	const nav = openNav();
	if (nav) nav.open = false;
};

/** While the sidebar is open the focus moves into it and can't reach what it covers; a tap there still closes it. */
function navToggled(nav) {
	for (const e of document.querySelectorAll(".main > :not(.topbar), .topbar > :not(.nav-toggle)")) e.inert = nav.open;
	const button = nav.querySelector("summary");
	button.tabIndex = nav.open ? -1 : 0;
	(nav.open ? document.querySelector(".side a, .side button") : button)?.focus();
}

document.addEventListener("toggle", (e) => {
	if (e.target.matches(".nav-toggle")) navToggled(e.target);
}, true);
if (openNav()) navToggled(openNav()); // opened before this script had loaded
matchMedia("(min-width:1080px)").addEventListener("change", closeNav);

document.addEventListener("click", (e) => {
	const t = e.target;
	if (t.closest(".side a, .side button") && !t.closest("[data-keep-nav]")) closeNav();
	if (t.closest(".toast .icon-btn")) t.closest(".toast").remove();
	for (const m of document.querySelectorAll("details.menu[open]")) if (!m.contains(t)) m.open = false;
});

const typed = () => [...document.querySelectorAll("textarea, input:not([type=checkbox], [type=radio], [type=file])")].some((f) => f.value !== f.defaultValue);

document.addEventListener("keydown", (e) => {
	if (e.key !== "Escape" || e.isComposing || document.querySelector("dialog[open], :popover-open")) return;
	const menu = document.querySelector("details.menu[open]");
	if (menu) {
		menu.open = false;
		menu.querySelector("summary").focus();
	} else if (openNav()) closeNav();
	else if (!typed()) document.querySelector("[data-close]")?.click();
});

const agreed = new WeakSet();
document.addEventListener("submit", (e) => {
	const button = e.submitter;
	if (!button?.dataset.confirm || agreed.delete(button)) return;
	e.preventDefault();
	confirm(button.dataset.confirm, button.dataset.confirmAction).then((yes) => {
		if (!yes) return;
		agreed.add(button);
		e.target.requestSubmit(button);
	});
});

const regions = new Map([...document.querySelectorAll("[data-live]")].map((e) => [e.id, e.innerHTML]));

/** Someone is in the middle of something in there: it is left for later. */
const busy = (region) => {
	const s = getSelection();
	return (s && !s.isCollapsed && region.contains(s.anchorNode)) || region.querySelector("details[open]");
};

/** Reads the page again and takes over what changed; false when some of it has to wait. */
async function refresh() {
	const res = await fetch(location.href, { cache: "no-store" });
	if (res.redirected) return location.reload();
	if (!res.ok) return false;
	const page = new DOMParser().parseFromString(await res.text(), "text/html");
	let done = true;
	for (const [id, before] of regions) {
		const region = document.getElementById(id);
		const fresh = page.getElementById(id);
		if (!region?.hasAttribute("data-live") || !fresh || fresh.innerHTML === before) continue;
		if (busy(region)) {
			done = false;
			continue;
		}
		const scroller = region.closest("[data-scroll-end]");
		const atEnd = scroller && scroller.scrollHeight - scroller.scrollTop - scroller.clientHeight < 40;
		const focused = region.contains(document.activeElement) ? document.activeElement.getAttribute("href") : null;
		regions.set(id, fresh.innerHTML);
		region.replaceChildren(...fresh.childNodes);
		times(region);
		if (focused) [...region.querySelectorAll("a")].find((a) => a.getAttribute("href") === focused)?.focus();
		if (atEnd) scroller.scrollTop = scroller.scrollHeight;
	}
	return done;
}

// A picture that has loaded takes more room than before: whoever was at the end stays there.
const tops = new WeakMap();
const away = new WeakSet();
document.addEventListener("scroll", (e) => {
	const s = e.target;
	if (!s.matches?.("[data-scroll-end]")) return;
	if (s.scrollHeight - s.scrollTop - s.clientHeight < 40) away.delete(s);
	else if (s.scrollTop < (tops.get(s) ?? 0)) away.add(s);
	tops.set(s, s.scrollTop);
}, true);
document.addEventListener("load", (e) => {
	const s = e.target.closest?.("[data-scroll-end]");
	if (s && !away.has(s)) s.scrollTop = s.scrollHeight;
}, true);

document.addEventListener("change", (e) => {
	const said = e.target.closest(".files")?.querySelector("output");
	if (said) said.value = e.target.files.length ? e.target.files.length + " chosen" : said.defaultValue;
});

// ---------- A day in both calendars ----------

function otherDay(out) {
	const fields = out.form.elements;
	const cal = out.dataset.cal;
	const other = cal === "gregorian" ? "jalali" : "gregorian";
	let date;
	if (cal === "gregorian") date = parseIso(fields[out.dataset.day].value);
	else {
		const [y, m, d] = ["y", "m", "d"].map((k) => Number(fields[out.dataset.day + k].value));
		date = y && m && d ? { y, m, d: Math.min(d, daysInMonth(cal, y, m)) } : null;
	}
	out.value = date ? formatDate(other, convert(date, cal, other)) : "";
}

document.addEventListener("input", (e) => {
	for (const out of e.target.form?.querySelectorAll("output[data-day]") ?? []) otherDay(out);
});

// ---------- The agentic search ----------

// The server reads dates in this time zone.
document.cookie = "tz=" + Intl.DateTimeFormat().resolvedOptions().timeZone + "; Path=/; Max-Age=31536000; SameSite=Lax";

const KEPT = "coco-ai";
const results = () => document.getElementById("results");
/** The list's own content, while AI results (or their progress) stand in its place. */
let normal = null;
let running = null;

// Always there, so that screen readers announce the steps and the arrival of the results.
const said = h("div", { class: "sr-only" });
said.setAttribute("role", "status");
document.body.append(said);
const say = (text) => (said.textContent = text);

/** Whether the focus is in the list's place (or nowhere), so that it may follow what replaces it. */
const focusHere = () => document.activeElement === document.body || results().contains(document.activeElement);

function focusOn(selector) {
	const target = results().querySelector(selector);
	if (!target) return;
	if (!target.matches("a, button")) target.tabIndex = -1;
	target.focus();
}

const kept = () => {
	const all = JSON.parse(sessionStorage.getItem(KEPT) || "null");
	const region = results();
	return all && region && all.user === region.dataset.user && all.list === region.dataset.list ? all : null;
};

const keep = (html) => sessionStorage.setItem(KEPT, JSON.stringify({ user: results().dataset.user, list: results().dataset.list, html }));

/** The path this app is under ("/messenger"), or "" on a domain of its own. The server puts it in front of the links of a page. */
const root = document.documentElement.dataset.root ?? "";
/** The same for HTML that comes in pieces. */
const rooted = (html) => html.replace(/( (?:href|src|action|formaction)=")(?=\/(?!\/))/g, "$1" + root);

/** Changes the rows of one conversation in the kept results (which are only a copy of what the server rendered). */
function updateKept(path, change) {
	const all = kept();
	if (!all) return;
	const t = document.createElement("template");
	t.innerHTML = all.html;
	for (const a of t.content.querySelectorAll("a.row")) if (new URL(a.getAttribute("href"), location.origin).pathname === path) change(a);
	keep(t.innerHTML);
}

function markUnread(row, unread) {
	row.classList.toggle("unread", unread);
	row.querySelector(".unread-mark")?.remove();
	if (!unread) return;
	const mark = h("span", { class: "unread-mark" });
	mark.setAttribute("role", "img");
	mark.setAttribute("aria-label", "1 unread");
	row.querySelector(".row-bottom").append(mark);
}

// Marked unread, reported as spam or deleted: the kept results show it (a deleted one is no result any more).
document.addEventListener("submit", (e) => {
	const form = e.target;
	const match = /^(\/c\/[^/]+\/[^/]+)\/(state|flag)$/.exec(new URL(form.action).pathname);
	if (!match || !results()) return;
	const { field, value } = Object.fromEntries(new FormData(form));
	if (match[2] === "flag" && value === "1") updateKept(match[1], (row) => row.remove());
	if (field === "read") updateKept(match[1], (row) => markUnread(row, value === "0"));
});

function marked(on) {
	const url = new URL(location.href);
	if (on) url.searchParams.set("ai", "1");
	else url.searchParams.delete("ai");
	history.replaceState(history.state, "", url);
}

function takeOver(region, ...content) {
	normal ??= [...region.childNodes];
	region.removeAttribute("data-live");
	region.replaceChildren(...content);
}

function showNormal() {
	running?.abort();
	running = null;
	const region = results();
	if (!region || !normal) return;
	const here = focusHere();
	region.replaceChildren(...normal);
	region.setAttribute("data-live", "");
	normal = null;
	marked(false);
	say("Normal results");
	if (here) focusOn(region.querySelector("[data-agent] button") ? "[data-agent] button" : "a");
}

/** AI results from HTML the server rendered, with the open conversation marked. */
function showAi(html) {
	const region = results();
	takeOver(region);
	region.innerHTML = html;
	times(region);
	for (const a of region.querySelectorAll("a.row")) if (new URL(a.href).pathname === location.pathname) a.setAttribute("aria-current", "true");
}

function button(cls, text, onClick) {
	const b = h("button", { class: cls }, text);
	b.type = "button";
	b.addEventListener("click", onClick);
	return b;
}

async function agent(action, fields) {
	running?.abort();
	const run = (running = new AbortController());
	const step = h("p", { class: "step" }, "Starting…");
	const spinner = h("div", { class: "spinner" });
	spinner.setAttribute("aria-hidden", "true");
	/** Where the results go, over the bar with the step: nothing above them moves them. */
	const rows = h("div", {}, h("p", { class: "empty" }, "What the AI finds appears here."));
	/** The page of what was found so far, once there is something: it stays when the search stops. */
	let partial = null;
	const finish = (html, words) => {
		running = null;
		const row = document.activeElement.closest?.("#results a.row")?.href;
		const follow = focusHere();
		showAi(html);
		say(words);
		if (row) [...results().querySelectorAll("a.row")].find((a) => a.href === row)?.focus();
		else if (follow) focusOn(".ai-bar h1, .ai-state button");
	};
	const found = () => "AI results: " + results().querySelectorAll("a.row").length + " found";
	const stop = button("btn", "Stop", () => {
		if (!partial) return showNormal();
		run.abort();
		finish(partial, "AI search stopped");
	});
	const here = focusHere();
	takeOver(results(), rows, h("div", { class: "ai-bar" }, spinner, h("div", {}, step), stop));
	if (here) stop.focus();
	say("AI search started");
	try {
		const res = await fetch(action, { method: "POST", body: fields, headers: { Accept: "application/x-ndjson" }, signal: run.signal });
		if (res.redirected) return location.reload();
		if (!res.ok) throw new Error("status " + res.status);
		const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
		let buffer = "";
		for (;;) {
			const { value, done } = await reader.read();
			buffer += value ?? "";
			const lines = buffer.split("\n");
			buffer = done ? "" : lines.pop();
			for (const line of lines) {
				if (!line.trim()) continue;
				const message = JSON.parse(line);
				for (const part of ["rows", "html"]) message[part] &&= rooted(message[part]);
				if (message.type === "progress") say((step.textContent = message.text + "…"));
				if (message.type === "found") {
					if (!partial) {
						rows.className = "block";
						rows.replaceChildren();
					}
					partial = message.html;
					rows.insertAdjacentHTML("beforeend", message.rows);
					times(rows);
					// Opening one leaves this page: coming back shows what was found until then.
					marked(true);
					keep(partial);
					say(found());
				}
				if (message.type === "page") {
					marked(true);
					if (message.ok) keep(message.html);
					// A failure is an alert of its own; results are announced here.
					finish(message.html, "");
					if (message.ok) say(found());
					return;
				}
			}
			if (done) throw new Error("no result");
		}
	} catch {
		if (run.signal.aborted) return;
		if (partial) return finish(partial, "AI search interrupted");
		running = null;
		const again = button("btn primary", "Try again", () => agent(action, fields));
		const why = "The AI search was interrupted. Check your connection.";
		const follow = focusHere();
		takeOver(results(), h("div", { class: "ai-state" }, h("p", {}, why), again, button("btn", "Show normal results", showNormal)));
		if (follow) again.focus();
		say(why);
	}
}

document.addEventListener("submit", (e) => {
	const form = e.target;
	if (!form.matches("[data-agent]") || !results()) return;
	e.preventDefault();
	agent(form.action, new URLSearchParams(new FormData(form)));
});

document.addEventListener("click", (e) => {
	if (!e.target.closest("[data-normal]") || !normal) return;
	e.preventDefault();
	showNormal();
});

times(document);
// Signed out: nothing of the previous person's stays in this tab.
if (document.querySelector('form[action$="/login"]')) sessionStorage.removeItem(KEPT);
// Opening a conversation has read it.
if (location.pathname.startsWith(root + "/c/")) updateKept(location.pathname, (row) => markUnread(row, false));
if (new URL(location.href).searchParams.has("ai") && kept()) showAi(kept().html);
for (const s of document.querySelectorAll("[data-scroll-end]")) s.scrollTop = s.scrollHeight;
document.querySelector(".pane .row[aria-current]")?.scrollIntoView({ block: "nearest" });
const { changes, since } = document.body.dataset;
if (changes && regions.size) live(changes, Number(since), refresh);

return { h, icon, tint, avatar, dialog, modal, confirm, toast, times, live };
})();
`;
