// Month, week, day and agenda. `app` is main.js's state and actions; events are the ones `occurrence` made.
import { epochToZoned, fromDayNumber, monthName, wallMinutes, weekday } from "../lib/calendar.js";
import { bothDates, greg, shamsi, WEEKDAYS } from "./dates.js";
import { h } from "./util.js";

export const HOUR = 48;
const SNAP = 15;

export const timeText = (minutes) => `${String(Math.floor(minutes / 60) % 24).padStart(2, "0")}:${String(minutes % 60).padStart(2, "0")}`;

/** An item of GET /events with where it is on screen: days (`first`…`last`) and wall minutes in the user's zone. */
export function occurrence(item, calendar, timeZone) {
	const from = wallMinutes(item.allDay ? item.start : epochToZoned(item.startAt, timeZone));
	const to = wallMinutes(item.allDay ? item.end : epochToZoned(item.endAt, timeZone));
	const first = Math.floor(from / 1440);
	return {
		...item,
		calendar,
		from,
		to,
		first,
		last: Math.floor(Math.max(from, to - 1) / 1440),
		// Across the top of the days rather than at an hour.
		long: item.allDay || to - from >= 1440,
		shade: item.color ?? calendar?.color ?? "#d93025",
		editable: calendar?.kind === "own",
	};
}

export const titleOf = (e) => e.title || "(No title)";
/** With whether it is done, for a reminder. */
const labelOf = (e) => (e.kind === "reminder" ? `${e.doneAt === null ? "○" : "✓"} ${titleOf(e)}` : titleOf(e));

/** "turns 30", from a birthday's own calendar. */
export function ageText(e) {
	if (!e.person?.year) return "";
	const years = fromDayNumber(e.person.calendar, e.first).y - e.person.year;
	if (years < 1) return "";
	return e.person.kind === "birthday" ? `turns ${years}` : `${years} years`;
}

/** "10:00 – 11:00" of the part on day `n`, or "All day". */
export function hoursOn(e, n) {
	if (e.allDay) return "All day";
	const from = n === e.first ? timeText(e.from % 1440) : "00:00";
	if (e.to === e.from) return from;
	const to = n === e.last ? timeText(e.to % 1440) : "24:00";
	// An end at midnight is the end of this day, not its start.
	return `${from} – ${to === "00:00" && e.to > e.from ? "24:00" : to}`;
}

const classes = (e, ...more) => ["ev", e.status === "tentative" && "tentative", e.response === "declined" && "declined", e.response === "needs-action" && "unanswered", e.doneAt !== null && "done", ...more].filter(Boolean).join(" ");

/** A button for an event; a click opens its popover. */
function chip(app, e, cls, ...children) {
	return h("button", { type: "button", class: classes(e, cls), vars: { "--c": e.shade }, onclick: (ev) => (ev.stopPropagation(), app.open(e, ev.currentTarget)) }, children);
}

/** Puts the events of a row of days into lanes: each gets the first lane that is free for its days. */
function lanes(events, start, days) {
	const busy = [];
	return events
		.filter((e) => e.last >= start && e.first < start + days)
		.sort((a, b) => a.first - b.first || b.last - b.first - (a.last - a.first) || a.from - b.from)
		.map((e) => {
			const from = Math.max(e.first, start) - start;
			const to = Math.min(e.last, start + days - 1) - start;
			let lane = busy.findIndex((until) => until < from);
			if (lane < 0) lane = busy.length;
			busy[lane] = to;
			return { e, from, span: to - from + 1, lane };
		});
}

function bar(app, start, { e, from, span, lane }) {
	const solid = e.long || e.first !== e.last;
	const before = e.first < start;
	const el = chip(
		app,
		e,
		[solid ? "bar" : "timed", before && "before", e.last >= start + 7 && "after"].filter(Boolean).join(" "),
		solid ? "" : h("span", { class: "mark" }),
		solid ? "" : h("time", {}, timeText(e.from % 1440)),
		h("span", {}, labelOf(e), ageText(e) ? ` · ${ageText(e)}` : ""),
	);
	el.style.gridColumn = `${from + 1} / span ${span}`;
	el.style.gridRow = String(lane + 2);
	return el;
}

/** The day's numbers: the Gregorian day large, the Shamsi one beside it, with month names where a month starts. */
function dayNumbers(n, firstShown) {
	const g = greg(n);
	const j = shamsi(n);
	return [
		h("b", {}, String(g.d), g.d === 1 || n === firstShown ? h("i", {}, ` ${monthName("gregorian", g.m).slice(0, 3)}`) : ""),
		h("small", {}, String(j.d), j.d === 1 || n === firstShown ? ` ${monthName("jalali", j.m)}` : ""),
	];
}

export function renderMonth(app, start, weeks) {
	const month = greg(app.anchor).m;
	const head = h(
		"div",
		{ class: "weekdays" },
		Array.from({ length: 7 }, (_, i) => h("span", {}, WEEKDAYS[weekday(start + i)])),
	);
	const rows = Array.from({ length: weeks }, (_, w) => {
		const from = start + w * 7;
		const days = Array.from({ length: 7 }, (_, i) => {
			const n = from + i;
			const cls = ["cell", greg(n).m !== month && "out", n === app.today && "today", n === app.anchor && "sel"];
			const el = h(
				"div",
				{ class: cls.filter(Boolean).join(" "), onclick: () => app.pickCell(n) },
				h("button", { type: "button", class: "num", "aria-label": bothDates(n), onclick: (ev) => (ev.stopPropagation(), app.go("day", n)) }, dayNumbers(n, start)),
				// Narrow screens show dots in the cells and the chosen day's events under the grid.
				h("span", { class: "dots" }, app.events.filter((e) => e.first <= n && e.last >= n).slice(0, 4).map((e) => h("i", { vars: { "--c": e.shade } }))),
			);
			el.style.gridColumn = `${i + 1} / ${i + 2}`;
			return el;
		});
		return h("div", { class: "week" }, days, lanes(app.events, from, 7).map((s) => bar(app, from, s)));
	});
	return h("div", { class: "month" }, h("div", { class: "weeks" }, head, rows), dayList(app, app.anchor));
}

const dayName = (app, n) => (n === app.today ? `Today · ${bothDates(n)}` : bothDates(n));

/** The events of one day in a block, with everything on them. */
function dayList(app, n) {
	const events = app.events.filter((e) => e.first <= n && e.last >= n).sort((a, b) => b.long - a.long || a.from - b.from);
	return h("section", { class: "block picked" }, h("div", { class: "block-name" }, dayName(app, n)), events.length ? events.map((e) => card(app, e, n)) : h("p", { class: "muted" }, "Nothing on this day"));
}

function card(app, e, n) {
	return chip(
		app,
		e,
		"row",
		h("time", {}, hoursOn(e, n)),
		h(
			"span",
			{},
			h("b", {}, labelOf(e), ageText(e) ? ` · ${ageText(e)}` : ""),
			e.location ? h("small", {}, e.location) : "",
			h("small", {}, e.calendar?.name ?? ""),
		),
	);
}

export function renderAgenda(app, from, days, empty) {
	const out = [];
	for (let n = from; n < from + days; n++) {
		const events = app.events.filter((e) => (e.first <= n && e.last >= n && (n === from || e.first === n || e.long))).sort((a, b) => b.long - a.long || a.from - b.from);
		if (!events.length) continue;
		out.push(
			h(
				"section",
				{ class: "block" },
				h("button", { type: "button", class: "block-name", onclick: () => app.go("day", n) }, dayName(app, n)),
				events.map((e) => card(app, e, n)),
			),
		);
	}
	return h("div", { class: "agenda" }, out.length ? out : h("div", { class: "empty" }, h("p", {}, empty)));
}

/** Side by side: events that overlap share the width in columns. */
function columns(parts) {
	parts.sort((a, b) => a.from - b.from || b.to - a.to);
	let group = [];
	let ends = [];
	let until = -1;
	const close = () => {
		for (const p of group) p.of = ends.length;
		group = [];
		ends = [];
	};
	for (const p of parts) {
		if (p.from >= until) close();
		// A very short event still takes the room of its box.
		const to = Math.max(p.to, p.from + 24);
		let col = ends.findIndex((end) => end <= p.from);
		if (col < 0) col = ends.length;
		ends[col] = to;
		p.col = col;
		group.push(p);
		until = Math.max(until, to);
	}
	close();
	return parts;
}

export function renderTime(app, start, days) {
	const list = Array.from({ length: days }, (_, i) => start + i);
	const top = h(
		"div",
		{ class: "tg-head" },
		h("span", { class: "gutter" }),
		list.map((n) =>
			h("button", { type: "button", class: n === app.today ? "today" : "", "aria-label": bothDates(n), onclick: () => app.go("day", n) }, h("span", {}, WEEKDAYS[weekday(n)]), dayNumbers(n, start)),
		),
	);
	const allDay = h(
		"div",
		{ class: "tg-allday" },
		h("span", { class: "gutter" }, "All day"),
		list.map((n, i) => {
			const el = h("div", { class: "slot", onclick: () => app.create({ first: n, allDay: true }) });
			el.style.gridColumn = `${i + 2} / ${i + 3}`;
			return el;
		}),
		lanes(app.events.filter((e) => e.long), start, days).map((s) => {
			const el = bar(app, start, s);
			el.style.gridColumn = `${s.from + 2} / span ${s.span}`;
			el.style.gridRow = String(s.lane + 1);
			return el;
		}),
	);
	const hours = h("div", { class: "gutter hours" }, Array.from({ length: 24 }, (_, i) => h("span", {}, i ? timeText(i * 60) : "")));
	// A day with events side by side gets a wider column, so that their titles stay readable.
	const widths = [];
	let weight = 0;
	const cols = list.map((n) => {
		const parts = app.events
			.filter((e) => !e.long && e.first <= n && e.last >= n)
			.map((e) => ({ e, from: Math.max(e.from - n * 1440, 0), to: Math.min(e.to - n * 1440, 1440) }));
		const col = h("div", { class: n === app.today ? "col today" : "col" });
		col.addEventListener("click", (ev) => {
			if (ev.target !== col) return;
			const minutes = Math.min(1380, Math.floor((ev.offsetY / HOUR) * 2) * 30);
			app.create({ first: n, minutes });
		});
		const placed = columns(parts);
		const share = 1 + 0.55 * (Math.max(1, ...placed.map((p) => p.of)) - 1);
		widths.push(`minmax(0, ${share}fr)`);
		weight += share;
		for (const p of placed) {
			const el = chip(app, p.e, "slab", h("b", {}, labelOf(p.e)), h("time", {}, hoursOn(p.e, n)), p.e.location ? h("span", {}, p.e.location) : "");
			el.style.top = `${(p.from / 60) * HOUR}px`;
			el.style.height = `${(Math.max(p.to - p.from, 24) / 60) * HOUR - 2}px`;
			el.style.left = `${(p.col / p.of) * 100}%`;
			el.style.width = `calc(${100 / p.of}% - 3px)`;
			// Short ones have no room for more than one line.
			if (p.to - p.from < 45) el.classList.add("short");
			if (p.e.editable) draggable(app, el, p, n);
			col.append(el);
		}
		if (n === app.today) {
			const now = wallMinutes(epochToZoned(Date.now(), app.settings.timeZone)) - n * 1440;
			const line = h("div", { class: "now" });
			line.style.top = `${(now / 60) * HOUR}px`;
			col.append(line);
		}
		return col;
	});
	const grid = h("div", { class: "tg-body" }, hours, cols);
	const root = h("div", { class: "timegrid", vars: { "--columns": widths.join(" "), "--weight": String(weight) } }, h("div", { class: "tg-inner" }, h("div", { class: "tg-top" }, top, allDay), grid));
	return root;
}

/** Dragging an own event moves it (also to another day); dragging its lower edge changes when it ends. */
function draggable(app, el, part, day) {
	const handle = h("span", { class: "resize" });
	// Only the part that ends here can be resized, and a reminder has no length.
	if (part.e.last === day && part.e.kind !== "reminder") el.append(handle);
	el.addEventListener("pointerdown", (down) => {
		// A finger scrolls; moving an event takes a mouse or a pen.
		if (down.button !== 0 || down.pointerType === "touch") return;
		const resize = down.target === handle;
		// The days' columns differ in width, so a day is the column under the pointer.
		const own = el.parentElement;
		const cols = [...own.parentElement.querySelectorAll(".col")];
		const top = el.offsetTop;
		const height = el.offsetHeight;
		let minutes = 0;
		let days = 0;
		let moved = false;
		const move = (ev) => {
			const dx = ev.clientX - down.clientX;
			const dy = ev.clientY - down.clientY;
			if (!moved && Math.hypot(dx, dy) < 5) return;
			moved = true;
			minutes = Math.round((dy / HOUR) * (60 / SNAP)) * SNAP;
			el.classList.add("dragging");
			if (resize) {
				minutes = Math.max(minutes, SNAP - (part.e.to - part.e.from));
				el.style.height = `${Math.max(12, height + (minutes / 60) * HOUR)}px`;
			} else {
				const under = cols.findIndex((col) => ev.clientX < col.getBoundingClientRect().right);
				const target = under < 0 ? cols.length - 1 : under;
				days = target - cols.indexOf(own);
				el.style.top = `${top + (minutes / 60) * HOUR}px`;
				el.style.transform = `translateX(${cols[target].offsetLeft - own.offsetLeft}px)`;
			}
		};
		const up = () => {
			removeEventListener("pointermove", move);
			removeEventListener("pointerup", up);
			removeEventListener("pointercancel", up);
			if (!moved) return;
			// The click that follows a drag must not open the event.
			el.addEventListener("click", (ev) => ev.stopImmediatePropagation(), { capture: true, once: true });
			const shift = days * 1440 + minutes;
			if (!shift) return app.draw();
			app.move(part.e, resize ? 0 : shift, resize ? minutes : shift);
		};
		addEventListener("pointermove", move);
		addEventListener("pointerup", up);
		addEventListener("pointercancel", up);
	});
}
