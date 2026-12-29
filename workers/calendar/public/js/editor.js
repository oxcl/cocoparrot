// Making, changing and deleting events: the editor, and the question what a change to a repeating one is about.
import { isTimeZone, wallMinutes, wallText } from "../lib/calendar.js";
import { ALARM_NOTE, alertsEditor, alertText, REMINDER_ALERTS } from "./alerts.js";
import { dateField, isoOf } from "./dates.js";
import { repeatField } from "./repeat.js";
import { api, ask, confirm, dialog, field, h, run } from "./util.js";

export const COLORS = ["#d93025", "#e8710a", "#f2b705", "#0b8043", "#039be5", "#3f51b5", "#8e24aa", "#d9467a", "#616161"];

const isRepeating = (e) => !!e.rrule || !!(e.seriesId && e.originalStart);

function askScope(title, withThis) {
	const choices = [
		...(withThis ? [["This event", "this"]] : []),
		["This and the following", "following"],
		["All events", "all"],
	];
	return ask(title, "This event repeats.", choices.map(([label, value]) => [label, value]));
}

/** Which occurrence, as the query of PUT and DELETE. */
const where = (e, scope) => `?scope=${scope}&occurrence=${encodeURIComponent(e.originalStart ?? e.occurrenceStart)}`;

/** Saves the changed `fields` of an own event, asking what they are about when it repeats. False: the user gave up. */
export async function saveEvent(app, e, fields) {
	let path = `/events/${e.id}`;
	if (isRepeating(e)) {
		// One occurrence stays in its series' calendar and doesn't repeat by itself.
		const scope = await askScope("Change which events?", !("rrule" in fields || "calendarId" in fields));
		if (!scope) return false;
		path += where(e, scope);
	}
	await api(path, "PUT", fields);
	await app.load();
	return true;
}

/** Marks a reminder, or one occurrence of it, as done or not. */
export async function setDone(app, e, done) {
	await api(`/events/${e.id}${isRepeating(e) ? where(e, "this") : ""}`, "PUT", { doneAt: done ? Date.now() : null });
	await app.load();
}

export async function removeEvent(app, e) {
	let path = `/events/${e.id}`;
	if (isRepeating(e)) {
		const scope = await askScope("Delete which events?", true);
		if (!scope) return false;
		path += where(e, scope);
	} else if (!(await confirm(`Delete ${e.title || "this event"}?`, "Delete"))) return false;
	await api(path, "DELETE");
	await app.load();
	return true;
}

/** The editor for a new event or reminder (`draft`: { first, minutes?, allDay? }) or for the own event `e`. */
export async function openEditor(app, e, draft = {}) {
	const { settings, today } = app;
	const context = { today, first: app.firstDay };
	// A replaced occurrence has no rule of its own: the series has it.
	const series = e?.seriesId && e.originalStart ? await api(`/events/${e.seriesId}`) : e;
	const own = app.calendars.filter((c) => c.kind === "own");

	const startMinutes = draft.minutes ?? 9 * 60;
	const first = draft.first ?? app.anchor;
	const before = e
		? { title: e.title, allDay: e.allDay, start: e.start, end: e.end, timeZone: e.timeZone, rrule: series.rrule, calendarId: e.calendarId, location: e.location, url: e.url, notes: e.notes, color: e.color, alerts: e.alerts, busy: e.busy }
		: {
				title: "",
				allDay: !!draft.allDay,
				start: draft.allDay ? isoOf(first) : wallText(first * 1440 + startMinutes),
				end: draft.allDay ? isoOf(first + 1) : wallText(first * 1440 + startMinutes + 60),
				timeZone: settings.timeZone,
				rrule: null,
				calendarId: own.find((c) => c.isDefault).id,
				location: "",
				url: "",
				notes: "",
				color: null,
				alerts: null,
				busy: true,
			};

	let kind = e?.kind ?? "event";
	let allDay = before.allDay;
	// Wall minutes of both ends; for all-day events the end is the midnight after the last day.
	let from = wallMinutes(before.start);
	let to = wallMinutes(before.end);
	const startString = () => (allDay ? isoOf(Math.floor(from / 1440)) : wallText(from));
	const endString = () => (kind === "reminder" ? startString() : allDay ? isoOf(Math.floor(to / 1440)) : wallText(to));
	const clock = (m) => wallText(m).slice(11);

	const title = h("input", { class: "input title", value: before.title, placeholder: "Add title", "aria-label": "Title", maxLength: 500 });
	const allDayBox = h("input", { type: "checkbox", checked: allDay });
	const startDate = dateField("Starts", { get: () => Math.floor(from / 1440), set: (n) => setStart(n * 1440 + (from % 1440)), ...context });
	const endDate = dateField("Ends", {
		get: () => Math.floor(to / 1440) - (allDay ? 1 : 0),
		set: (n) => setEnd(allDay ? (n + 1) * 1440 : n * 1440 + (to % 1440)),
		...context,
	});
	const startName = h("span", {});
	const startTime = h("input", { class: "input", type: "time", "aria-label": "Start time", onchange: (ev) => ev.target.value && setStart(Math.floor(from / 1440) * 1440 + minutesOf(ev.target.value)) });
	const endTime = h("input", { class: "input", type: "time", "aria-label": "End time", onchange: (ev) => ev.target.value && setEnd(Math.floor(to / 1440) * 1440 + minutesOf(ev.target.value)) });
	const minutesOf = (value) => Number(value.slice(0, 2)) * 60 + Number(value.slice(3, 5));
	const zone = h("input", { class: "input", value: before.timeZone, "aria-label": "Time zone", list: "zones" });
	const repeat = repeatField(before.rrule, startString, context);

	const times = () => {
		startTime.value = clock(from);
		endTime.value = clock(to);
		startTime.hidden = endTime.hidden = zoneRow.hidden = allDay;
		allDayRow.hidden = endRow.hidden = placeRow.hidden = busyRow.hidden = kind === "reminder";
		startName.textContent = kind === "reminder" ? "When" : "Starts";
		startDate.redraw();
		endDate.redraw();
	};
	// The end follows the start, so the length stays.
	const setStart = (next) => {
		to += next - from;
		from = next;
		times();
		repeat.redraw();
	};
	const setEnd = (next) => {
		to = Math.max(next, allDay ? (Math.floor(from / 1440) + 1) * 1440 : from);
		times();
	};
	allDayBox.addEventListener("change", () => {
		allDay = allDayBox.checked;
		const day = Math.floor(from / 1440);
		const last = Math.floor(Math.max(from, to - 1) / 1440);
		from = day * 1440 + (allDay ? 0 : 9 * 60);
		to = allDay ? (last + 1) * 1440 : from + 60;
		times();
		repeat.redraw();
		drawAlerts(alerts === null ? null : []);
	});

	const calendar = h("select", { class: "input", "aria-label": "Calendar", onchange: () => drawAlerts(alerts) }, own.map((c) => h("option", { value: c.id, selected: c.id === before.calendarId }, c.name)));
	const location = h("input", { class: "input", value: before.location, maxLength: 1000 });
	const url = h("input", { class: "input", value: before.url, type: "url", maxLength: 2000 });
	const notes = h("textarea", { class: "input", rows: 4, maxLength: 20000 }, before.notes);
	let color = before.color;
	const swatches = h(
		"div",
		{ class: "swatches" },
		[null, ...COLORS].map((c) =>
			h("button", { type: "button", "aria-pressed": String(c === color), vars: c ? { "--c": c } : {}, "aria-label": c ? `Colour ${c}` : "Calendar's colour", onclick: (ev) => {
				color = c;
				for (const b of swatches.children) b.setAttribute("aria-pressed", String(b === ev.currentTarget));
			} }, c ? "" : "Auto"),
		),
	);
	const busy = h("input", { type: "checkbox", checked: before.busy });

	// null = the calendar's alerts.
	let alerts = before.alerts;
	const alertsBox = h("div", {});
	const drawAlerts = (next) => {
		alerts = next;
		const c = own.find((x) => x.id === calendar.value);
		const usual = allDay ? c.allDayAlerts : c.alerts;
		if (kind === "reminder") return alertsBox.replaceChildren(alertsEditor(alerts, false, (value) => (alerts = value)), h("div", { class: "muted small" }, ALARM_NOTE));
		const box = h("input", { type: "checkbox", checked: alerts === null, onchange: (ev) => drawAlerts(ev.target.checked ? null : usual) });
		alertsBox.replaceChildren(
			h("label", { class: "check" }, box, "Use the calendar's alerts"),
			alerts === null ? h("div", { class: "muted" }, usual.length ? usual.map((a) => h("div", {}, alertText(a, allDay))) : "The calendar has none") : alertsEditor(alerts, allDay, (value) => (alerts = value)),
			h("div", { class: "muted small" }, ALARM_NOTE),
		);
	};
	const zoneRow = field("Time zone", zone);
	const allDayRow = h("label", { class: "check" }, allDayBox, "All day");
	const endRow = h("div", { class: "when" }, h("span", {}, "Ends"), endDate, endTime);
	const placeRow = field("Place", location);
	const busyRow = h("label", { class: "check" }, busy, "Shows me as busy");
	// Which of the two it is, is chosen when it is made.
	const kinds = [["event", "Event"], ["reminder", "Reminder"]].map(([value, label]) =>
		h("button", { type: "button", "aria-pressed": String(value === kind), onclick: () => {
			if (kind === value) return;
			kind = value;
			for (const [i, b] of kinds.entries()) b.setAttribute("aria-pressed", String((i === 1) === (kind === "reminder")));
			if (allDay) allDayBox.click();
			drawAlerts(kind === "reminder" ? REMINDER_ALERTS : null);
			times();
		} }, label),
	);
	drawAlerts(alerts);
	times();

	const read = () => ({
		...(e ? {} : { kind }),
		title: title.value.trim(),
		allDay,
		start: startString(),
		end: endString(),
		timeZone: allDay ? before.timeZone : zone.value.trim(),
		rrule: repeat.rule(),
		calendarId: calendar.value,
		location: location.value.trim(),
		url: url.value.trim(),
		notes: notes.value.trim(),
		color,
		alerts,
		busy: busy.checked,
	});

	const save = () =>
		run(async () => {
			const next = read();
			if (!isTimeZone(next.timeZone)) throw new Error("Unknown time zone");
			if (!e) {
				await api("/events", "POST", next);
				await app.load();
			} else {
				const changed = Object.fromEntries(Object.entries(next).filter(([k, v]) => JSON.stringify(v) !== JSON.stringify(before[k])));
				// Times only mean something together with what they are times of.
				if (["allDay", "start", "end", "timeZone"].some((k) => k in changed)) Object.assign(changed, { allDay: next.allDay, start: next.start, end: next.end, timeZone: next.timeZone });
				if (Object.keys(changed).length && !(await saveEvent(app, e, changed))) return;
			}
			el.close();
		});

	const el = dialog(
		// A new one says which it is in the choice below.
		e ? `Edit ${e.kind}` : "New",
		h(
			"form",
			{ class: "stack", onsubmit: (ev) => (ev.preventDefault(), save()) },
			e ? "" : h("div", { class: "segmented" }, kinds),
			title,
			allDayRow,
			h("div", { class: "when" }, startName, startDate, startTime),
			endRow,
			zoneRow,
			field("Repeats", repeat),
			field("Calendar", calendar),
			placeRow,
			field("Link", url),
			field("Notes", notes),
			h("div", { class: "field" }, h("span", {}, "Colour"), swatches),
			busyRow,
			h("h3", {}, "Alerts"),
			alertsBox,
			// Enter in a field saves.
			h("button", { hidden: true }),
		),
		{ cls: "sheet", actions: [h("button", { type: "button", class: "btn primary", onclick: save }, "Save")] },
	);
	title.focus();
}
