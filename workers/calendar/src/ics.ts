// .ics files in and out of the user's own calendars. A file is untrusted: @coco/calendar/ics bounds the reading, and
// nothing in it can touch an event of a calendar that isn't ours.
import { isOccurrence } from "@coco/calendar";
import { MAX_ICS_BYTES, parseIcs, writeIcs, type IcsEvent, type ParsedIcs } from "@coco/calendar/ics";
import type { InviteResponse, Occurrence } from "@coco/calendar-sdk";
import { HttpError, now, type AppEnv } from "./lib";
import type { Event } from "./model";
import { startInSeries } from "./respond";
import { getEvent, listCalendars, targetCalendar } from "./service";
import { Changes, eventRow, eventRows, toEvent } from "./store";

/** Reads a file without storing anything. `timeZone` is for times that name none. */
export function readIcs(ics: unknown, timeZone: string): ParsedIcs {
	if (typeof ics !== "string" || !ics.trim()) throw new HttpError(400, "ics must be the text of an .ics file");
	if (ics.length > MAX_ICS_BYTES || new TextEncoder().encode(ics).length > MAX_ICS_BYTES) throw new HttpError(413, "The file is larger than 1 MB");
	return parseIcs(ics, { timeZone });
}

export interface Imported {
	created: number;
	updated: number;
	removed: number;
	/** The events that were made or updated. */
	eventIds: string[];
	/** What could not be read or was left out. */
	notes: string[];
}

/** The addresses the user has in Coco Mail, to find them among the attendees. */
async function ownAddresses(env: AppEnv, userId: number): Promise<string[]> {
	try {
		return ((await env.MAIL?.ownAddresses(userId)) ?? []).map((a) => a.toLowerCase());
	} catch (err) {
		console.error("addresses for an import failed", String(err));
		return [];
	}
}

/**
 * Puts the events of a file into the user's own calendars: updates the ones that are there (same UID), adds the others to
 * `calendarId` (else the default calendar), and removes what the file cancels. `response` is stored as the user's answer;
 * "declined" removes the event. An event that is here in a newer version is left alone.
 */
export async function importEvents(env: AppEnv, userId: number, file: ParsedIcs, options: { calendarId?: unknown; response?: InviteResponse } = {}): Promise<Imported> {
	const calendars = await listCalendars(env, userId);
	const target = targetCalendar(calendars, options.calendarId);
	const notes = new Set(file.notes);
	const uids = JSON.stringify([...new Set(file.events.map((e) => e.uid))]);
	const own = JSON.stringify(calendars.filter((c) => c.kind === "own").map((c) => c.id));
	const [stored, addresses] = await Promise.all([
		eventRows(env, userId, "deleted = 0 AND uid IN (SELECT value FROM json_each(?2)) AND calendar_id IN (SELECT value FROM json_each(?3))", uids, own),
		file.events.some((e) => e.attendees.length) ? ownAddresses(env, userId) : [],
	]);

	const at = now();
	/** The rows of each UID, as they will be. */
	const byUid = new Map<string, Event[]>();
	for (const e of stored.map(toEvent)) byUid.set(e.uid, [...(byUid.get(e.uid) ?? []), e]);
	const before = new Map([...byUid.values()].flat().map((e) => [e.id, e]));
	const written = new Set<string>();
	const removed = new Map<string, Event>();
	const rowsOf = (uid: string) => byUid.get(uid) ?? [];
	const put = (e: Event) => {
		byUid.set(e.uid, [...rowsOf(e.uid).filter((r) => r.id !== e.id), e]);
		written.add(e.id);
	};
	const remove = (e: Event) => {
		byUid.set(e.uid, rowsOf(e.uid).filter((r) => r.id !== e.id));
		written.delete(e.id);
		if (before.has(e.id)) removed.set(e.id, e);
	};
	const goes = (e: IcsEvent) => file.method === "CANCEL" || e.status === "cancelled" || options.response === "declined";
	const isOlder = (e: IcsEvent, known: Event | undefined) => {
		if (!known || e.sequence >= known.sequence) return false;
		notes.add(`"${known.title.slice(0, 60)}" is here in a newer version; it is left as it is`);
		return true;
	};
	/** The series that the file itself brings, by UID. */
	const wholes = new Map(file.events.filter((e) => e.originalStart === null).map((e) => [e.uid, e]));
	/** The file's event as a row; what the user chose here (calendar, colour, alerts, answer) stays. */
	const merged = (e: IcsEvent, known: Event | undefined, chosen = known): Event => {
		const self = new Set([...addresses, ...(known?.attendees ?? []).filter((a) => a.self).map((a) => a.email.toLowerCase())]);
		const attendees = e.attendees.map((a) => (self.has(a.email.toLowerCase()) ? { ...a, self: true, status: options.response ?? a.status } : a));
		// A file knows no reminders: one of ours stays one as long as the file has it as a moment.
		const reminder = known?.kind === "reminder" && !e.allDay && e.end === e.start;
		return {
			...e,
			kind: reminder ? "reminder" : "event",
			doneAt: reminder && known.start === e.start ? known.doneAt : null,
			id: known?.id ?? crypto.randomUUID(),
			calendarId: known?.calendarId ?? target.id,
			color: chosen?.color ?? null,
			alerts: chosen ? chosen.alerts : e.alerts,
			attendees,
			response: options.response ?? known?.response ?? attendees.find((a) => a.self)?.status ?? null,
			link: null,
			person: null,
			createdAt: known?.createdAt ?? at,
			updatedAt: known ? Math.max(at, known.updatedAt + 1) : at,
		};
	};

	// Whole events first: the ones that replace an occurrence need their series.
	for (const e of file.events) {
		if (e.originalStart !== null) continue;
		const known = rowsOf(e.uid).find((r) => r.originalStart === null);
		if (isOlder(e, known)) continue;
		if (goes(e)) {
			for (const r of rowsOf(e.uid)) remove(r);
			continue;
		}
		const next = merged(e, known);
		const fits = (start: string) => !!next.rrule && isOccurrence(next, start);
		// Occurrences the user deleted here stay deleted.
		next.exdates = [...new Set([...e.exdates, ...(known?.exdates ?? [])])].filter(fits).sort();
		put(next);
		for (const r of rowsOf(e.uid)) {
			if (r.originalStart === null) continue;
			if (fits(r.originalStart)) {
				// One that came alone before its series now belongs to it.
				if (r.seriesId !== next.id) put({ ...r, seriesId: next.id, calendarId: next.calendarId, updatedAt: Math.max(at, r.updatedAt + 1) });
			} else if (r.seriesId === next.id) remove(r);
		}
	}
	for (const e of file.events) {
		if (e.originalStart === null) continue;
		const series = rowsOf(e.uid).find((r) => r.originalStart === null && r.rrule);
		const whole = wholes.get(e.uid);
		// parseIcs has the start in the zone of the file's series, else in the event's own.
		const start = series ? inSeriesForm({ originalStart: e.originalStart, timeZone: (whole ?? e).timeZone }, series) : e.originalStart;
		const inSeries = !!series && isOccurrence(series, start);
		const known = rowsOf(e.uid).find((r) => r.originalStart === start);
		if (isOlder(e, known)) continue;
		if (goes(e)) {
			if (known) remove(known);
			if (inSeries && !series.exdates.includes(start)) put({ ...series, exdates: [...series.exdates, start].sort(), updatedAt: Math.max(at, series.updatedAt + 1) });
			continue;
		}
		// A file about this one time brings a deleted one back.
		if (!whole && inSeries && series.exdates.includes(start)) put({ ...series, exdates: series.exdates.filter((d) => d !== start), updatedAt: Math.max(at, series.updatedAt + 1) });
		// What was chosen for the series holds for a time that is told apart from it now.
		put({ ...merged(e, known, known ?? (whole ? undefined : series)), originalStart: start, seriesId: inSeries ? series.id : null, ...(inSeries ? { calendarId: series.calendarId } : {}) });
	}

	const rows = [...byUid.values()].flat().filter((e) => written.has(e.id));
	const changes = new Changes(env, userId);
	changes.putEvents(rows.map((e) => eventRow(e)));
	changes.deleteEvents([...removed.values()].map((e) => ({ id: e.id, deleted: true, updatedAt: Math.max(at, e.updatedAt + 1), calendarId: e.calendarId })));
	if (rows.length || removed.size) changes.tidy(at);
	await changes.commit();
	const created = rows.filter((e) => !before.has(e.id)).length;
	return { created, updated: rows.length - created, removed: removed.size, eventIds: rows.map((e) => e.id), notes: [...notes] };
}

const inSeriesForm = (occurrence: Occurrence, series: Event) => startInSeries(occurrence, { all_day: series.allDay ? 1 : 0, starts: series.start, time_zone: series.timeZone });

/** An event as a file: the whole series, with its replaced occurrences, when it is part of one of ours. */
export async function exportEvent(env: AppEnv, userId: number, id: string): Promise<string> {
	const event = await getEvent(env, userId, id);
	const series = event.seriesId && event.originalStart ? await getEvent(env, userId, event.seriesId) : event;
	const replacing = series.rrule ? (await eventRows(env, userId, "deleted = 0 AND original_start IS NOT NULL AND series_id = ?2", series.id)).map(toEvent) : [];
	return writeIcs([series, ...replacing]);
}
