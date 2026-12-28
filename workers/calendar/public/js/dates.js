// Dates on screen: a day is its day number (days since 1970-01-01), written in both calendars; the date picker and the
// reading of typed dates.
import { daysInMonth, fromDayNumber, monthName, parseIso, toDayNumber, toIso, wallText, weekday } from "../lib/calendar.js";
import { dialog, h, iconButton } from "./util.js";

export const WEEKDAYS = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
export const CALENDAR_NAMES = { gregorian: "Gregorian", jalali: "Shamsi" };
export const WEEK_STARTS = { monday: 0, saturday: 5, sunday: 6 };

export const greg = (n) => fromDayNumber("gregorian", n);
export const shamsi = (n) => fromDayNumber("jalali", n);
export const dayNumber = (iso) => toDayNumber("gregorian", parseIso(iso.slice(0, 10)));
export const isoOf = (n) => toIso(greg(n));
export const weekStartOf = (n, first) => n - ((weekday(n) - first + 7) % 7);

/** "24 December 2026" or "3 Dey 1405". */
export const dateText = (cal, n, year = true) => {
	const d = fromDayNumber(cal, n);
	return `${d.d} ${monthName(cal, d.m)}${year ? ` ${d.y}` : ""}`;
};
/** "Thu 24 December 2026 · 3 Dey 1405" */
export const bothDates = (n, first = "gregorian") => {
	const texts = [dateText("gregorian", n), dateText("jalali", n)];
	return `${WEEKDAYS[weekday(n)]} ${(first === "jalali" ? texts.reverse() : texts).join(" · ")}`;
};

/** When something from `from` to `to` (wall minutes) happens, as lines: both ends with their day when they differ. */
export function whenLines(from, to, allDay, first) {
	const day = (m) => Math.floor(m / 1440);
	const clock = (m) => wallText(m).slice(11);
	const [a, last] = [day(from), day(Math.max(from, to - 1))];
	if (a === last) return [bothDates(a, first), allDay ? "All day" : from === to ? clock(from) : `${clock(from)} – ${clock(to)}`];
	if (allDay) return [`${bothDates(a, first)} to`, bothDates(last, first)];
	// An end at 00:00 is written on the day it is 00:00 of, not on the last day the event takes.
	return [`${bothDates(a, first)}, ${clock(from)} to`, `${bothDates(day(to), first)}, ${clock(to)}`];
}

/** A span of days in one calendar: "December 2026", "Azar – Dey 1405", "21 – 27 December 2026". */
export function spanText(cal, from, to, days) {
	const a = fromDayNumber(cal, from);
	const b = fromDayNumber(cal, to);
	const year = a.y === b.y ? "" : ` ${a.y}`;
	if (!days) {
		if (a.y === b.y && a.m === b.m) return `${monthName(cal, a.m)} ${a.y}`;
		return `${monthName(cal, a.m)}${year} – ${monthName(cal, b.m)} ${b.y}`;
	}
	if (from === to) return dateText(cal, from);
	if (a.y === b.y && a.m === b.m) return `${a.d} – ${b.d} ${monthName(cal, a.m)} ${a.y}`;
	return `${a.d} ${monthName(cal, a.m)}${year} – ${b.d} ${monthName(cal, b.m)} ${b.y}`;
}

/** The same day of the month `by` months on in `cal`, or the month's last one. */
export function addMonths(n, by, cal = "gregorian") {
	const d = fromDayNumber(cal, n);
	const month = d.y * 12 + d.m - 1 + by;
	const y = Math.floor(month / 12);
	const m = month - y * 12 + 1;
	return toDayNumber(cal, { y, m, d: Math.min(d.d, daysInMonth(cal, y, m)) });
}

const plainDigits = (s) => s.replace(/[۰-۹٠-٩]/g, (c) => String(c.charCodeAt(0) & 0xf));

/** A typed date of `cal` ("1405/10/3", "3 Dey 1405", "۳ دی ۱۴۰۵", "24 Dec 2026") as a day number, or null. */
export function readDate(text, cal) {
	const s = plainDigits(text).trim().toLowerCase();
	let y, m, d;
	let parts = /^(\d{4})[-/. ](\d{1,2})[-/. ](\d{1,2})$/.exec(s);
	if (parts) [y, m, d] = parts.slice(1).map(Number);
	else {
		parts = /^(\d{1,2})\s+(\S+)\s+(\d{4})$/.exec(s);
		if (!parts) return null;
		[d, y] = [Number(parts[1]), Number(parts[3])];
		const word = parts[2];
		for (const lang of ["en", "fa"])
			for (let i = 1; i <= 12; i++) if (word.length >= 2 && monthName(cal, i, lang).toLowerCase().startsWith(word)) m ??= i;
	}
	if (!(y >= 1 && m >= 1 && m <= 12 && d >= 1 && d <= daysInMonth(cal, y, m))) return null;
	return toDayNumber(cal, { y, m, d });
}

/**
 * A month of `cal` as a grid of buttons, each with the day of that calendar large and of the other beside it. Returns the
 * element; `shown` is any day of the month.
 */
export function monthGrid({ cal, shown, selected, today, first, onpick }) {
	const date = fromDayNumber(cal, shown);
	const from = toDayNumber(cal, { y: date.y, m: date.m, d: 1 });
	const other = cal === "gregorian" ? "jalali" : "gregorian";
	const start = weekStartOf(from, first);
	const weeks = Math.ceil((from + daysInMonth(cal, date.y, date.m) - start) / 7);
	const cells = [];
	for (let i = 0; i < 7; i++) cells.push(h("span", { class: "wd" }, WEEKDAYS[(first + i) % 7].slice(0, 2)));
	for (let n = start; n < start + weeks * 7; n++) {
		const cls = ["day", fromDayNumber(cal, n).m !== date.m && "out", n === today && "today", n === selected && "sel"];
		cells.push(
			h(
				"button",
				{ type: "button", class: cls.filter(Boolean).join(" "), "aria-label": bothDates(n), onclick: () => onpick(n) },
				h("b", {}, String(fromDayNumber(cal, n).d)),
				h("small", {}, String(fromDayNumber(other, n).d)),
			),
		);
	}
	return h("div", { class: "grid" }, cells);
}

/** A month heading with arrows over a grid; `head` of the month in `cal`, the other calendar's months under it. */
export function monthPicker({ cal = "gregorian", value, today, first, onpick, yearSelect = false }) {
	const root = h("div", { class: "days" });
	let shown = value;
	let calendar = cal;
	const draw = () => {
		const d = fromDayNumber(calendar, shown);
		const from = toDayNumber(calendar, { y: d.y, m: d.m, d: 1 });
		const to = from + daysInMonth(calendar, d.y, d.m) - 1;
		const go = (by) => () => ((shown = addMonths(shown, by, calendar)), draw());
		const jump = (y, m) => {
			shown = toDayNumber(calendar, { y, m, d: Math.min(d.d, daysInMonth(calendar, y, m)) });
			draw();
		};
		const title = yearSelect
			? h(
					"span",
					{ class: "selects" },
					h(
						"select",
						{ class: "input", "aria-label": "Month", onchange: (e) => jump(d.y, Number(e.target.value)) },
						Array.from({ length: 12 }, (_, i) => h("option", { value: String(i + 1), selected: i + 1 === d.m }, monthName(calendar, i + 1))),
					),
					h("input", { class: "input", type: "number", "aria-label": "Year", value: String(d.y), min: "1", max: "9999", onchange: (e) => Number(e.target.value) >= 1 && jump(Number(e.target.value), d.m) }),
				)
			: h("b", {}, `${monthName(calendar, d.m)} ${d.y}`);
		root.replaceChildren(
			h("div", { class: "head" }, title, h("span", {}, iconButton("previous", "Previous month", go(-1)), iconButton("next", "Next month", go(1)))),
			h("div", { class: "muted" }, spanText(calendar === "gregorian" ? "jalali" : "gregorian", from, to)),
			monthGrid({ cal: calendar, shown, selected: value, today, first, onpick }),
		);
	};
	draw();
	root.use = (next) => ((calendar = next), draw());
	return root;
}

/** Picks a day in either calendar. */
export function pickDate(title, { value, today, first }, onpick) {
	let cal = "gregorian";
	const choose = (n) => {
		el.close();
		onpick(n);
	};
	const picker = monthPicker({ cal, value, today, first, onpick: choose, yearSelect: true });
	const tabs = Object.keys(CALENDAR_NAMES).map((c) =>
		h("button", { type: "button", "aria-pressed": String(c === cal), onclick: (e) => {
			for (const t of tabs) t.setAttribute("aria-pressed", String(t === e.currentTarget));
			picker.use(c);
		} }, CALENDAR_NAMES[c]),
	);
	const el = dialog(title, [h("div", { class: "segmented" }, tabs), picker]);
	return el;
}

/** A tappable row showing a date in both calendars. `get`/`set` hold the day number. */
export function dateField(label, { get, set, today, first }) {
	const button = h("button", { type: "button", class: "datefield", "aria-label": label });
	const draw = () => button.replaceChildren(h("b", {}, `${WEEKDAYS[weekday(get())]} ${dateText("gregorian", get())}`), h("small", {}, dateText("jalali", get())));
	button.addEventListener("click", () =>
		pickDate(label, { value: get(), today, first }, (n) => {
			set(n);
			draw();
		}),
	);
	draw();
	button.redraw = draw;
	return button;
}
