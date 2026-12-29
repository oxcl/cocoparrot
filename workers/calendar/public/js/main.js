// The web app: what is shown (view, day, search), loading it, the frame around the views and the keyboard.
import { epochToZoned, wallText, wallMinutes } from "../lib/calendar.js";
import { addMonths, dayNumber, greg, isoOf, monthGrid, spanText, weekStartOf, WEEK_STARTS } from "./dates.js";
import { openEditor, saveEvent } from "./editor.js";
import { openConverter, openImport, openSettings } from "./panels.js";
import { openPopover } from "./popover.js";
import { api, h, icon, iconButton, run } from "./util.js";
import { occurrence, renderAgenda, renderMonth, renderTime, HOUR } from "./views.js";

const VIEWS = { month: "Month", week: "Week", day: "Day", agenda: "Agenda" };
const VIEW_ICONS = { month: "calendar", week: "week", day: "day", agenda: "agenda" };
const AGENDA_DAYS = 60;
/** A search looks this far back, and on to the server's longest range. */
const SEARCH_BACK = 100;
const SEARCH_DAYS = 400;
const narrow = matchMedia("(max-width: 719.9px)");

const [hashView, hashDay] = location.hash.slice(1).split("/");
const app = {
	user: document.getElementById("app").dataset.user,
	view: VIEWS[hashView] ? hashView : narrow.matches ? "month" : "week",
	anchor: 0,
	today: 0,
	/** A day of the month the small calendar shows. */
	mini: 0,
	q: "",
	settings: null,
	calendars: [],
	events: [],
	get firstDay() {
		return WEEK_STARTS[this.settings.weekStart];
	},
};

// ---------- What is shown ----------

/** The days a view covers: [first, number of days]. */
function range() {
	if (app.q) return [app.today - SEARCH_BACK, SEARCH_DAYS];
	if (app.view === "day") return [app.anchor, 1];
	if (app.view === "week") return [weekStartOf(app.anchor, app.firstDay), 7];
	if (app.view === "agenda") return [app.anchor, AGENDA_DAYS];
	const g = greg(app.anchor);
	const start = weekStartOf(app.anchor - g.d + 1, app.firstDay);
	const end = addMonths(app.anchor - g.d + 1, 1);
	return [start, Math.ceil((end - start) / 7) * 7];
}

let loads = 0;
async function load() {
	const mine = ++loads;
	if (!app.settings) await readSettings();
	const [{ calendars }, settings] = await Promise.all([api("/calendars"), api("/settings")]);
	app.settings = settings;
	app.today = todayIn(settings.timeZone);
	const [from, days] = range();
	const query = new URLSearchParams({ from: isoOf(from), to: isoOf(from + days - 1), ...(app.q ? { q: app.q } : {}) });
	const { events } = await api(`/events?${query}`);
	// A later load has the newer answer.
	if (mine !== loads) return;
	app.calendars = calendars;
	const byId = new Map(calendars.map((c) => [c.id, c]));
	app.events = events.map((e) => occurrence(e, byId.get(e.calendarId), settings.timeZone));
	draw();
}

async function readSettings() {
	app.settings = await api("/settings");
	app.today = todayIn(app.settings.timeZone);
	app.anchor = /^\d{4}-\d\d-\d\d$/.test(hashDay ?? "") ? dayNumber(hashDay) : app.today;
	app.mini = app.anchor;
}

const todayIn = (timeZone) => Math.floor(wallMinutes(epochToZoned(Date.now(), timeZone)) / 1440);

function go(view, day = app.anchor) {
	app.view = view;
	app.anchor = app.mini = day;
	app.q = search.value = "";
	history.replaceState(null, "", `#${view}/${isoOf(day)}`);
	draw();
	run(load);
}

/** The next or previous month, week, day or stretch of the agenda. */
function step(by) {
	const day = app.view === "month" ? addMonths(app.anchor, by) : app.anchor + by * { week: 7, day: 1, agenda: AGENDA_DAYS }[app.view];
	go(app.view, day);
}

// ---------- The frame ----------

const search = h("input", { class: "input", type: "search", placeholder: "Search events", "aria-label": "Search events" });
const title = h("div", { class: "period" });
const viewButtons = (content) => Object.keys(VIEWS).map((v) => h("button", { type: "button", "data-view": v, "aria-label": VIEWS[v], title: VIEWS[v], onclick: () => go(v) }, content(v)));
const side = h("div", { class: "drawn" });
const main = h("main", { class: "view" });
// Not before the first load: the editor needs the calendars.
const newEvent = (draft) => app.calendars.length && run(() => openEditor(app, null, draft));
const views = h("div", { class: "segmented views" }, viewButtons((v) => VIEWS[v]));
const tabs = h("nav", { class: "tabbar", "aria-label": "Views" }, viewButtons((v) => icon(VIEW_ICONS[v])));
tabs.children[1].after(h("button", { type: "button", class: "go", "aria-label": "New event", title: "New event", onclick: () => newEvent() }, icon("plus")));

let typing;
search.addEventListener("input", () => {
	clearTimeout(typing);
	typing = setTimeout(() => {
		app.q = search.value.trim();
		run(load);
	}, 300);
});

const brand = () => h("span", { class: "brand" }, icon("calendar"), "Coco Calendar");
document.getElementById("app").append(
	h("aside", { class: "side" }, brand(), h("button", { type: "button", class: "btn primary", onclick: () => newEvent() }, icon("plus"), "New event"), side),
	h(
		"div",
		{ class: "main" },
		h(
			"header",
			{ class: "topbar" },
			h("details", { class: "nav-toggle" }, h("summary", { class: "icon-btn", "aria-label": "Calendars" }, icon("menu"))),
			h("button", { type: "button", class: "btn to-today", onclick: () => go(app.view, app.today) }, "Today"),
			h("div", { class: "arrows" }, iconButton("previous", "Previous", () => step(-1)), iconButton("next", "Next", () => step(1))),
			title,
			h("label", { class: "search" }, icon("search"), search),
			views,
			h("button", { type: "button", class: "btn primary top-action", onclick: () => newEvent() }, icon("plus"), "New event"),
		),
		main,
		tabs,
	),
	h("datalist", { id: "zones" }, Intl.supportedValuesOf("timeZone").map((z) => h("option", { value: z }))),
);

function drawTitle() {
	const [from, days] = range();
	let texts;
	if (app.q) texts = ["Search results"];
	else if (app.view === "month") {
		const g = greg(app.anchor);
		const first = app.anchor - g.d + 1;
		const last = addMonths(first, 1) - 1;
		texts = [spanText("gregorian", first, last), spanText("jalali", first, last)];
	} else texts = [spanText("gregorian", from, from + days - 1, true), spanText("jalali", from, from + days - 1, true)];
	title.replaceChildren(h("b", {}, texts[0]), h("small", {}, texts[1] ?? ""));
}

const tool = (name, text, onclick) => h("button", { type: "button", class: "nav-item", onclick }, icon(name), h("span", {}, text));

function drawSide() {
	const toggle = (c) =>
		h(
			"div",
			{ class: "cal", vars: { "--c": c.color } },
			h(
				"label",
				{},
				h("input", { type: "checkbox", checked: c.visible, onchange: (e) => run(async () => (await api(`/calendars/${c.id}`, "PUT", { visible: e.target.checked }), load())) }),
				h("span", {}, c.name),
			),
			c.error ? h("div", { class: "error" }, c.error) : "",
		);
	const group = (name, calendars) => (calendars.length ? [h("h3", {}, name), calendars.map(toggle)] : []);
	const accounts = [...new Set(app.calendars.filter((c) => c.kind === "external").map((c) => c.accountEmail))];
	const shown = greg(app.mini);
	const first = app.mini - shown.d + 1;
	const move = (by) => () => ((app.mini = addMonths(app.mini, by)), drawSide());
	const top = side.parentElement.scrollTop;
	side.replaceChildren(
		...[
			h(
				"div",
				{ class: "days" },
				h("div", { class: "head" }, h("b", {}, spanText("gregorian", first, first)), h("span", { "data-keep-nav": true }, iconButton("previous", "Previous month", move(-1)), iconButton("next", "Next month", move(1)))),
				h("div", { class: "muted small" }, spanText("jalali", first, addMonths(first, 1) - 1)),
				monthGrid({ cal: "gregorian", shown: app.mini, selected: app.anchor, today: app.today, first: app.firstDay, onpick: (n) => go(app.view === "month" ? "day" : app.view, n) }),
			),
			...group("My calendars", app.calendars.filter((c) => c.kind === "own")),
			...group("Birthdays", app.calendars.filter((c) => c.kind === "birthdays")),
			...group("Pills", app.calendars.filter((c) => c.kind === "pills")),
			...accounts.flatMap((email) => group(email, app.calendars.filter((c) => c.kind === "external" && c.accountEmail === email))),
			h(
				"div",
				{ class: "nav-group tools" },
				tool("upload", "Import .ics", () => openImport(app)),
				tool("swap", "Date converter", () => openConverter(app)),
				tool("retry", "Refresh calendars", () => run(async () => (await api("/refresh", "POST", {}), load()))),
				tool("settings", "Settings", () => openSettings(app)),
			),
		].flat(Infinity),
	);
	side.parentElement.scrollTop = top;
}

/** The view and day that were drawn last, to keep the hours where they were scrolled to. */
let drawn = "";
function draw() {
	if (!app.settings) return;
	const [from, days] = range();
	drawTitle();
	drawSide();
	for (const b of views.children) b.setAttribute("aria-pressed", String(b.dataset.view === app.view));
	for (const tab of tabs.children) tab.toggleAttribute("aria-current", tab.dataset.view === app.view);
	const key = `${app.q}/${app.view}/${app.anchor}`;
	const scroll = (main.querySelector(".timegrid") ?? main).scrollTop;
	const sideways = main.querySelector(".timegrid")?.scrollLeft ?? 0;
	let view;
	if (app.q) view = renderAgenda(app, from, days, "Nothing found");
	else if (app.view === "month") view = renderMonth(app, from, days / 7);
	else if (app.view === "agenda") view = renderAgenda(app, from, days, `Nothing in the next ${AGENDA_DAYS} days`);
	else view = renderTime(app, from, days);
	main.replaceChildren(view);
	const grid = main.querySelector(".timegrid");
	if (key === drawn) {
		(grid ?? main).scrollTop = scroll;
		if (grid) grid.scrollLeft = sideways;
	} else if (grid) {
		grid.scrollTop = 7 * HOUR - 10;
		// Narrow screens scroll the week sideways: start with the chosen day in sight.
		const col = grid.querySelectorAll(".col")[app.anchor - from];
		if (col) grid.scrollLeft = col.offsetLeft - col.parentElement.firstElementChild.offsetWidth;
	} else main.scrollTop = 0;
	drawn = key;
}

Object.assign(app, {
	load,
	draw,
	go,
	create: newEvent,
	open: (e, anchor) => run(() => openPopover(app, e, anchor)),
	/** A click on a month's cell: narrow screens list the day below, wide ones make an event there. */
	pickCell(n) {
		if (!narrow.matches) return newEvent({ first: n });
		// A greyed day is another month's grid, whose events are not loaded.
		if (greg(n).m !== greg(app.anchor).m) return go("month", n);
		app.anchor = n;
		draw();
	},
	/** After a drag: move the start and the end of an own event by so many minutes. */
	move: (e, startShift, endShift) =>
		run(async () => {
			const shifted = (value, by) => wallText(wallMinutes(value) + by);
			const fields = { allDay: false, start: shifted(e.start, startShift), end: shifted(e.end, endShift), timeZone: e.timeZone };
			if (!(await saveEvent(app, e, fields))) draw();
		}).then(() => load()),
});

// ---------- Keyboard, files, staying current ----------

addEventListener("keydown", (e) => {
	if (e.ctrlKey || e.metaKey || e.altKey || document.querySelector("dialog[open]")) return;
	if (e.key === "Escape") {
		if (document.activeElement === search || app.q) {
			search.value = app.q = "";
			search.blur();
			run(load);
		}
		return;
	}
	if (e.target.closest("input, textarea, select")) return;
	const actions = {
		t: () => go(app.view, app.today),
		m: () => go("month"),
		w: () => go("week"),
		d: () => go("day"),
		a: () => go("agenda"),
		n: () => newEvent(),
		ArrowLeft: () => step(-1),
		ArrowRight: () => step(1),
		"/": () => search.focus(),
	};
	if (actions[e.key]) {
		e.preventDefault();
		actions[e.key]();
	}
});

const hasFiles = (e) => [...(e.dataTransfer?.types ?? [])].includes("Files");
addEventListener("dragover", (e) => hasFiles(e) && e.preventDefault());
addEventListener("drop", (e) => {
	if (!hasFiles(e)) return;
	e.preventDefault();
	for (const d of document.querySelectorAll("dialog[open]")) d.close();
	openImport(app, e.dataTransfer.files[0]);
});

/** Changes from phones and providers show up without a reload, but never under the user's hands. */
const stayCurrent = () => !document.hidden && !document.querySelector("dialog[open], .dragging") && run(load);
document.addEventListener("visibilitychange", stayCurrent);
setInterval(stayCurrent, 60_000);
narrow.addEventListener("change", draw);

run(load);
