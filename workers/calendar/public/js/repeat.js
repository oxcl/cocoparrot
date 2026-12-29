// The "repeats" choice of the editor: the usual rules (also in Shamsi months and years) and a dialog for any other.
import { describeRule, formatRule, fromDayNumber, monthName, newRule, parseRule, rulePresets, weekday } from "../lib/calendar.js";
import { CALENDAR_NAMES, dateField, dayNumber, isoOf, WEEKDAYS } from "./dates.js";
import { dialog, field, h } from "./util.js";

/** A select of rules for an event starting at `start()`; `value()` is the rrule or null. */
export function repeatField(rrule, start, context) {
	let value = rrule;
	/** The preset the user chose here: it follows the start. A rule the event already had is the server's to move. */
	let preset = null;
	const select = h("select", { class: "input", "aria-label": "Repeats" });
	const draw = () => {
		const presets = rulePresets(start());
		if (preset) value = presets.find((p) => p.id === preset)?.rrule ?? value;
		const known = presets.find((p) => p.rrule === value);
		const options = [["", "Does not repeat"], ...presets.map((p) => [p.rrule, p.text])];
		if (value && !known) options.push([value, parseRule(value) ? describeRule(parseRule(value), start()) : value]);
		options.push(["custom", "Custom…"]);
		select.replaceChildren(...options.map(([v, text]) => h("option", { value: v, selected: v === (value ?? "") }, text)));
	};
	const choose = (next) => {
		value = next;
		preset = rulePresets(start()).find((p) => p.rrule === next)?.id ?? null;
		draw();
	};
	select.addEventListener("change", () => {
		if (select.value !== "custom") return choose(select.value || null);
		draw();
		custom(value, start(), context, choose);
	});
	draw();
	select.redraw = draw;
	select.rule = () => value;
	return select;
}

const number = (label, value) => h("input", { class: "input", type: "number", "aria-label": label, value: String(value), min: "1", max: "999" });
const options = (list, value) => list.map(([v, text]) => h("option", { value: v, selected: v === value }, text));

function custom(rrule, start, { today, first }, done) {
	const n = dayNumber(start);
	const known = rrule ? parseRule(rrule) : null;
	const rule = known ?? newRule("WEEKLY");
	const interval = number("Every", rule.interval);
	const freq = h("select", { class: "input", "aria-label": "Unit" }, options([["DAILY", "days"], ["WEEKLY", "weeks"], ["MONTHLY", "months"], ["YEARLY", "years"]], rule.freq));
	const cal = h("select", { class: "input", "aria-label": "Calendar" }, options(Object.entries(CALENDAR_NAMES), rule.calendar));
	const chosen = new Set(rule.freq === "WEEKLY" && rule.byDay.length ? rule.byDay.map((d) => d.day) : [weekday(n)]);
	const days = h(
		"div",
		{ class: "weekpick" },
		WEEKDAYS.map((name, day) =>
			h("button", { type: "button", "aria-pressed": String(chosen.has(day)), onclick: (e) => {
				chosen.has(day) ? chosen.delete(day) : chosen.add(day);
				e.currentTarget.setAttribute("aria-pressed", String(chosen.has(day)));
			} }, name),
		),
	);
	const monthly = h("select", { class: "input", "aria-label": "Which day" });
	const yearly = h("span", {});
	const calRow = field("Counted in", cal);

	const ends = rule.count !== null ? "count" : rule.until ? "until" : "never";
	const how = h("select", { class: "input", "aria-label": "Ends" }, options([["never", "Never"], ["until", "On a date"], ["count", "After a number of times"]], ends));
	let until = rule.until ? dayNumber(rule.until) : n + 90;
	const untilField = dateField("Last day", { get: () => until, set: (v) => (until = v), today, first });
	const count = number("Times", rule.count ?? 10);

	const draw = () => {
		const f = freq.value;
		const date = fromDayNumber(cal.value, n);
		const nth = Math.ceil(date.d / 7);
		const name = WEEKDAYS[weekday(n)];
		days.hidden = f !== "WEEKLY";
		calRow.hidden = f !== "MONTHLY" && f !== "YEARLY";
		monthly.hidden = f !== "MONTHLY";
		yearly.hidden = f !== "YEARLY";
		const was = monthly.value || (rule.byMonthDay[0] === -1 ? "last" : rule.byDay[0]?.n === -1 ? "lastweekday" : rule.byDay[0]?.n ? "weekday" : "day");
		const choices = [["day", `On day ${date.d}`], ...(nth < 5 ? [["weekday", `On the ${["1st", "2nd", "3rd", "4th"][nth - 1]} ${name}`]] : []), ["lastweekday", `On the last ${name}`], ["last", "On the last day"]];
		monthly.replaceChildren(...options(choices, was));
		yearly.textContent = `On ${date.d} ${monthName(cal.value, date.m)}`;
		untilField.hidden = how.value !== "until";
		count.hidden = how.value !== "count";
	};
	freq.addEventListener("change", draw);
	cal.addEventListener("change", draw);
	how.addEventListener("change", draw);
	draw();

	const build = () => {
		const f = freq.value;
		const solar = f === "MONTHLY" || f === "YEARLY" ? cal.value : "gregorian";
		const date = fromDayNumber(solar, n);
		// A day some months don't have falls back to the month's last one.
		const shortest = f === "YEARLY" ? fromDayNumber(solar, n).d : solar === "jalali" ? 29 : 28;
		const parts = { interval: Math.max(1, Math.round(Number(interval.value) || 1)), calendar: solar };
		if (f === "WEEKLY") parts.byDay = [...chosen].sort().map((day) => ({ day, n: 0 }));
		if (f === "MONTHLY") {
			if (monthly.value === "day") Object.assign(parts, { byMonthDay: [date.d], skip: date.d > shortest ? "backward" : "omit" });
			else if (monthly.value === "last") parts.byMonthDay = [-1];
			else parts.byDay = [{ day: weekday(n), n: monthly.value === "weekday" ? Math.ceil(date.d / 7) : -1 }];
		}
		if (f === "YEARLY") Object.assign(parts, { byMonth: [date.m], byMonthDay: [date.d], skip: date.d >= 29 ? "backward" : "omit" });
		if (how.value === "count") parts.count = Math.max(1, Math.round(Number(count.value) || 1));
		if (how.value === "until") parts.until = isoOf(until);
		return formatRule(newRule(f, parts));
	};

	const el = dialog(
		"Repeats",
		[
			h("div", { class: "line" }, h("span", {}, "Every"), interval, freq),
			calRow,
			days,
			monthly,
			yearly,
			field("Ends", how),
			untilField,
			count,
		],
		{ actions: [h("button", { type: "button", class: "btn primary", onclick: () => (done(build()), el.close()) }, "Done")] },
	);
}
