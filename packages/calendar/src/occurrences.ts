// An event's occurrences as moments: the rule's dates (recurrence.ts) with the event's wall-clock time in its zone, minus
// `exdates`, with the rows that replace one. docs/calendar/API.md "Event" and "Repeating"; twin: Occurrences.kt.
import { fromDayNumber, toIso } from "./dates";
import { dayOf, expand, formatRule, localRule, parseRule, type Rule } from "./recurrence";
import { epochToZoned, wallMinutes, wallText, zonedToEpoch } from "./zones";

/** The part of an event that says when it is. All-day: dates, `end` exclusive. Else "YYYY-MM-DDTHH:MM" in `timeZone`. */
export interface EventTime {
	start: string;
	end: string;
	allDay: boolean;
	timeZone: string;
}

export interface RepeatingEvent extends EventTime {
	rrule: string | null;
	exdates: string[];
}

/** A row that replaces the occurrence that started at `originalStart` (in the series' form and zone). */
export interface ReplacingEvent extends EventTime {
	originalStart: string | null;
}

export interface EventOccurrence<R> {
	/** Which occurrence it is: its start in the series' form and zone, also when `replacing` moved it. */
	start: string;
	/** When it really is, epoch ms. */
	startAt: number;
	endAt: number;
	/** The row that takes its place. */
	replacing: R | null;
}

const DAY = 86_400_000;
const isoDay = (day: number) => toIso(fromDayNumber("gregorian", day));

/** When an event (its first occurrence) is, epoch ms. All-day events go from midnight to midnight in `allDayZone`. */
export function eventTimes(event: EventTime, allDayZone: string): { startAt: number; endAt: number } {
	if (event.allDay) return { startAt: zonedToEpoch(event.start.slice(0, 10), allDayZone), endAt: zonedToEpoch(event.end.slice(0, 10), allDayZone) };
	const startAt = zonedToEpoch(event.start, event.timeZone);
	// A start that daylight saving skipped has moved: the end moves with it, so the length stays.
	if (epochToZoned(startAt, event.timeZone) !== event.start) return { startAt, endAt: startAt + (wallMinutes(event.end) - wallMinutes(event.start)) * 60_000 };
	return { startAt, endAt: zonedToEpoch(event.end, event.timeZone) };
}

/** An event's rule ready for `expand`; null when it doesn't repeat (or its rule can't be read: then only the first counts). */
function ruleOf(event: RepeatingEvent): Rule | null {
	const rule = event.rrule ? parseRule(event.rrule) : null;
	return rule && localRule(rule, event.allDay ? null : event.timeZone);
}

/** The key of the occurrence on `day`. */
const keyOn = (event: EventTime, day: number) => (event.allDay ? isoDay(day) : isoDay(day) + event.start.slice(10));

/**
 * The occurrences that touch [from, to) (epoch ms, Infinity allowed), sorted, at most `limit`. `allDayZone` is where the
 * midnights of all-day events are: the phone's or the user's zone. Every row of `replacing` in the window is given, unless
 * its occurrence is in `exdates`.
 */
export function occurrences<R extends ReplacingEvent>(
	event: RepeatingEvent,
	replacing: R[],
	from: number,
	to: number,
	allDayZone: string,
	limit = 5000,
): EventOccurrence<R>[] {
	const out: EventOccurrence<R>[] = [];
	const add = (start: string, time: EventTime, row: R | null) => {
		const { startAt, endAt } = eventTimes(time, allDayZone);
		if (startAt < to && (endAt > from || startAt >= from)) out.push({ start, startAt, endAt, replacing: row });
	};
	const key = (start: string) => (event.allDay ? start.slice(0, 10) : start);
	const gone = new Set(event.exdates.map(key));
	for (const row of replacing) {
		if (row.originalStart === null || gone.has(key(row.originalStart))) continue;
		add(key(row.originalStart), row, row);
	}
	const wanted = limit + out.length;
	for (const row of replacing) if (row.originalStart !== null) gone.add(key(row.originalStart));

	const first = dayOf(event.start);
	const length = wallMinutes(event.end) - wallMinutes(event.start);
	const rule = ruleOf(event);
	// A day more on both sides covers every zone's distance from UTC.
	const fromDay = Math.floor(from / DAY) - Math.ceil(length / 1440) - 1;
	const toDay = Math.floor(to / DAY) + 2;
	for (const day of rule ? expand(rule, event.start, fromDay, toDay) : [first]) {
		const start = keyOn(event, day);
		if (gone.has(start)) continue;
		const end = wallMinutes(start) + length;
		add(start, { ...event, start, end: event.allDay ? isoDay(end / 1440) : wallText(end) }, null);
		if (out.length >= wanted) break;
	}
	return out.sort((a, b) => a.startAt - b.startAt || (a.start < b.start ? -1 : 1)).slice(0, limit);
}

/** Does the series have an occurrence that starts at `start` (in its own form)? `exdates` are not looked at. */
export function isOccurrence(event: RepeatingEvent, start: string): boolean {
	if (start.length !== (event.allDay ? 10 : 16) || start.slice(10) !== event.start.slice(10)) return false;
	const day = dayOf(start);
	const rule = ruleOf(event);
	return rule ? !expand(rule, event.start, day, day + 1).next().done : day === dayOf(event.start);
}

/**
 * "This and the following": the rule that ends the series before the occurrence that starts at `start`, and the rule of
 * the new series that starts there. Null when there is no such occurrence, or it is the first (that is the whole series).
 */
export function splitRule(event: RepeatingEvent, start: string): { before: string; after: string } | null {
	const rule = ruleOf(event);
	if (!rule || !isOccurrence(event, start)) return null;
	const day = dayOf(start);
	let previous: number | null = null;
	let count = 0;
	for (const d of expand(rule, event.start, -Infinity, day)) {
		previous = d;
		count++;
	}
	if (previous === null) return null;
	// What the rule left to its first day has to be said: the new series may start on another (28 February for the 29th).
	const first = fromDayNumber(rule.calendar, dayOf(event.start));
	const after = { ...rule, count: rule.count === null ? null : rule.count - count };
	if (!rule.byDay.length && !rule.byMonthDay.length && (rule.freq === "MONTHLY" || rule.freq === "YEARLY")) {
		after.byMonthDay = [first.d];
		if (rule.freq === "YEARLY" && !rule.byMonth.length) after.byMonth = [first.m];
	}
	return { before: formatRule({ ...rule, count: null, until: keyOn(event, previous) }), after: formatRule(after) };
}
