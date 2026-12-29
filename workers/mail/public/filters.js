// The filters of a search: the chips under the search field and what they open. Their rules, dates and calendars are the
// suite's own (shared/, generated from the packages).
import { convert, daysInMonth, formatDate, monthName, parseIso } from "./calendar.js";
import { DATE_PRESETS, dateLabel, filterParams, hasFilters, NO_FILTERS, readFilters, today, wireQuery } from "./shared/search-filters.js";
import { senderEmail, senderName } from "./people.js";
import { accountById, st } from "./state.js";

const { h, icon } = coco;

export const TZ = Intl.DateTimeFormat().resolvedOptions().timeZone;

let filters = { ...NO_FILTERS };
let account = null; // the id of the only mailbox to search, or null
let changed = () => {};

/** `run` is called whenever the person changed a filter. */
export const onFilters = (run) => (changed = run);
export const filtering = () => hasFilters(filters) || account !== null;
export function clearFilters() {
	filters = { ...NO_FILTERS };
	account = null;
}
/** The typed words and the chips as the server reads them. */
export const wire = (typed) => ({ typed, query: wireQuery(typed, filters, today(TZ)), container: account === null ? null : String(account) });

function set(change) {
	filters = { ...filters, ...change };
	changed();
}
function setAccount(id) {
	account = id;
	changed();
}

// ---------- the chips ----------

function chip(id, label, on, press, clear) {
	const x = on ? h("button", { type: "button", class: "x", "data-chip": `${id}-x`, "aria-label": `Remove filter: ${label}`, title: "Remove filter", onclick: clear }, icon("close")) : null;
	return h("span", { class: on ? "chip on" : "chip" }, h("button", { type: "button", "data-chip": id, "aria-pressed": clear === press ? String(on) : null, "aria-haspopup": clear === press ? null : "dialog", onclick: press }, label), x);
}
const toggle = (id, label, on, change) => {
	const press = () => set(change);
	return chip(id, label, on, press, press);
};

export function filterChips() {
	const row = h(
		"div",
		{ class: "chips", role: "group", "aria-label": "Filters" },
		chip("date", dateLabel(filters), !!filters.date, pickDate, () => set({ date: "", from: "", until: "" })),
		chip("with", filters.with || "Contact", !!filters.with, pickContact, () => set({ with: "" })),
		toggle("sent", "Sent", filters.is === "sent", { is: filters.is === "sent" ? "" : "sent" }),
		toggle("received", "Received", filters.is === "received", { is: filters.is === "received" ? "" : "received" }),
		toggle("unread", "Unread", filters.unread, { unread: !filters.unread }),
		st.accounts.length > 1 ? chip("account", accountById(account)?.email ?? "Account", account !== null, pickAccount, () => setAccount(null)) : null,
	);
	// The search field keeps the focus (and a phone its keyboard) while a chip is tapped.
	row.addEventListener("pointerdown", (e) => e.pointerType === "mouse" && e.preventDefault());
	return row;
}

// ---------- what they open ----------

const picker = (title, ...body) => coco.modal({ title, body: h("div", {}, body), cls: "picker" });
/** Choices as [label, chosen, run]; a tap closes the window they are in. */
const options = (choices) =>
	h("div", { class: "options" }, choices.map(([label, chosen, run]) =>
		h("button", { type: "button", class: "nav-item", "aria-current": chosen ? "true" : null, onclick: (e) => (e.currentTarget.closest("dialog").close(), run()) }, h("span", { dir: "auto" }, label))));
/** A form that closes its window and hands on what was filled in. */
const form = (run, ...fields) =>
	h("form", { class: "stack", onsubmit: (e) => {
		e.preventDefault();
		const values = new URLSearchParams(new FormData(e.currentTarget));
		e.currentTarget.closest("dialog").close();
		run(values);
	} }, fields, h("button", { class: "btn primary" }, "Show"));

/** The chosen day in the other calendar, under the inputs `read` (from the form's elements) takes it from. */
const otherDay = (cal, read) => {
	const out = h("output", { class: "other-day" });
	const other = cal === "gregorian" ? "jalali" : "gregorian";
	out.paint = () => {
		const date = read(out.form.elements);
		out.value = date ? formatDate(other, convert(date, cal, other)) : "";
	};
	return out;
};
const paintDays = (form) => form.querySelectorAll("output").forEach((o) => o.paint());

const gregorianDay = (label, name) =>
	h("label", { class: "field" }, h("span", {}, label), h("input", { class: "input", type: "date", name, value: filters[name] }), otherDay("gregorian", (f) => parseIso(f[name].value)));

function jalaliDay(label, prefix, value) {
	const at = value ? convert(parseIso(value), "gregorian", "jalali") : null;
	const year = convert(today(TZ), "gregorian", "jalali").y;
	const select = (part, unit, values, text = String) =>
		h("select", { class: "input", name: prefix + part, "aria-label": `${label}: ${unit}` }, h("option", { value: "" }, unit), values.map((v) => h("option", { value: v, selected: v === at?.[part] }, text(v))));
	const range = (n, from, step = 1) => Array.from({ length: n }, (_, i) => from + i * step);
	return h(
		"fieldset",
		{ class: "shamsi" },
		h("legend", {}, label),
		select("d", "Day", range(31, 1)),
		select("m", "Month", range(12, 1), (m) => monthName("jalali", m)),
		select("y", "Year", range(20, year, -1)),
		otherDay("jalali", (f) => {
			const [y, m, d] = ["y", "m", "d"].map((part) => Number(f[prefix + part].value));
			return y && m && d ? { y, m, d: Math.min(d, daysInMonth("jalali", y, m)) } : null;
		}),
	);
}

function pickDate() {
	const custom = (values) => {
		const { date, from, until } = readFilters(new URLSearchParams({ ...filterParams(filters), ...Object.fromEntries(values), date: "custom" }));
		set({ date, from, until });
	};
	const range = (title, open, ...fields) => h("details", { class: "custom", name: "filter-range", open }, h("summary", {}, title), form(custom, fields));
	const d = picker(
		"Date",
		options([["", "Any time"], ...DATE_PRESETS].map(([date, label]) => [label, filters.date === date, () => set({ date, from: "", until: "" })])),
		range("Custom range (Gregorian)", filters.date === "custom", gregorianDay("From", "from"), gregorianDay("Until", "until")),
		range("Custom range (Shamsi)", false, h("input", { type: "hidden", name: "cal", value: "jalali" }), jalaliDay("From", "s", filters.from), jalaliDay("Until", "e", filters.until)),
	);
	for (const f of d.querySelectorAll("form")) {
		f.addEventListener("input", () => paintDays(f));
		paintDays(f);
	}
}

function pickContact() {
	const people = new Map(); // the senders in the list, by address
	for (const m of st.rows) {
		const address = senderEmail(m.from_addr);
		if (address && !people.has(address)) people.set(address, senderName(m.from_addr));
	}
	picker(
		"Contact",
		form(
			(values) => set({ with: values.get("with").trim() }),
			h("label", { class: "field" }, h("span", {}, "Name or address"), h("input", { class: "input", name: "with", value: filters.with, dir: "auto", autocomplete: "off", required: true })),
		),
		options([...people].slice(0, 8).map(([address, name]) => [name, filters.with === address, () => set({ with: address })])),
	);
}

const pickAccount = () => picker("Account", options([["All accounts", account === null, () => setAccount(null)], ...st.accounts.map((a) => [a.email, account === a.id, () => setAccount(a.id)])]));
