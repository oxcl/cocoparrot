// Answering an invitation in the Google or Outlook calendar that has it: the provider tells the organizer, and what is
// stored here shows the answer at once instead of after the next poll.
import { epochToZoned, isOccurrence, zonedToEpoch } from "@coco/calendar";
import type { InviteResponse, Occurrence } from "@coco/calendar-sdk";
import { HttpError, now, type AppEnv } from "./lib";
import type { Event } from "./model";
import { callsTo, PROVIDERS } from "./providers";
import { ProviderError } from "./providers/types";
import { RECONNECT } from "./refresh";
import { getEvent, startingAt } from "./service";
import { Changes, eventRow, eventRows, remotePart, toEvent, type EventRow } from "./store";

export const RESPONSES = ["accepted", "tentative", "declined"] as const satisfies InviteResponse[];
export const isResponse = (v: unknown): v is InviteResponse => (RESPONSES as readonly unknown[]).includes(v);

/** An external event with what is needed to reach it at its provider. */
interface Invitation {
	calendar_id: string;
	uid: string;
	response: string | null;
	remote_id: string;
	remote_series_id: string | null;
	account_id: number;
	provider: string;
	calendar: string;
	mine: number;
	email: string;
}

const INVITATION = `SELECT e.calendar_id, e.uid, e.response, e.remote_id, e.remote_series_id, s.account_id, s.provider, s.remote_id AS calendar, s.mine, c.account_email AS email
	FROM calendar_events e JOIN calendar_sources s ON s.user_id = e.user_id AND s.calendar_id = e.calendar_id JOIN calendar_calendars c ON c.user_id = e.user_id AND c.id = e.calendar_id
	WHERE e.user_id = ?1 AND e.deleted = 0 AND c.deleted = 0`;

/** The start of an occurrence in the form and zone of a series. */
export function startInSeries({ originalStart, timeZone }: Occurrence, series: Pick<EventRow, "all_day" | "starts" | "time_zone">): string {
	if (series.all_day) return originalStart.slice(0, 10);
	if (originalStart.length === 10) return originalStart + series.starts.slice(10);
	return epochToZoned(zonedToEpoch(originalStart, timeZone), series.time_zone);
}

/** Among the rows of one UID in our own calendars, the one that replaces that occurrence. */
export function replacingRow<R extends Pick<EventRow, "original_start" | "all_day" | "starts" | "time_zone" | "rrule">>(rows: R[], occurrence: Occurrence): R | undefined {
	const series = rows.find((r) => r.original_start === null && r.rrule);
	// One that came without its series has its original start in its own zone.
	return rows.find((r) => r.original_start !== null && r.original_start === startInSeries(occurrence, series ?? { all_day: r.original_start.length === 10 ? 1 : 0, starts: r.starts, time_zone: r.time_zone }));
}

/** The provider's refusal as an error for the caller. */
function refused(err: unknown, provider: string): never {
	if (!(err instanceof ProviderError)) throw err;
	console.error("answering an invitation failed", provider, err.status, err.message);
	if (err.status === 401) throw new HttpError(409, RECONNECT);
	if (err.fromMail && (err.status === 403 || err.status === 404)) throw new HttpError(403, "Coco Mail doesn't let you answer for this account");
	throw new HttpError(502, `${PROVIDERS[provider].name} didn't take the answer (${err.message})`);
}

/** POST /events/:id/respond: answers an external invitation, the whole series of a repeating one. */
export async function respondToEvent(env: AppEnv, userId: number, id: string, response: unknown): Promise<Event> {
	if (!isResponse(response)) throw new HttpError(400, `response must be one of ${RESPONSES.join(", ")}`);
	const event = await getEvent(env, userId, id);
	const invitation = await env.DB.prepare(`${INVITATION} AND e.id = ?2`).bind(userId, id).first<Invitation>();
	if (!invitation) throw new HttpError(400, "Only an invitation in a Google or Outlook calendar is answered this way");
	if (event.response === null) throw new HttpError(400, "You aren't invited to this event");
	if (!(await answer(env, userId, invitation, seriesOf(invitation), null, response))) throw new HttpError(409, "The invitation is no longer there");
	return getEvent(env, userId, id);
}

const seriesOf = (i: Invitation) => i.remote_series_id ?? i.remote_id;
/** In a calendar shared with the account the invitation is someone else's copy: the user's own is in their main one. */
const calendarOf = (i: Invitation) => (i.mine ? i.calendar : "primary");

/**
 * The same for a UID in one account, also when its event hasn't been read yet; with an `occurrence` only that one is
 * answered. False: the account's calendars don't have it.
 */
export async function respondInAccount(env: AppEnv, userId: number, accountId: number, uid: string, occurrence: Occurrence | null, response: InviteResponse): Promise<boolean> {
	const account = (await env.MAIL?.calendarAccounts(userId))?.find((a) => a.id === accountId);
	if (!account) return false;
	const { results: known } = await env.DB.prepare(`${INVITATION} AND s.account_id = ?2 AND e.uid = ?3 AND e.response IS NOT NULL ORDER BY s.mine DESC, e.start_at`).bind(userId, accountId, uid).all<Invitation>();
	const call = callsTo(env, userId, accountId);
	const provider = PROVIDERS[account.provider];
	try {
		if (occurrence) {
			const stored = known.find((r) => provider.isInstance?.(r.remote_id, occurrence));
			if (stored) return await answer(env, userId, stored, stored.remote_id, occurrence, response);
		}
		if (known[0]) {
			const event = occurrence ? await provider.instance(call, calendarOf(known[0]), seriesOf(known[0]), occurrence) : seriesOf(known[0]);
			return !!event && (await answer(env, userId, known[0], event, occurrence, response));
		}
		const found = await provider.find(call, uid);
		if (!found) return false;
		const event = !occurrence || provider.isInstance?.(found.event, occurrence) ? found.event : await provider.instance(call, found.calendar, found.event, occurrence);
		if (!event || !(await provider.respond(call, found.calendar, event, account.email, response))) return false;
	} catch (err) {
		refused(err, account.provider);
	}
	const changes = new Changes(env, userId);
	await answerOwn(env, changes, userId, uid, occurrence, response);
	changes.add("UPDATE calendar_sources SET due = 0 WHERE user_id = ?1 AND account_id = ?2 AND failures = 0", accountId);
	await changes.commit();
	return true;
}

const answered = (e: Event, response: InviteResponse): Event => ({ ...e, response, attendees: e.attendees.map((a) => (a.self ? { ...a, status: response } : a)) });

/**
 * The same event in one of our calendars is the copy that is shown: it gets the answer too. One occurrence that is only
 * part of the series there gets its own row, like a change of "this event"; `instance` is that time at the provider.
 */
async function answerOwn(env: AppEnv, changes: Changes, userId: number, uid: string, occurrence: Occurrence | null, response: InviteResponse, instance?: Event): Promise<void> {
	const own = await eventRows(env, userId, "deleted = 0 AND uid = ?2 AND calendar_id IN (SELECT id FROM calendar_calendars WHERE user_id = ?1 AND kind = 'own')", uid);
	const at = now();
	const put = (events: Event[]) => changes.putEvents(events.map((e) => eventRow({ ...answered(e, response), updatedAt: Math.max(at, e.updatedAt + 1) })));
	if (!occurrence) {
		// Occurrences that were answered on their own keep their answer.
		const events = own.map(toEvent);
		return put(events.filter((e) => !e.seriesId || e.response === events.find((s) => s.id === e.seriesId)?.response));
	}
	const replacing = replacingRow(own, occurrence);
	if (replacing) return put([toEvent(replacing)]);
	const row = own.find((r) => r.original_start === null && r.rrule);
	if (!row) return;
	const series = toEvent(row);
	const start = startInSeries(occurrence, row);
	if (series.exdates.includes(start) || !isOccurrence(series, start)) return;
	// Where the provider has that time moved, so does the row.
	const { allDay, start: from, end, timeZone } = instance ?? startingAt(series, start);
	put([{ ...series, id: crypto.randomUUID(), seriesId: series.id, originalStart: start, rrule: null, exdates: [], allDay, start: from, end, timeZone, createdAt: at, updatedAt: at }]);
}

/** Answers `target` (a series, or the instance that is `occurrence`) at the provider of `i` and stores the answer. */
async function answer(env: AppEnv, userId: number, i: Invitation, target: string, occurrence: Occurrence | null, response: InviteResponse): Promise<boolean> {
	try {
		if (!(await PROVIDERS[i.provider].respond(callsTo(env, userId, i.account_id), calendarOf(i), target, i.email, response))) return false;
	} catch (err) {
		refused(err, i.provider);
	}

	const at = now();
	const external = occurrence
		? await eventRows(env, userId, "deleted = 0 AND calendar_id = ?2 AND remote_id = ?3", i.calendar_id, target)
		: // Occurrences that were answered on their own keep their answer.
			await eventRows(env, userId, "deleted = 0 AND calendar_id = ?2 AND (remote_id = ?3 OR remote_series_id = ?3) AND response IS ?4", i.calendar_id, target, i.response);
	const changes = new Changes(env, userId);
	changes.putRemoteEvents(external.map((r) => eventRow({ ...answered(toEvent(r), response), updatedAt: at }, remotePart(r))));
	await answerOwn(env, changes, userId, i.uid, occurrence, response, occurrence && external[0] ? toEvent(external[0]) : undefined);
	changes.add("UPDATE calendar_sources SET due = 0 WHERE user_id = ?1 AND calendar_id = ?2 AND failures = 0", i.calendar_id);
	await changes.commit();
	return true;
}
