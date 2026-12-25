// Alerts: their text and the rows that edit them (docs/calendar/API.md "Alert").
import { h, iconButton } from "./util.js";

export const STYLES = { notification: "Notification", nag: "Nag until answered", alarm: "Alarm" };
/** What a reminder has when nothing else is chosen. */
export const REMINDER_ALERTS = [{ before: 0, style: "nag", snoozeMin: 10, nagEveryMin: 10, nagMax: 6 }];
export const ALARM_NOTE = "Alerts ring on your phones, not in this browser. An alarm rings full screen until it is dismissed.";

const UNITS = [["weeks", 10080], ["days", 1440], ["hours", 60], ["minutes", 1]];
const unitOf = (minutes) => UNITS.find(([, size]) => minutes && minutes % size === 0) ?? UNITS[3];
const two = (n) => String(n).padStart(2, "0");
/** For all-day events `before` counts from the first day's midnight: so many days before, at a time of day. */
const dayAndTime = (before) => {
	const days = Math.ceil(before / 1440);
	return { days, minutes: days * 1440 - before };
};

export function alertText(a, allDay) {
	let text;
	if (allDay) {
		const { days, minutes } = dayAndTime(a.before);
		const day = days === 0 ? "On the day" : days === 1 ? "The day before" : `${days} days before`;
		text = `${day} at ${two(Math.floor(minutes / 60))}:${two(minutes % 60)}`;
	} else if (a.before === 0) text = "At the time";
	else {
		const [unit, size] = unitOf(Math.abs(a.before));
		const n = Math.abs(a.before) / size;
		text = `${n} ${n === 1 ? unit.slice(0, -1) : unit} ${a.before > 0 ? "before" : "after"}`;
	}
	return `${text} · ${STYLES[a.style]}`;
}

const number = (label, value, min, max, onchange) =>
	h("input", { class: "input", type: "number", "aria-label": label, value: String(value), min: String(min), max: String(max), onchange: (e) => onchange(Math.min(max, Math.max(min, Math.round(Number(e.target.value) || 0)))) });
const select = (label, options, value, onchange) =>
	h("select", { class: "input", "aria-label": label, onchange: (e) => onchange(e.target.value) }, options.map(([v, text]) => h("option", { value: v, selected: v === value }, text)));

/** Rows to edit `alerts`; `value()` is what they say now, `onchange` hears of every change. */
export function alertsEditor(alerts, allDay, onchange = () => {}) {
	const list = alerts.map((a) => ({ ...a }));
	const root = h("div", { class: "alerts" });
	const draw = () => {
		root.replaceChildren(
			...list.map((a, i) => {
				const set = (changes) => (Object.assign(a, changes), onchange(value()), draw());
				let when;
				if (allDay) {
					const { days, minutes } = dayAndTime(a.before);
					when = [
						number("Days before", days, 0, 28, (d) => set({ before: d * 1440 - minutes })),
						h("span", {}, "days before at"),
						h("input", { class: "input", type: "time", "aria-label": "At", value: `${two(Math.floor(minutes / 60))}:${two(minutes % 60)}`, onchange: (e) => {
							const [hh, mm] = e.target.value.split(":").map(Number);
							if (e.target.value) set({ before: days * 1440 - (hh * 60 + mm) });
						} }),
					];
				} else {
					const [unit, size] = unitOf(a.before);
					const n = a.before / size;
					when = [
						number("How long before", n, unit === "minutes" ? -1440 : 0, Math.floor(40320 / size), (v) => set({ before: v * size })),
						select("Unit", UNITS.map(([u]) => [u, u]).reverse(), unit, (u) => set({ before: Math.min(40320, n * UNITS.find(([name]) => name === u)[1]) })),
						h("span", {}, "before"),
					];
				}
				return h(
					"div",
					{ class: "alert" },
					h("div", { class: "line" }, when, select("Style", Object.entries(STYLES), a.style, (style) => set({ style })), iconButton("close", "Remove this alert", () => (list.splice(i, 1), onchange(value()), draw()))),
					h(
						"div",
						{ class: "line muted" },
						h("label", {}, "Snooze ", number("Snooze minutes", a.snoozeMin, 1, 240, (snoozeMin) => set({ snoozeMin })), " min"),
						a.style === "notification"
							? ""
							: [
									h("label", {}, "Again every ", number("Ring again every, minutes", a.nagEveryMin, 1, 240, (nagEveryMin) => set({ nagEveryMin })), " min"),
									h("label", {}, "at most ", number("Ring again at most", a.nagMax, 0, 50, (nagMax) => set({ nagMax })), " more times"),
								],
					),
				);
			}),
			list.length < 10
				? h("button", { type: "button", class: "btn", onclick: () => (list.push({ before: allDay ? -540 : 10, style: "notification", snoozeMin: 10, nagEveryMin: 10, nagMax: 6 }), onchange(value()), draw()) }, "Add alert")
				: "",
		);
	};
	const value = () => list.map((a) => ({ ...a }));
	draw();
	root.value = value;
	return root;
}
