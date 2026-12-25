// The frame of the page, built once: sidebar, top bar, the list beside what it opens, and the pages (settings).
import { can, isOwner, st } from "./state.js";

const { h, icon } = coco;

export const iconButton = (name, label, attrs = {}, filled = false) => {
	const svg = icon(name);
	if (filled) svg.classList.add("filled");
	return h("button", { type: "button", class: "icon-btn", "aria-label": label, title: label, ...attrs }, svg);
};
export const spinner = (text) => h("div", { class: "empty", role: "status" }, h("span", { class: "spin" }), h("p", {}, text ?? "Loading…"));
const brand = () => h("a", { class: "brand", href: "/" }, icon("mail"), "Coco Mail");
/** Nothing here, or it didn't load: a line of text and what can be done about it. */
export const emptyState = (text, ...more) => h("div", { class: "empty" }, h("p", {}, text), ...more);
/** Nothing left to do: the one place the parrot has. */
export const allDone = (text) => h("div", { class: "empty" }, h("h2", {}, "All done"), h("p", {}, text), h("img", { class: "parrot", src: "/parrot.svg", alt: "", width: 220, height: 180 }));
export const errorLine = (text) => h("p", { class: "error wrap", role: "alert" }, text);

/** The parts that are drawn again and again. */
export const ui = {};

const phone = () => matchMedia("(max-width:719.9px)").matches;

export function buildShell({ onSettings, onSignOut, onBack, onView }) {
	ui.banner = h("div", { id: "banner" });
	ui.nav = h("nav", { id: "nav", class: "stack", "aria-label": "Mailboxes" });
	ui.compose = h("button", { type: "button", class: "btn primary", hidden: true }, icon("edit"), "Compose");
	ui.topCompose = h("button", { type: "button", class: "btn primary top-action", hidden: true }, icon("edit"), "Compose");
	// A phone's tabs: two views, writing in the middle, sent mail and the folders (the sidebar).
	const tab = (name, label, attrs) => h("button", { type: "button", "aria-label": label, title: label, ...attrs }, icon(name));
	const view = (id, name, label) => tab(name, label, { "data-view": id, onclick: () => onView(id) });
	ui.tabCompose = tab("edit", "Compose", { class: "go" });
	ui.tabs = h("nav", { class: "tabbar", "aria-label": "Mail" }, view("inbox", "inbox", "Inbox"), view("STARRED", "star", "Starred"), ui.tabCompose, view("SENT", "send", "Sent"), tab("folder", "Folders", { "data-view": "folders", onclick: () => (ui.drawer.open = true) }));
	ui.find = h("button", { type: "button", class: "icon-btn find", "aria-label": "Search", title: "Search", onclick: () => { ui.top.classList.add("searching"); ui.q.focus(); } }, icon("search"));
	ui.live = h("p", { class: "muted small live", role: "status" });
	ui.drawer = h("details", { class: "nav-toggle" }, h("summary", { class: "icon-btn", "aria-label": "Menu", title: "Menu" }, icon("menu")));
	ui.search = h(
		"form",
		{ class: "search", role: "search", autocomplete: "off" },
		icon("search"),
		(ui.q = h("input", { class: "input", type: "search", name: "q", placeholder: "Search all mail", "aria-label": "Search all mail", enterkeyhint: "search", dir: "auto", title: "Try from:amazon is:unread" })),
	);
	ui.account = h("summary", { class: "icon-btn", "aria-label": `Account: ${st.me.name}`, title: `Account: ${st.me.name}` }, icon("more"));
	const menuItem = (name, label, onclick) => h("button", { type: "button", class: "nav-item", onclick }, icon(name), h("span", {}, label));
	const menu = h("details", { class: "menu" });
	const run = (fn) => () => {
		menu.open = false;
		fn();
	};
	menu.append(ui.account, h("div", {}, h("p", {}, "Signed in as ", h("b", {}, st.me.name)), menuItem("settings", "Settings", run(onSettings)), menuItem("signout", "Sign out", run(onSignOut))));

	ui.listHead = h("div", { class: "list-head" });
	ui.rows = h("div", { class: "rows" });
	ui.selbar = h("div", { class: "selbar", role: "toolbar", "aria-label": "Selected messages", hidden: true });
	ui.scroller = h("div", { class: "scroller" }, ui.listHead, ui.rows);
	ui.detail = h("section", { class: "pane detail", "aria-label": "Message" });
	ui.panes = h("main", { class: "panes", "data-open": "list" }, h("section", { class: "pane list", "aria-label": "Messages" }, ui.scroller, ui.selbar, ui.tabs), ui.detail);
	ui.page = h("main", { class: "page", hidden: true });

	const settingsItem = h("button", { type: "button", class: "nav-item", onclick: onSettings }, icon("settings"), h("span", {}, "Settings"));
	ui.settingsItem = settingsItem;
	const side = h("aside", { class: "side" }, brand(), ui.compose, ui.nav, h("div", { class: "nav-group" }, settingsItem), ui.live);
	const main = h("div", { class: "main" }, (ui.top = h("header", { class: "topbar" }, ui.drawer, brand(), ui.search, ui.topCompose, ui.find, menu)), ui.banner, ui.panes, ui.page);
	const gripSide = h("div", { class: "grip", "data-size": "side", "aria-hidden": "true" });
	const gripList = h("div", { class: "grip", "data-size": "list", "aria-hidden": "true" });
	ui.shell = h("div", { class: "shell" }, side, main, gripSide, gripList);
	document.getElementById("app").replaceChildren(ui.shell);
	wireGrips([gripSide, gripList]);

	// On a phone what was opened covers the list, and the browser's Back returns to it. A reload shows the list, so the
	// entry it was loaded on no longer stands for something open.
	if (history.state?.covered) history.replaceState(null, "");
	addEventListener("popstate", () => {
		if (ui.panes.dataset.open === "detail" || !ui.page.hidden) onBack();
	});
}

const remember = () => {
	if (phone() && !history.state?.covered) history.pushState({ covered: true }, "");
};
export function closeDrawer() {
	ui.drawer.open = false;
}
export function showList() {
	ui.page.hidden = true;
	ui.panes.hidden = false;
	ui.panes.dataset.open = "list";
	ui.settingsItem.removeAttribute("aria-current");
}
export function showDetail() {
	showList();
	ui.panes.dataset.open = "detail";
	remember();
}
export function showPage() {
	closeDrawer();
	ui.panes.hidden = true;
	ui.page.hidden = false;
	ui.settingsItem.setAttribute("aria-current", "page");
	remember();
}
/** Back to the list; the history entry that covering it made goes too. */
export function goBack(then) {
	if (history.state?.covered) history.back(); // popstate does the rest
	else then();
}

/** Drag the edges of the sidebar and of the list to resize them (wide screens). The sizes are remembered. */
function wireGrips(grips) {
	const SIZES = { side: ["sw", 200, 420], list: ["lw", 280, 700] };
	const place = () => {
		const box = ui.shell.getBoundingClientRect();
		for (const grip of grips) {
			const edge = grip.dataset.size === "side" ? ui.shell.firstElementChild : ui.panes.firstElementChild;
			const r = edge.getBoundingClientRect();
			grip.hidden = !r.width || (grip.dataset.size === "side" ? matchMedia("(max-width:1079.9px)") : matchMedia("(max-width:719.9px)")).matches;
			Object.assign(grip.style, { left: `${r.right - box.left - 4}px`, top: `${r.top - box.top}px`, height: `${r.height}px` });
		}
	};
	const size = (name, px) => {
		const [key, min, max] = SIZES[name];
		if (px !== undefined) localStorage[key] = Math.min(Math.max(px, min), max);
		if (localStorage[key]) ui.shell.style.setProperty(`--${name}`, `${Math.min(Math.max(+localStorage[key], min), max)}px`);
		place();
	};
	for (const grip of grips) {
		grip.onpointerdown = (e) => {
			const name = grip.dataset.size;
			const column = name === "side" ? ui.shell.firstElementChild : ui.panes.firstElementChild;
			const from = e.clientX, was = column.getBoundingClientRect().width;
			grip.setPointerCapture(e.pointerId);
			grip.classList.add("drag");
			grip.onpointermove = (m) => size(name, was + m.clientX - from);
			grip.onpointerup = grip.onpointercancel = () => {
				grip.classList.remove("drag");
				grip.onpointermove = null;
			};
		};
	}
	for (const name in SIZES) size(name);
	new ResizeObserver(place).observe(ui.shell);
	new ResizeObserver(place).observe(ui.panes);
}

/** The banner: accounts that need attention and the server's notices. */
export function renderBanner(onReconnect) {
	const bad = st.accounts.filter((a) => a.status !== "ok");
	ui.banner.replaceChildren(
		...bad.map((a) =>
			h(
				"div",
				{ class: "notice" },
				icon("alert"),
				h("span", {}, `${a.email} needs attention: ${a.status === "needs_reconnect" ? "sign-in expired or revoked." : a.status}`),
				can("connect") ? h("button", { type: "button", class: "btn", onclick: () => onReconnect(a) }, "Reconnect") : null,
			),
		),
		...st.notices.map((n) => h("div", { class: "notice" }, icon("alert"), h("span", {}, n.message))),
	);
}
