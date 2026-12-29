// What the REST API and the web app do with calendars and events (docs/calendar/API.md): one function per action. The
// phones do the same on their own copy and sync the rows.
import { dayOf, formatRule, fromDayNumber, isOccurrence, occurrences, parseRule, splitRule, toDayNumber, wallMinutes, wallText, weekday, zonedToEpoch } from "@coco/calendar";
import { normalize } from "@coco/items";
import { HttpError, now, type AppEnv } from "./lib";
import { isDate, isStart, parseAlerts, parseCalendar, parseEvent, parseRrule, type Alert, type Calendar, type CalendarInput, type Event, type EventAlerts } from "./model";
import { calendarRow, calendarRows, calendarTombstone, Changes, eventAlertsByKey, eventRow, eventRows, eventRowsById, toCalendar, toEvent, type EventRow } from "./store";

/** What a change or deletion of a repeating event is about. */
export const SCOPES = ["this", "following", "all"] as const;
export type Scope = (typeof SCOPES)[number];
export interface Where {
	scope?: Scope;
	/** The start of the occurrence, in the form and zone of the series. */
	occurrence?: string;
}

type Input = Record<string, unknown>;

// ---------- Calendars ----------

/** The user's calendars, in their order. */
export const listCalendars = async (env: AppEnv, userId: number): Promise<Calendar[]> => (await calendarRows(env, userId)).map(toCalendar);

async function calendarOf(env: AppEnv, userId: number, id: string): Promise<{ calendar: Calendar; all: Calendar[] }> {
	const all = await listCalendars(env, userId);
	const calendar = all.find((c) => c.id === id);
	if (!calendar) throw new HttpError(404, "No such calendar");
	return { calendar, all };
}

/** A new own calendar: { name, color, alerts?, allDayAlerts?, isDefault? }. */
export async function createCalendar(env: AppEnv, userId: number, input: Input): Promise<Calendar> {
	const all = await listCalendars(env, userId);
	const position = Math.max(-1, ...all.map((c) => c.position)) + 1;
	return saveCalendar(env, userId, parseCalendar({ position, ...input, kind: "own", id: crypto.randomUUID(), updatedAt: now(), deleted: false }) as CalendarInput, "own");
}

/** Changes the given fields of a calendar; of one that isn't ours only visible, color, name, alerts and allDayAlerts. */
export async function updateCalendar(env: AppEnv, userId: number, id: string, input: Input): Promise<Calendar> {
	const { calendar } = await calendarOf(env, userId, id);
	const next = parseCalendar({ ...calendar, ...input, kind: calendar.kind, id, updatedAt: later(calendar), deleted: false }) as CalendarInput;
	return saveCalendar(env, userId, next, calendar.kind);
}

async function saveCalendar(env: AppEnv, userId: number, c: CalendarInput, kind: Calendar["kind"]): Promise<Calendar> {
	const changes = new Changes(env, userId);
	changes.putCalendars([calendarRow({ ...c, kind, isDefault: false })], kind !== "own");
	if (c.isDefault) changes.setDefault(c.id);
	await changes.commit();
	return (await calendarOf(env, userId, c.id)).calendar;
}

/** Deletes an own calendar with its events. */
export async function deleteCalendar(env: AppEnv, userId: number, id: string): Promise<void> {
	const { calendar } = await calendarOf(env, userId, id);
	if (calendar.kind !== "own") throw new HttpError(403, "This calendar can only be hidden here");
	if (calendar.isDefault) throw new HttpError(409, "The default calendar can't be deleted");
	const changes = new Changes(env, userId);
	changes.putCalendars([calendarTombstone({ id, deleted: true, updatedAt: later(calendar) })]);
	changes.tidy(now());
	await changes.commit();
}

// ---------- Events ----------

/** A time of change that wins from the one before, also when a phone with a fast clock made that. */
const later = (row: { updatedAt: number }) => Math.max(now(), row.updatedAt + 1);

/** An event of any calendar. */
export async function getEvent(env: AppEnv, userId: number, id: string): Promise<Event> {
	const [row] = await eventRowsById(env, userId, [id]);
	if (!row || row.deleted) throw new HttpError(404, "No such event");
	return toEvent(row);
}

const isReplacing = (e: Event) => e.seriesId !== null && e.originalStart !== null;

/** The event and what belongs to it, when it may be changed: `series` is the event itself or, for a replacing row, its series. */
async function ownEvent(env: AppEnv, userId: number, id: string): Promise<{ event: Event; series: Event; replacing: Event[]; calendars: Calendar[] }> {
	const [event, calendars] = await Promise.all([getEvent(env, userId, id), listCalendars(env, userId)]);
	if (calendars.find((c) => c.id === event.calendarId)?.kind !== "own") throw new HttpError(403, "This calendar is read only");
	const series = isReplacing(event) ? await getEvent(env, userId, event.seriesId!) : event;
	const replacing = series.rrule ? (await eventRows(env, userId, "deleted = 0 AND original_start IS NOT NULL AND series_id = ?2", series.id)).map(toEvent) : [];
	return { event, series, replacing, calendars };
}

/** The own calendar a new or moved event goes to; without an id the default one. */
export function targetCalendar(calendars: Calendar[], id: unknown): Calendar {
	const c = id === undefined || id === null ? calendars.find((c) => c.isDefault) : calendars.find((c) => c.id === id);
	if (!c) throw new HttpError(400, "No such calendar");
	if (c.kind !== "own") throw new HttpError(403, "This calendar is read only");
	return c;
}

/** Fields the server sets itself, whatever a client says. */
const SERVER_FIELDS = ["id", "uid", "seriesId", "originalStart", "createdAt", "updatedAt", "deleted", "link", "person", "exdates"];
const withoutServerFields = (input: Input): Input => Object.fromEntries(Object.entries(input).filter(([k]) => !SERVER_FIELDS.includes(k)));

/** A new event in an own calendar (the default one unless `calendarId` says otherwise). `start` and, but for a reminder, `end` are needed, the rest is optional. */
export async function createEvent(env: AppEnv, userId: number, input: Input): Promise<Event> {
	const calendar = targetCalendar(await listCalendars(env, userId), input.calendarId);
	const { timeZone } = (await env.DB.prepare("SELECT time_zone AS timeZone FROM calendar_settings WHERE user_id = ?").bind(userId).first<{ timeZone: string }>())!;
	const id = crypto.randomUUID();
	const at = now();
	const event = parseEvent({ timeZone, ...withoutServerFields(input), calendarId: calendar.id, id, uid: `${id}@coco`, createdAt: at, updatedAt: at }) as Event;
	const changes = new Changes(env, userId);
	changes.putEvents([eventRow(event)]);
	await changes.commit();
	return event;
}

/** Which occurrence a request means; null for the whole event. */
function occurrenceOf(event: Event, series: Event, where: Where): string | null {
	const scope = where.scope ?? (isReplacing(event) ? "this" : "all");
	if (scope === "all") return null;
	const start = where.occurrence ?? event.originalStart;
	if (!start) throw new HttpError(400, `occurrence is needed for scope=${scope}`);
	if (!isStart(start, series.allDay)) throw new HttpError(400, `occurrence must be like ${series.start}`);
	if (series.exdates.includes(start) || !isOccurrence(series, start)) throw new HttpError(404, "The event has no such occurrence");
	return start;
}

/** `event` with its times moved so that it starts at `start`; the length stays. */
export function startingAt<E extends Pick<Event, "start" | "end" | "allDay">>(event: E, start: string): E {
	const end = wallText(wallMinutes(start) + wallMinutes(event.end) - wallMinutes(event.start));
	return { ...event, start, end: event.allDay ? end.slice(0, 10) : end };
}

/** Does the input leave the rule as it is? Then the rule follows a moved start. */
const keepsRule = (series: Event, input: Input) => input.rrule === undefined || (!!series.rrule && typeof input.rrule === "string" && parseRrule(input.rrule, series.allDay, series.timeZone) === series.rrule);

/** The rule of a series whose start moves from one day to another: "every Monday" becomes "every Tuesday". */
export function movedRule(rrule: string, from: string, to: string): string {
	const rule = parseRule(rrule)!;
	const [a, b] = [dayOf(from), dayOf(to)];
	if (a === b) return rrule;
	const [was, is] = [fromDayNumber(rule.calendar, a), fromDayNumber(rule.calendar, b)];
	const moved = (day: number) => (((day + b - a) % 7) + 7) % 7;
	if (rule.freq === "WEEKLY") {
		// Where weeks are skipped, what counts as one week has to move too, or the days fall into different weeks.
		if (rule.interval > 1 && rule.byDay.length > 1) rule.wkst = moved(rule.wkst);
		rule.byDay = rule.byDay.map((d) => ({ ...d, day: moved(d.day) })).sort((x, y) => x.day - y.day);
	} else {
		// Only where the rule names the very day it started on; "the 1st and the 15th" is left alone.
		if (rule.byMonth.length === 1 && rule.byMonth[0] === was.m) rule.byMonth = [is.m];
		if (rule.byMonthDay.length === 1 && rule.byMonthDay[0] === was.d) rule.byMonthDay = [is.d];
		const day = rule.byDay[0];
		const inMonth = rule.freq === "MONTHLY" || (rule.freq === "YEARLY" && rule.byMonth.length === 1);
		if (inMonth && rule.byDay.length === 1 && day.n !== 0 && day.day === weekday(a)) {
			const monthEnd = toDayNumber(rule.calendar, { ...(is.m === 12 ? { y: is.y + 1, m: 1 } : { y: is.y, m: is.m + 1 }), d: 1 });
			const nth = Math.ceil(is.d / 7);
			rule.byDay = [{ day: weekday(b), n: nth === 5 || (day.n === -1 && b + 7 >= monthEnd) ? -1 : nth }];
		}
	}
	return formatRule(rule);
}

/** After a change of time or rule: what no longer names an occurrence of the series goes. */
function fitted(series: Event, replacing: Event[]): { series: Event; keep: Event[]; drop: Event[] } {
	const fits = (start: string) => !!series.rrule && isOccurrence(series, start);
	return {
		series: { ...series, exdates: series.exdates.filter(fits) },
		keep: replacing.filter((r) => fits(r.originalStart!)),
		drop: replacing.filter((r) => !fits(r.originalStart!)),
	};
}

/** Minutes from start to end on the wall clock. */
const lengthOf = (e: Pick<Event, "start" | "end">) => wallMinutes(e.end) - wallMinutes(e.start);

/**
 * The times a series gets from an edit of one of its occurrences: what the person did to it (`shown` became `edited`),
 * done to `base` (the series, or what goes on from the occurrence). The day, the clock time and the length are judged
 * separately, and what did not change stays the series' own. Changing all day changes all three.
 */
function changedTimes(base: Event, shown: Event, edited: Event): Pick<Event, "allDay" | "start" | "end" | "timeZone"> {
	const switched = edited.allDay !== shown.allDay;
	const allDay = switched ? edited.allDay : base.allDay;
	// A replaced occurrence may be all day where its series isn't: then only its day says something about the series.
	const sameForm = edited.allDay === allDay;
	const day = dayOf(base.start) + dayOf(edited.start) - dayOf(shown.start);
	// A day moved alone keeps the series' own clock time.
	const typed = sameForm && (switched || edited.start.slice(11) !== shown.start.slice(11));
	const clock = allDay ? 0 : ((wallMinutes((typed ? edited : base).start) % 1440) + 1440) % 1440;
	const at = wallText(day * 1440 + clock);
	const start = allDay ? at.slice(0, 10) : at;
	const length = sameForm && (switched || lengthOf(edited) !== lengthOf(shown)) ? lengthOf(edited) : lengthOf(base);
	const end = wallText(wallMinutes(start) + length);
	return { allDay, start, end: allDay ? end.slice(0, 10) : end, timeZone: edited.timeZone === shown.timeZone ? base.timeZone : edited.timeZone };
}

/** Does every occurrence move by as many days as the start? Not where the rule names weekdays of a month. */
function movesByDays(rrule: string, start: string): boolean {
	const rule = parseRule(rrule)!;
	if (rule.freq === "WEEKLY") return true;
	const named = rule.byMonthDay;
	return !rule.byDay.length && (!named.length || (named.length === 1 && named[0] === fromDayNumber(rule.calendar, dayOf(start)).d));
}

/**
 * The starts of a series' occurrences (`exdates`, `originalStart`) after it went from `from` to `to`: moved along by as
 * many days when the clock time stays and the rule moves as a whole, else as they were (and `fitted` drops them).
 */
function movedAlong(from: Event, to: Event): (start: string) => string {
	const days = from.allDay === to.allDay && from.start.slice(11) === to.start.slice(11) && movesByDays(from.rrule!, from.start) ? dayOf(to.start) - dayOf(from.start) : 0;
	return (start) => (days ? wallText((dayOf(start) + days) * 1440).slice(0, 10) + start.slice(10) : start);
}

const tombstones = (events: Event[]) => events.map((e) => ({ id: e.id, deleted: true as const, updatedAt: later(e), calendarId: e.calendarId }));

/**
 * Changes the given fields of an own event. For a repeating one `where` says what is changed: this occurrence (the
 * answer is the row that replaces it), this and the following (the answer is the new series), or all of them. `start` and
 * `end` in the input are those of the named occurrence; what they change is done to the series (`changedTimes`).
 */
export async function updateEvent(env: AppEnv, userId: number, id: string, input: Input, where: Where = {}): Promise<Event> {
	const { event, series, replacing, calendars } = await ownEvent(env, userId, id);
	// What it is, an event or a reminder, was said when it was made.
	const { kind: _, ...fields } = withoutServerFields(input);
	if (fields.calendarId !== undefined) targetCalendar(calendars, fields.calendarId);
	const changes = new Changes(env, userId);
	const save = async (result: Event) => {
		changes.tidy(now());
		await changes.commit();
		return result;
	};
	// A new start alone moves the end along.
	const parsed = (base: Event, over: Input) => {
		const moves = fields.end === undefined && (fields.allDay ?? base.allDay) === base.allDay && isStart(fields.start, base.allDay);
		const end = moves ? { end: startingAt(base, fields.start as string).end } : {};
		// A reminder that is moved, or repeats from now on, is to be done again.
		const again = (isStart(fields.start, base.allDay) && fields.start !== base.start) || (fields.rrule && !base.rrule) ? { doneAt: null } : {};
		return parseEvent({ ...base, ...again, ...fields, ...end, ...over, updatedAt: later(base) }) as Event;
	};

	if (!series.rrule) {
		const next = parsed(event, {});
		changes.putEvents([eventRow(next)]);
		return save(next);
	}
	const occurrence = occurrenceOf(event, series, where);
	const scope = occurrence === null ? "all" : (where.scope ?? "this");

	if (scope === "this") {
		const known = replacing.find((r) => r.originalStart === occurrence);
		const base = known ?? { ...startingAt(series, occurrence!), id: crypto.randomUUID(), rrule: null, exdates: [], seriesId: series.id, originalStart: occurrence, createdAt: now(), updatedAt: 0 };
		// One occurrence stays in the calendar of its series, and doesn't repeat itself.
		const next = parsed(base, { calendarId: series.calendarId, rrule: null });
		changes.putEvents([eventRow(next)]);
		return save(next);
	}

	// This and the following, or all. The input is about the occurrence as it was shown: its row, or the series at that time.
	const named = where.occurrence ?? event.originalStart;
	const row = replacing.find((r) => r.originalStart === named);
	const shown = row ?? (named && isStart(named, series.allDay) ? startingAt(series, named) : series);
	const edited = parsed(shown, { rrule: null, originalStart: null, seriesId: null });
	// From the first one on is the whole series.
	const split = scope === "following" ? splitRule(series, occurrence!) : null;
	const newId = split ? crypto.randomUUID() : null;
	const base: Event = split ? { ...startingAt(series, occurrence!), id: newId!, uid: `${newId}@coco`, rrule: split.after, createdAt: now(), updatedAt: 0, sequence: 0 } : series;

	const kept = keepsRule(series, input);
	// The exdates are fitted below: after all day was switched they aren't even in the series' form.
	let next = parseEvent({ ...base, ...fields, ...changedTimes(base, shown, edited), ...(split && kept ? { rrule: split.after } : {}), exdates: [], updatedAt: later(base) }) as Event;
	if (next.rrule && kept) next = { ...next, rrule: movedRule(next.rrule, split ? occurrence! : series.start, next.start) };

	const along = next.rrule && kept ? movedAlong(base, next) : (start: string) => start;
	const shifted = along(base.start) !== base.start;
	const theirs = split ? replacing.filter((r) => r.originalStart! >= occurrence!) : replacing;
	const result = fitted(
		{ ...next, exdates: (split ? series.exdates.filter((d) => d >= occurrence!) : series.exdates).map(along) },
		theirs.map((r) => ({ ...r, originalStart: along(r.originalStart!) })),
	);
	const rows = result.keep.flatMap((r) => {
		// What was written also holds for the replaced occurrence it was written on.
		const written = r.id === row?.id;
		if (!written && !split && !shifted && r.calendarId === next.calendarId) return [];
		const own = written ? { ...edited, seriesId: r.seriesId, originalStart: r.originalStart } : r;
		return [{ ...own, seriesId: next.id, uid: next.uid, calendarId: next.calendarId, updatedAt: later(r) }];
	});
	const before = split ? [{ ...series, rrule: split.before, exdates: series.exdates.filter((d) => d < occurrence!), updatedAt: later(series) }] : [];
	changes.putEvents([...before, result.series, ...rows].map((e) => eventRow(e)));
	changes.deleteEvents(tombstones(result.drop));
	if (newId) changes.copyEventMark(series.id, newId);
	return save(result.series);
}

/** Deletes an own event, or of a repeating one this occurrence, this and the following, or all of them. */
export async function deleteEvent(env: AppEnv, userId: number, id: string, where: Where = {}): Promise<void> {
	const { event, series, replacing } = await ownEvent(env, userId, id);
	const changes = new Changes(env, userId);
	const occurrence = series.rrule ? occurrenceOf(event, series, where) : null;
	const following = occurrence !== null && where.scope === "following";
	const split = following ? splitRule(series, occurrence) : null;
	if (occurrence === null || (following && !split)) {
		changes.deleteEvents(tombstones([series, ...replacing]));
	} else if (split) {
		changes.putEvents([eventRow({ ...series, rrule: split.before, exdates: series.exdates.filter((d) => d < occurrence), updatedAt: later(series) })]);
		changes.deleteEvents(tombstones(replacing.filter((r) => r.originalStart! >= occurrence)));
	} else {
		changes.putEvents([eventRow({ ...series, exdates: [...series.exdates, occurrence].sort(), updatedAt: later(series) })]);
		changes.deleteEvents(tombstones(replacing.filter((r) => r.originalStart === occurrence)));
	}
	changes.tidy(now());
	await changes.commit();
}

// ---------- Alerts of one's own on events that aren't ours ----------

const alertsKey = (e: Event) => `${e.calendarId}:${e.seriesId ?? e.id}`;

/** The user's own alerts for an external or birthday event (its whole series); null when there are none. */
export async function getEventAlerts(env: AppEnv, userId: number, event: Event): Promise<Alert[] | null> {
	return (await eventAlertsByKey(env, userId, [alertsKey(event)]))[0]?.alerts ?? null;
}

/** Sets them; null takes them back, so the event's or its calendar's apply again. */
export async function setEventAlerts(env: AppEnv, userId: number, eventId: string, alerts: unknown): Promise<EventAlerts> {
	const event = await getEvent(env, userId, eventId);
	const calendar = (await listCalendars(env, userId)).find((c) => c.id === event.calendarId);
	if (!calendar || calendar.kind === "own") throw new HttpError(400, "An own event has its alerts itself");
	if (calendar.kind === "pills") throw new HttpError(403, "Coco Pills decides when a dose rings");
	const key = alertsKey(event);
	const [before] = await eventAlertsByKey(env, userId, [key]);
	const next: EventAlerts = { key, alerts: alerts === null ? null : parseAlerts(alerts), updatedAt: before ? later(before) : now() };
	const changes = new Changes(env, userId);
	changes.putEventAlerts([next]);
	await changes.commit();
	return next;
}

// ---------- Occurrences ----------

export type EventInRange = Event & {
	/** Which occurrence it is: its start in the form and zone of the series. */
	occurrenceStart: string;
	/** Epoch ms; all-day events from midnight to midnight in the user's zone. */
	startAt: number;
	endAt: number;
};

const DAY = 86_400_000;
export const MAX_RANGE_DAYS = 400;

/**
 * What happens from the day `from` to the day `to` (both included, in the user's zone): occurrences of the visible
 * calendars in order of time, without cancelled ones and without doubles. `q` keeps events with all its words in the title,
 * place, notes or people.
 */
export async function eventsInRange(env: AppEnv, userId: number, timeZone: string, range: { from: string; to: string; q?: string }): Promise<EventInRange[]> {
	if (!isDate(range.from) || !isDate(range.to)) throw new HttpError(400, "from and to must be dates like 2026-12-24");
	const days = dayOf(range.to) - dayOf(range.from) + 1;
	if (days < 1 || days > MAX_RANGE_DAYS) throw new HttpError(400, `to must be at most ${MAX_RANGE_DAYS} days from from, and not before it`);
	const from = zonedToEpoch(range.from, timeZone);
	const to = zonedToEpoch(wallText((dayOf(range.to) + 1) * 1440).slice(0, 10), timeZone);

	const visible = "deleted = 0 AND calendar_id IN (SELECT id FROM calendar_calendars WHERE user_id = ?1 AND visible = 1 AND deleted = 0)";
	// All-day events are stored by the UTC day: a day more on both sides covers every zone.
	const [calendars, single, series, replacing] = await Promise.all([
		listCalendars(env, userId),
		eventRows(env, userId, `${visible} AND rrule IS NULL AND (series_id IS NULL OR original_start IS NULL) AND start_at < ?2 AND end_at >= ?3`, to + DAY, from - DAY),
		// Also a series that begins later but has one time moved to before that.
		eventRows(env, userId, `${visible} AND rrule IS NOT NULL AND (start_at < ?2 OR id IN (SELECT series_id FROM calendar_events WHERE user_id = ?1 AND deleted = 0 AND original_start IS NOT NULL AND start_at < ?2))`, to + DAY),
		eventRows(env, userId, `${visible} AND series_id IS NOT NULL AND original_start IS NOT NULL`),
	]);

	const words = normalize(range.q ?? "").split(/\s+/).filter(Boolean);
	const wanted = (e: Event) => {
		if (e.status === "cancelled") return false;
		if (!words.length) return true;
		const people = [...e.attendees, ...(e.organizer ? [e.organizer] : [])].flatMap((p) => [p.name, p.email]);
		const text = normalize([e.title, e.location, e.notes, ...people].join(" "));
		return words.every((w) => text.includes(w));
	};

	const bySeries = new Map<string, Event[]>();
	for (const r of replacing) bySeries.set(r.series_id!, [...(bySeries.get(r.series_id!) ?? []), toEvent(r)]);
	const found: EventInRange[] = [];
	for (const row of [...single, ...series] as EventRow[]) {
		const event = toEvent(row);
		const keep = wanted(event);
		for (const o of occurrences(event, bySeries.get(event.id) ?? [], from, to, timeZone)) {
			const at = o.replacing ?? startingAt(event, o.start);
			if (o.replacing ? wanted(o.replacing) : keep) found.push({ ...at, occurrenceStart: o.start, startAt: o.startAt, endAt: o.endAt });
		}
	}
	return withoutDoubles(found, calendars);
}

/** The same event in several calendars once: ours first, then the calendar with the lowest position. In order of time. */
function withoutDoubles(events: EventInRange[], calendars: Calendar[]): EventInRange[] {
	const rank = new Map([...calendars].sort((a, b) => Number(b.kind === "own") - Number(a.kind === "own") || a.position - b.position).map((c, i) => [c.id, i]));
	const best = new Map<string, EventInRange>();
	for (const e of events) {
		const key = `${e.uid}\n${e.allDay ? e.start : e.startAt}`;
		const other = best.get(key);
		if (!other || rank.get(e.calendarId)! < rank.get(other.calendarId)!) best.set(key, e);
	}
	return [...best.values()].sort((a, b) => a.startAt - b.startAt || Number(b.allDay) - Number(a.allDay) || a.title.localeCompare(b.title));
}
