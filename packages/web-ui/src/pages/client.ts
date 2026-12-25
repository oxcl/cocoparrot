/**
 * What pages can't do as plain HTML: keep unsaved text, copy, and select without loading again. Every page works
 * without it, except for copying. The components ask for each through attributes.
 */
export const script = String.raw`"use strict";

document.documentElement.classList.add("js");

// The server writes times on the clock of this browser.
const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
if (zone) document.cookie = "zone=" + zone + "; Path=/; Max-Age=31536000; SameSite=Lax; Secure";

const make = (tag, props, ...children) => {
	const el = Object.assign(document.createElement(tag), props);
	el.append(...children);
	return el;
};

// ---------- Text that isn't saved yet ----------
// Every text area of a form is kept in this browser while it differs from what is saved, until the form was saved.

const DRAFT = "draft:";
const drafts = () => Object.keys(localStorage).filter((key) => key.startsWith(DRAFT));

function keep(key, area) {
	try {
		if (area.value === area.defaultValue) localStorage.removeItem(key);
		else localStorage.setItem(key, JSON.stringify({ text: area.value, saved: area.defaultValue }));
	} catch {
		// No room or not allowed: the page works without it.
	}
}

function restore(key, area) {
	let draft;
	try {
		draft = JSON.parse(localStorage.getItem(key));
	} catch {
		return;
	}
	if (!draft || draft.text === area.value) return;
	area.value = draft.text;
	const says = draft.saved === area.defaultValue ? "This is what you wrote here and didn't save." : "This is what you wrote here and didn't save. The saved text was changed since then.";
	const badge = make("span", { className: "pill yellow", textContent: "Not saved yet" });
	const drop = make("button", { type: "button", className: "button", textContent: "Throw it away" });
	const bar = make("div", { className: "restored" }, make("span", { textContent: says }), drop);
	drop.addEventListener("click", () => {
		area.value = area.defaultValue;
		localStorage.removeItem(key);
		bar.remove();
		badge.remove();
	});
	area.closest(".field").append(bar);
	area.closest("details")?.querySelector("summary").append(badge);
}

const saved = document.querySelector("[data-saved]")?.dataset.saved;
if (saved) for (const key of drafts()) if (key.startsWith(DRAFT + saved + ":")) localStorage.removeItem(key);

for (const form of document.querySelectorAll("form[data-keep]")) {
	for (const area of form.querySelectorAll("textarea[name]:not([data-line])")) {
		const key = DRAFT + form.dataset.keep + ":" + area.name;
		restore(key, area);
		area.addEventListener("input", () => keep(key, area));
	}
}

for (const form of document.querySelectorAll("form[data-logout]")) {
	form.addEventListener("submit", (e) => {
		const unsaved = drafts();
		if (unsaved.length && !confirm("There is text in this browser that isn't saved yet. Logging out deletes it.")) return e.preventDefault();
		for (const key of unsaved) localStorage.removeItem(key);
	});
}

// Return sends the form from a field of one line, also from one that wraps.
for (const line of document.querySelectorAll("[data-line]")) {
	line.addEventListener("keydown", (e) => {
		if (e.key !== "Enter" || e.isComposing) return;
		e.preventDefault();
		line.form.requestSubmit();
	});
}

// ---------- Marking words ----------
// **words**{hl} in the text. Marks never lie inside each other or go over the end of a line; the same pen again takes it off.

function marked(text, from, to, pen) {
	const at = [];
	let plain = "";
	let end = 0;
	let marks = [];
	const take = (until) => {
		for (; end < until; end++) {
			at[end] = plain.length;
			plain += text[end];
		}
	};
	for (const m of text.matchAll(/\*\*(.+?)\*\*(?:\{(hl|ul|circle|b)\})?/g)) {
		take(m.index);
		for (; end < m.index + 2; end++) at[end] = plain.length;
		const start = plain.length;
		take(m.index + 2 + m[1].length);
		for (; end < m.index + m[0].length; end++) at[end] = plain.length;
		marks.push({ from: start, to: plain.length, pen: m[2] ?? "hl" });
	}
	take(text.length);
	at[end] = plain.length;
	let [a, b] = [at[from], at[to]];
	while (a < b && /\s/.test(plain[a])) a++;
	const line = plain.slice(a, b).indexOf("\n");
	if (line >= 0) b = a + line;
	while (b > a && /\s/.test(plain[b - 1])) b--;
	if (a === b || plain.slice(a, b).includes("**")) return null;
	const same = marks.some((m) => m.from === a && m.to === b && m.pen === pen);
	marks = marks.filter((m) => m.to <= a || m.from >= b);
	if (pen && !same) marks.push({ from: a, to: b, pen });
	marks.sort((x, y) => x.from - y.from);
	let out = "";
	let done = 0;
	let [start, stop] = [0, 0];
	for (const m of [...marks, { from: plain.length }]) {
		if (done <= a && a <= m.from) start = out.length + a - done;
		if (done <= b && b <= m.from) stop = out.length + b - done;
		out += plain.slice(done, m.from);
		if (m.to === undefined) break;
		const words = "**" + plain.slice(m.from, m.to) + "**{" + m.pen + "}";
		if (m.from === a) [start, stop] = [out.length, out.length + words.length];
		out += words;
		done = m.to;
		if (m.from === a) a = b = -1;
	}
	return { text: out, from: start, to: stop };
}

for (const button of document.querySelectorAll("[data-pen]")) {
	const area = button.closest(".field").querySelector("textarea");
	button.addEventListener("click", () => {
		const next = marked(area.value, area.selectionStart, area.selectionEnd, button.dataset.pen);
		if (!next) return say("Select the words in the text first.");
		area.value = next.text;
		area.focus();
		area.setSelectionRange(next.from, next.to);
		area.dispatchEvent(new Event("input"));
	});
}

// ---------- Saved where it stands ----------

// What the server refused is said like the note of a page that was loaded.
function say(text) {
	document.querySelector(".toast")?.remove();
	const close = make("button", { type: "button", className: "link", textContent: "Close" });
	const toast = make("div", { className: "toast error" }, make("span", { className: "says", textContent: text }), close);
	toast.setAttribute("role", "alert");
	close.addEventListener("click", () => toast.remove());
	document.body.append(toast);
}

// null when it was saved, else why not.
async function send(form) {
	try {
		const res = await fetch(form.action, { method: "POST", headers: { accept: "application/json" }, body: new URLSearchParams(new FormData(form)) });
		if (res.ok) return null;
		return (await res.json()).error;
	} catch {
		return "That wasn't saved. Check your connection and try again.";
	}
}

// Settings: one after the other, so that the last one chosen is the one that stays.
for (const form of document.querySelectorAll("form[data-saves]")) {
	const state = make("p", { className: "saved" });
	state.setAttribute("role", "status");
	form.append(state);
	let before = Promise.resolve();
	form.addEventListener("change", () => {
		state.textContent = "";
		before = before.then(async () => {
			const wrong = await send(form);
			if (wrong) say(wrong);
			else document.querySelector(".toast.error")?.remove();
			state.textContent = wrong ? "Not saved" : "Saved";
		});
	});
}

// A star: it changes at once, the same one wherever it is on the page, and is put back if the server refuses.
for (const form of document.querySelectorAll("form[data-toggle]")) {
	const [asOn, asOff] = JSON.parse(form.dataset.toggle);
	const all = [...document.querySelectorAll("form[data-toggle]")].filter((f) => f.action === form.action);
	const isOn = () => form.querySelector("button").getAttribute("aria-pressed") === "true";
	const set = (on) => {
		for (const f of all) {
			f.querySelector("button").setAttribute("aria-pressed", String(on));
			for (const [name, value] of Object.entries(on ? asOff : asOn)) f.elements[name].value = value;
		}
	};
	let busy = false;
	form.addEventListener("submit", async (e) => {
		e.preventDefault();
		if (busy) return;
		busy = true;
		const on = isOn();
		const sending = send(form);
		set(!on);
		const wrong = await sending;
		if (wrong) {
			set(on);
			say(wrong);
		}
		busy = false;
	});
}

// ---------- What time changes ----------
// The region is read again every half minute and on coming back to the page, unless somebody is in the middle of it.

const live = document.querySelector("[data-live]");
if (live) {
	let shown = live.innerHTML;
	const refresh = async () => {
		if (document.hidden || live.contains(document.activeElement)) return;
		try {
			const res = await fetch(location.href);
			const fresh = res.ok && new DOMParser().parseFromString(await res.text(), "text/html").querySelector("[data-live]")?.innerHTML;
			if (fresh && fresh !== shown && !live.contains(document.activeElement)) live.innerHTML = shown = fresh;
		} catch {
			// No connection: the next time.
		}
	};
	setInterval(refresh, 30000);
	document.addEventListener("visibilitychange", refresh);
}

// ---------- Messages, menus, copying ----------

for (const close of document.querySelectorAll("[data-dismiss]")) {
	close.addEventListener("click", (e) => {
		e.preventDefault();
		close.parentElement.remove();
	});
}

const menus = [...document.querySelectorAll("[data-menu]")];
const closeMenus = (but) => {
	for (const menu of menus) if (menu !== but) menu.open = false;
};
for (const menu of menus) {
	menu.addEventListener("toggle", () => {
		menu.classList.remove("flip");
		if (!menu.open) return;
		closeMenus(menu);
		const edge = (menu.closest("main") ?? document.body).getBoundingClientRect().right;
		if (menu.lastElementChild.getBoundingClientRect().right > edge - 8) menu.classList.add("flip");
	});
}
document.addEventListener("click", (e) => closeMenus(e.target.closest("[data-menu]")));
document.addEventListener("keydown", (e) => {
	if (e.key !== "Escape") return;
	const open = menus.find((menu) => menu.open);
	closeMenus();
	if (open?.contains(document.activeElement)) open.querySelector("summary").focus();
});

for (const button of document.querySelectorAll("[data-copy]")) {
	const label = button.querySelector("span");
	const before = label.textContent;
	button.addEventListener("click", async () => {
		const text = button.parentElement.querySelector("[data-text]");
		try {
			await navigator.clipboard.writeText(text.textContent);
			label.textContent = "Copied";
		} catch {
			getSelection().selectAllChildren(text);
			label.textContent = "Selected";
		}
		setTimeout(() => (label.textContent = before), 2000);
	});
}

// ---------- Lists ----------

// The open item of a list that scrolls by itself is in sight.
const pane = document.querySelector(".list-pane");
const current = pane?.querySelector(".pick-item.open");
if (current && pane.scrollHeight > pane.clientHeight) pane.scrollTop = current.offsetTop - (pane.clientHeight - current.offsetHeight) / 2;

// The bar appears by itself (coco.css). This counts, ticks and unticks without loading the page again, and lets a finger
// begin by holding an item; from then on a tap ticks instead of opening.
const chosen = document.querySelector("[data-chosen]");
if (chosen) {
	const items = [...document.querySelectorAll(".pick-item")];
	const boxOf = (item) => item.querySelector(".pick input");
	const ticked = () => new Set(items.map(boxOf).filter((box) => box.checked).map((box) => box.value)).size;
	const count = () => {
		chosen.querySelector("[data-count]").textContent = ticked() + " selected";
	};
	const tick = (on) => (e) => {
		e.preventDefault();
		for (const item of items) boxOf(item).checked = on;
		count();
	};
	/** Everything that stands for the same thing is ticked with it. */
	const follow = (item) => {
		const { value, checked } = boxOf(item);
		for (const box of items.map(boxOf)) if (box.value === value) box.checked = checked;
		count();
	};
	const toggle = (item) => {
		boxOf(item).checked = !boxOf(item).checked;
		follow(item);
	};
	chosen.querySelector("[data-all]").addEventListener("click", tick(true));
	chosen.querySelector("[data-clear]").addEventListener("click", tick(false));
	for (const item of items) {
		const link = item.querySelector(":scope > a");
		let timer = 0;
		let held = false;
		let finger = false;
		const letGo = () => clearTimeout(timer);
		boxOf(item).addEventListener("change", () => follow(item));
		link.addEventListener("pointerdown", (e) => {
			finger = e.pointerType !== "mouse";
			held = false;
			letGo();
			if (!finger) return;
			timer = setTimeout(() => {
				held = true;
				navigator.vibrate?.(15);
				toggle(item);
			}, 450);
		});
		for (const event of ["pointerup", "pointercancel", "pointerleave"]) link.addEventListener(event, letGo);
		link.addEventListener("contextmenu", (e) => finger && e.preventDefault());
		link.addEventListener("click", (e) => {
			if (held) e.preventDefault();
			else if (finger && ticked()) {
				e.preventDefault();
				toggle(item);
			}
			held = false;
		});
	}
	count();
}
`;
