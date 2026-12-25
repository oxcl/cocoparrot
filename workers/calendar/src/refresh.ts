// Keeping the copies of Google and Outlook calendars up to date (docs/calendar/API.md "External calendars").
//
// The work is cut into units that each end with everything they learned written down: a user's accounts, an account's list
// of calendars, one page of a calendar's events. A run takes the units that are longest due until its budget is spent; the
// next one goes on from there. A unit is leased while a run works on it, and put to the end of the queue when it is taken,
// so neither two runs at once nor one that dies halfway can hold up the rest.
import { eventTimes } from "@coco/calendar";
import { APP, now, stableId, type AppEnv } from "./lib";
import type { Event } from "./model";
import { callsTo, PROVIDERS } from "./providers";
import { ProviderError, timesBetween, type Call, type Page, type RemoteCalendar, type RemoteEvent, type RemoteFields, type RemoteSource, type SeriesFields } from "./providers/types";
import { pushToUser, syncPush } from "./push";
import { calendarRow, calendarRows, Changes, eventRow, eventRows, remotePart, type CalendarRow, type EventRow } from "./store";

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

/** A calendar is polled this long after the last time, or as soon after as the budget allows. */
const POLL_EVERY = 5 * MINUTE;
/** Google's calendars of public holidays, by the end of their id. They change about once a year, and Google forgets their syncTokens within minutes. */
const HOLIDAYS = "#holiday@group.v.calendar.google.com";
/** They are read this often, in full. */
const HOLIDAYS_EVERY = DAY;
/** The accounts of a user and their lists of calendars are read again. */
const LIST_EVERY = 6 * HOUR;
/** A full read replaces the incremental one, so that the window moves on. */
const FULL_EVERY = 7 * DAY;
/** The window, from now. */
const PAST = 92 * DAY;
const FUTURE = 457 * DAY;
/** Longer than any run lives. */
const LEASE = 2 * MINUTE;
/** A sync starts a refresh of its own when the last is this long ago. */
const SYNC_REFRESH_AFTER = 5 * MINUTE;
/** Passing trouble is only shown after this many failures in a row. */
const SHOW_AFTER = 3;
/** What reading one account's list of calendars takes of D1. */
const LIST_QUERIES = 11;

export const RECONNECT = "Connect the account again in Coco Mail";

/**
 * What one run may spend. The limits are those of Cloudflare's free plan with room for the rest of the request: 50
 * subrequests and 50 D1 queries, 32 calls between workers (Mail makes one of its own, to Coco Auth, for each of ours),
 * and little CPU time.
 */
export class Budget {
	private readonly until: number;
	constructor(
		/** Calls to Mail. */
		public calls: number,
		public queries = 36,
		/** Events read. */
		public events = 750,
		ms = 20_000,
	) {
		this.until = now() + ms;
	}

	/** Enough for one more unit of work. */
	get left(): boolean {
		return this.enoughAfter(0);
	}

	/** The same once that many more D1 queries are made. */
	enoughAfter(queries: number): boolean {
		return this.calls > 0 && this.queries - queries >= 10 && this.events > 0 && now() < this.until;
	}
}

interface AccountRow {
	user_id: number;
	account_id: number;
	email: string;
	provider: string;
	failures: number;
}

interface SourceRow {
	user_id: number;
	calendar_id: string;
	account_id: number;
	provider: string;
	remote_id: string;
	time_zone: string;
	mine: number;
	cursor: string | null;
	page: string | null;
	run: number;
	reading_full: number;
	window_from: number;
	window_to: number;
	full_at: number;
	missing_series: number;
	failures: number;
	email: string;
}

const backoff = (failures: number) => Math.min(5 * MINUTE * 2 ** failures, 6 * HOUR);

// ---------- Runs ----------

/**
 * Does what is due, of one user or of everybody, within the budget. Returns the users for whom something changed.
 */
async function run(env: AppEnv, budget: Budget, userId?: number): Promise<Set<number>> {
	const changed = new Set<number>();
	const note = (user: number, did: boolean) => did && changed.add(user);

	while (budget.left) {
		const user = await takeUser(env, budget, userId);
		if (user === null) break;
		note(user, await refreshAccounts(env, budget, user));
		if (userId !== undefined) break;
	}
	// Reading lists may take half of the calls, and leaves the queries for a calendar: with many accounts the events have
	// to get their turn as well.
	const forLists = budget.calls / 2;
	while (budget.enoughAfter(LIST_QUERIES) && budget.calls > forLists) {
		const account = await take<AccountRow>(env, budget, "accounts", "account_id", "ok = 1", LIST_EVERY + HOUR, userId);
		if (!account) break;
		note(account.user_id, await refreshCalendars(env, budget, account));
	}
	while (budget.left) {
		const source = await take<SourceRow>(env, budget, "sources", "calendar_id", "true", POLL_EVERY, userId);
		if (!source) break;
		note(source.user_id, await refreshSource(env, budget, source));
	}
	return changed;
}

/** The cron: everybody's calendars. */
export async function runCron(env: AppEnv): Promise<{ changed: number; callsLeft: number }> {
	const budget = new Budget(12);
	const changed = await run(env, budget);
	for (const user of changed) await pushToUser(env, user, syncPush).catch((err) => console.error("sync push failed", String(err)));
	return { changed: changed.size, callsLeft: budget.calls };
}

/** After a sync: polls the user's calendars when that was a while ago, and tells their phones when something changed. */
export async function refreshInBackground(env: AppEnv, userId: number): Promise<void> {
	const at = now();
	const due = await env.DB.prepare("UPDATE settings SET refreshed_at = ? WHERE user_id = ? AND refreshed_at < ?").bind(at, userId, at - SYNC_REFRESH_AFTER).run();
	if (!due.meta.changes) return;
	await makeDue(env, userId, `failures = 0 AND remote_id NOT LIKE '%${HOLIDAYS}'`);
	const changed = await run(env, new Budget(8, 20), userId);
	if (changed.size) await pushToUser(env, userId, syncPush);
}

/**
 * POST /refresh: the user's accounts, lists and calendars are all due at once, also those that wait after a failure. What
 * one request can't do is left to the next runs of the cron.
 */
export async function refreshNow(env: AppEnv, userId: number): Promise<boolean> {
	await env.DB.prepare("UPDATE settings SET refreshed_at = ?, accounts_due = 0 WHERE user_id = ?").bind(now(), userId).run();
	await makeDue(env, userId, "true");
	return (await run(env, new Budget(10, 38), userId)).size > 0;
}

/**
 * Due since they were last read, so that the oldest still goes first; holidays, which were read long ago, after the others.
 * Accounts that have to be connected again stay out.
 */
const makeDue = (env: AppEnv, userId: number, which: string) =>
	env.DB.prepare(`UPDATE sources SET due = MIN(due, CASE WHEN remote_id LIKE '%${HOLIDAYS}' THEN ?2 ELSE read_at END) WHERE user_id = ?1 AND ${which} AND account_id IN (SELECT account_id FROM accounts WHERE user_id = ?1 AND ok = 1)`)
		.bind(userId, now())
		.run();

/** Takes the user whose accounts are longest due. */
async function takeUser(env: AppEnv, budget: Budget, userId?: number): Promise<number | null> {
	const at = now();
	budget.queries--;
	const row = await env.DB.prepare(
		`UPDATE settings SET accounts_lease = ?1, accounts_due = ?2 WHERE user_id = (
			SELECT user_id FROM settings WHERE accounts_due <= ?3 AND accounts_lease < ?3 AND (?4 IS NULL OR user_id = ?4) ORDER BY accounts_due LIMIT 1
		) RETURNING user_id`,
	)
		.bind(at + LEASE, at + LIST_EVERY, at, userId ?? null)
		.first<{ user_id: number }>();
	return row?.user_id ?? null;
}

/** Takes the row of `accounts` or `sources` that is longest due. */
async function take<T>(env: AppEnv, budget: Budget, table: "accounts" | "sources", key: string, which: string, again: number, userId?: number): Promise<T | null> {
	const at = now();
	budget.queries--;
	return env.DB.prepare(
		`UPDATE ${table} SET lease = ?1, read_at = ?3, due = ?2 WHERE (user_id, ${key}) = (
			SELECT user_id, ${key} FROM ${table} WHERE due <= ?3 AND lease < ?3 AND ${which} AND (?4 IS NULL OR user_id = ?4) ORDER BY due LIMIT 1
		) RETURNING *${table === "sources" ? ", (SELECT account_email FROM calendars c WHERE c.user_id = sources.user_id AND c.id = sources.calendar_id) AS email" : ""}`,
	)
		.bind(at + LEASE, at + again, at, userId ?? null)
		.first<T>();
}

const commit = async (changes: Changes, budget: Budget): Promise<boolean> => {
	budget.queries -= changes.size;
	return changes.commit();
};

const calls = (env: AppEnv, budget: Budget, userId: number, accountId: number): Call => {
	const call = callsTo(env, userId, accountId);
	return (request) => {
		budget.calls--;
		return call(request);
	};
};

// ---------- Accounts ----------

/** The user's accounts in Mail: new ones are added, lists of calendars become due, and what is gone goes here too. */
async function refreshAccounts(env: AppEnv, budget: Budget, userId: number): Promise<boolean> {
	const at = now();
	try {
		budget.calls -= 2;
		const [user] = await env.AUTH.getUsers([userId]);
		// Without the app there is nobody to keep copies for.
		const allowed = !!user && !user.disabled && user.apps.includes(APP);
		const accounts = allowed ? await env.MAIL.calendarAccounts(userId) : [];
		const ids = JSON.stringify(accounts.map((a) => a.id));
		const changes = new Changes(env, userId);
		removeCalendars(changes, at, "account_id NOT IN (SELECT value FROM json_each(?3))", ids);
		changes.add("DELETE FROM accounts WHERE user_id = ?1 AND account_id NOT IN (SELECT value FROM json_each(?2))", ids);
		if (accounts.length) {
			const list = JSON.stringify(accounts);
			// One that was connected again starts at once, without what was said about it.
			const back = (list: string) => `(SELECT a.account_id FROM accounts a JOIN json_each(${list}) j ON a.account_id = j.value ->> '$.id' WHERE a.user_id = ?1 AND a.ok = 0 AND j.value ->> '$.ok' = 1)`;
			changes.add(`UPDATE sources SET due = 0, failures = 0 WHERE user_id = ?1 AND account_id IN ${back("?2")}`, list);
			setError(changes, null, `account_id IN ${back("?3")}`, list);
			changes.add(
				`INSERT INTO accounts (user_id, account_id, email, provider, ok) SELECT ?1, value ->> '$.id', value ->> '$.email', value ->> '$.provider', value ->> '$.ok' FROM json_each(?2) WHERE true
				 ON CONFLICT (user_id, account_id) DO UPDATE SET email = excluded.email, provider = excluded.provider, ok = excluded.ok, failures = 0, due = MIN(accounts.due, accounts.read_at)`,
				list,
			);
		}
		const broken = accounts.filter((a) => !a.ok).map((a) => a.id);
		if (broken.length) setError(changes, RECONNECT, "account_id IN (SELECT value FROM json_each(?3))", JSON.stringify(broken));
		changes.add("UPDATE settings SET accounts_lease = 0 WHERE user_id = ?1");
		return await commit(changes, budget);
	} catch (err) {
		console.error("accounts failed", userId, String(err));
		budget.queries--;
		await env.DB.prepare("UPDATE settings SET accounts_lease = 0, accounts_due = ? WHERE user_id = ?").bind(at + 10 * MINUTE, userId).run();
		return false;
	}
}

/** Takes away the external calendars that `where` finds (?3 is its value), with everything read from them. */
function removeCalendars(changes: Changes, at: number, where: string, value: unknown): void {
	const gone = `(SELECT id FROM calendars WHERE user_id = ?1 AND kind = 'external' AND deleted = 1)`;
	changes.add(
		`UPDATE calendars SET deleted = 1, error = NULL, updated_at = MAX(updated_at, ?2), rev = (SELECT rev + 1 FROM settings WHERE user_id = ?1) WHERE user_id = ?1 AND kind = 'external' AND deleted = 0 AND ${where}`,
		at,
		value,
	);
	changes.clearEvents(at, `calendar_id IN ${gone}`);
	changes.add(`DELETE FROM sources WHERE user_id = ?1 AND calendar_id IN ${gone}`);
	changes.add(`DELETE FROM remote_series WHERE user_id = ?1 AND calendar_id IN ${gone}`);
}

/** Says on the external calendars that `where` finds (?3 is its value) why they can't be refreshed; null takes it back. */
const setError = (changes: Changes, error: string | null, where: string, value: unknown) =>
	changes.add(`UPDATE calendars SET error = ?2, rev = (SELECT rev + 1 FROM settings WHERE user_id = ?1) WHERE user_id = ?1 AND kind = 'external' AND deleted = 0 AND error IS NOT ?2 AND ${where}`, error, value);

/** Mail or the provider doesn't let us in any more: nothing of this account is tried until Mail says it works again. */
function accountBroken(changes: Changes, accountId: number): void {
	changes.add("UPDATE accounts SET ok = 0, lease = 0 WHERE user_id = ?1 AND account_id = ?2", accountId);
	changes.add("UPDATE sources SET lease = 0, due = ?3 WHERE user_id = ?1 AND account_id = ?2", accountId, now() + LIST_EVERY + HOUR);
	setError(changes, RECONNECT, "account_id = ?3", accountId);
}

// ---------- Lists of calendars ----------

/** An account's calendars as the provider lists them: new ones are added, renamed ones renamed, and what is gone goes here too. */
async function refreshCalendars(env: AppEnv, budget: Budget, account: AccountRow): Promise<boolean> {
	const { user_id: userId, account_id: accountId } = account;
	const at = now();
	const changes = new Changes(env, userId);
	try {
		const remote = await PROVIDERS[account.provider].calendars(calls(env, budget, userId, accountId), account.email);
		budget.queries -= 2;
		const [known, sources] = await Promise.all([
			calendarRows(env, userId, true),
			env.DB.prepare("SELECT calendar_id, remote_name, remote_color FROM sources WHERE user_id = ? AND account_id = ?").bind(userId, accountId).all<{ calendar_id: string; remote_name: string; remote_color: string }>(),
		]);
		const before = new Map(known.map((c) => [c.id, c]));
		const last = new Map(sources.results.map((s) => [s.calendar_id, s]));
		let position = Math.max(0, ...known.filter((c) => !c.deleted).map((c) => c.position));

		const rows: CalendarRow[] = [];
		const read: object[] = [];
		// The account's main calendar comes first among its new ones.
		for (const r of [...remote].sort((a, b) => Number(b.mine) - Number(a.mine))) {
			const id = await stableId(`${account.email.toLowerCase()}\n${r.remoteId}`);
			const row = before.get(id) ?? newCalendar(id, r, at);
			const was = last.get(id);
			rows.push({
				...row,
				// The provider's name and colour only count when they are new there: here they may have been changed.
				name: was && was.remote_name !== r.name ? r.name : row.name,
				color: was && was.remote_color !== r.color ? r.color : row.color,
				account_id: accountId,
				account_email: account.email,
				provider: account.provider,
				position: before.get(id)?.deleted === 0 ? row.position : ++position,
				deleted: 0,
			});
			read.push({ id, remoteId: r.remoteId, name: r.name, color: r.color, timeZone: r.timeZone, mine: r.mine });
		}
		removeCalendars(changes, at, "account_id = ?3 ->> '$.account' AND id NOT IN (SELECT value FROM json_each(?3, '$.ids'))", JSON.stringify({ account: accountId, ids: rows.map((r) => r.id) }));
		changes.putForeignCalendars(rows);
		changes.add(
			`INSERT INTO sources (user_id, calendar_id, account_id, provider, remote_id, remote_name, remote_color, time_zone, mine)
			 SELECT ?1, value ->> '$.id', ?3, ?4, value ->> '$.remoteId', value ->> '$.name', value ->> '$.color', value ->> '$.timeZone', value ->> '$.mine' FROM json_each(?2) WHERE true
			 ON CONFLICT (user_id, calendar_id) DO UPDATE SET account_id = excluded.account_id, remote_name = excluded.remote_name, remote_color = excluded.remote_color, time_zone = excluded.time_zone, mine = excluded.mine`,
			JSON.stringify(read),
			accountId,
			account.provider,
		);
		changes.add("UPDATE accounts SET lease = 0, failures = 0 WHERE user_id = ?1 AND account_id = ?2", accountId);
		return await commit(changes, budget);
	} catch (err) {
		console.error("calendar list failed", userId, accountId, String(err));
		const failed = new Changes(env, userId);
		if (err instanceof ProviderError && err.status === 401) accountBroken(failed, accountId);
		else failed.add("UPDATE accounts SET lease = 0, failures = failures + 1, due = ?3 WHERE user_id = ?1 AND account_id = ?2", accountId, at + backoff(account.failures));
		return commit(failed, budget);
	}
}

const newCalendar = (id: string, r: RemoteCalendar, at: number): CalendarRow =>
	calendarRow({ id, name: r.name, color: r.color, kind: "external", visible: r.visible, isDefault: false, alerts: r.alerts, allDayAlerts: [], position: 0, updatedAt: at });

// ---------- Events ----------

/** Reads a calendar on from where it was, page by page, as far as the budget goes. */
async function refreshSource(env: AppEnv, budget: Budget, source: SourceRow): Promise<boolean> {
	const provider = PROVIDERS[source.provider];
	const call = calls(env, budget, source.user_id, source.account_id);
	let changed = false;
	try {
		for (;;) {
			const at = now();
			if (!source.page && (!source.cursor || at - source.full_at > FULL_EVERY)) {
				Object.assign(source, { reading_full: 1, run: source.run + 1, window_from: at - PAST, window_to: at + FUTURE });
			}
			const page = await provider.page(call, remoteSource(source), { cursor: source.reading_full ? null : source.cursor, page: source.page });
			budget.events -= page.events.length + page.removed.length;
			const written = await writePage(env, budget, source, page, at);
			if (written.changed) changed = true;
			if (!written.goesOn) break;
		}
		if (source.missing_series && !source.page && budget.left && provider.series) changed = (await fetchSeries(env, budget, source, call)) || changed;
	} catch (err) {
		return (await sourceFailed(env, budget, source, err)) || changed;
	}
	return changed;
}

const remoteSource = (s: SourceRow): RemoteSource => ({ remoteId: s.remote_id, email: s.email, timeZone: s.time_zone, mine: !!s.mine, windowFrom: s.window_from, windowTo: s.window_to });

/**
 * Writes a page and how far the calendar has been read, together. `source` is changed to match. `goesOn`: there is
 * another page and the budget for it, so this run keeps the lease.
 */
async function writePage(env: AppEnv, budget: Budget, source: SourceRow, page: Page, at: number): Promise<{ changed: boolean; goesOn: boolean }> {
	const { user_id: userId, calendar_id: calendarId } = source;
	const changes = new Changes(env, userId);
	const inWindow = (e: RemoteEvent) => {
		const { startAt, endAt } = eventTimes(e, "UTC");
		return startAt < source.window_to && endAt >= source.window_from;
	};
	const removed = [...page.removed, ...page.events.filter((e) => !inWindow(e)).map((e) => e.remoteId)];
	if (removed.length) {
		const ids = JSON.stringify(removed);
		changes.clearEvents(at, "calendar_id = ?3 AND (remote_id IN (SELECT value FROM json_each(?4)) OR remote_series_id IN (SELECT value FROM json_each(?4)))", calendarId, ids);
		if (source.provider === "microsoft") changes.add("DELETE FROM remote_series WHERE user_id = ?1 AND calendar_id = ?2 AND remote_id IN (SELECT value FROM json_each(?3))", calendarId, ids);
	}

	const events = page.events.filter(inWindow);
	const series = await joinSeries(env, budget, source, page.series, events, changes, at, new Set(removed));
	if (events.some((e) => e.inherits && !series.has(e.remoteSeriesId!))) source.missing_series = 1;
	changes.putRemoteEvents(await Promise.all(events.map((e) => remoteRow(source, e, series.get(e.remoteSeriesId ?? ""), at))));

	const holidays = source.remote_id.endsWith(HOLIDAYS);
	source.page = page.next;
	const done = !page.next;
	if (done) {
		if (source.reading_full) {
			// What a whole read didn't see isn't there any more, or has left the window.
			changes.clearEvents(at, "calendar_id = ?3 AND run <> ?4", calendarId, source.run);
			changes.add("DELETE FROM remote_series WHERE user_id = ?1 AND calendar_id = ?2 AND run <> ?3", calendarId, source.run);
			source.full_at = at;
			source.reading_full = 0;
		}
		// Without a cursor the next time is a full read again.
		source.cursor = holidays ? null : page.cursor;
	}
	if (source.failures) setError(changes, null, "id = ?3", calendarId);
	source.failures = 0;
	// The calendar may have gone while its page was on its way.
	if (events.length) changes.clearEvents(at, "calendar_id = ?3 AND EXISTS (SELECT 1 FROM calendars c WHERE c.user_id = ?1 AND c.id = ?3 AND c.deleted = 1)", calendarId);

	const progress = `UPDATE sources SET cursor = ?3, page = ?4, run = ?5, reading_full = ?6, window_from = ?7, window_to = ?8, full_at = ?9, missing_series = ?10, failures = 0, lease = ?11, due = ?12 WHERE user_id = ?1 AND calendar_id = ?2`;
	const goesOn = !done && budget.enoughAfter(changes.size);
	const state = [calendarId, source.cursor, source.page, source.run, source.reading_full, source.window_from, source.window_to, source.full_at, source.missing_series, goesOn ? at + LEASE : 0, done ? at + (holidays ? HOLIDAYS_EVERY : POLL_EVERY) : at];
	if (changes.size === 1) {
		// Nothing new, the usual case: one statement.
		budget.queries--;
		await env.DB.prepare(progress).bind(userId, ...state).run();
		return { changed: false, goesOn };
	}
	changes.add(progress, ...state);
	return { changed: await commit(changes, budget), goesOn };
}

/**
 * The series that the page's events inherit from, by id. New or changed ones among `found` are stored, and the events that
 * were already here with them are written again, except those in `removed`.
 */
async function joinSeries(env: AppEnv, budget: Budget, source: SourceRow, found: Page["series"], events: RemoteEvent[], changes: Changes, at: number, removed = new Set<string>()): Promise<Map<string, SeriesFields>> {
	const ids = [...new Set([...found.map((s) => s.remoteId), ...events.flatMap((e) => (e.inherits ? [e.remoteSeriesId!] : []))])];
	if (!ids.length) return new Map();
	const { user_id: userId, calendar_id: calendarId } = source;
	budget.queries--;
	const { results } = await env.DB.prepare("SELECT remote_id, fields FROM remote_series WHERE user_id = ? AND calendar_id = ? AND remote_id IN (SELECT value FROM json_each(?))")
		.bind(userId, calendarId, JSON.stringify(ids))
		.all<{ remote_id: string; fields: string }>();
	const stored = new Map(results.map((r) => [r.remote_id, r.fields]));
	const series = new Map(results.map((r) => [r.remote_id, JSON.parse(r.fields) as SeriesFields]));
	const changed = found.filter((s) => stored.get(s.remoteId) !== JSON.stringify(s.fields)).map((s) => s.remoteId);
	for (const s of found) series.set(s.remoteId, s.fields);
	if (found.length) {
		changes.add(
			`INSERT INTO remote_series (user_id, calendar_id, remote_id, fields, run) SELECT ?1, ?2, value ->> '$.id', value ->> '$.fields', ?4 FROM json_each(?3) WHERE true
			 ON CONFLICT (user_id, calendar_id, remote_id) DO UPDATE SET fields = excluded.fields, run = excluded.run`,
			calendarId,
			JSON.stringify(found.map((s) => ({ id: s.remoteId, fields: JSON.stringify(s.fields) }))),
			source.run,
		);
	}
	if (changed.length) {
		budget.queries--;
		const rows = await eventRows(env, userId, "deleted = 0 AND calendar_id = ?2 AND inherits > 0 AND remote_series_id IN (SELECT value FROM json_each(?3))", calendarId, JSON.stringify(changed));
		changes.putRemoteEvents(rows.filter((r) => !removed.has(r.remote_id!)).flatMap((r) => inheritedRow(r, series.get(r.remote_series_id!)!, at) ?? []));
	}
	return series;
}

/** A stored event with what its series says now. */
function inheritedRow(row: EventRow, series: SeriesFields, at: number): EventRow | null {
	if (row.inherits === 1) return { ...row, uid: series.uid, updated_at: at };
	const times = timesBetween(row.start_at, row.end_at, series.allDay, series.timeZone);
	return times && eventRow({ ...base(row.id, row.calendar_id, row.series_id, at), ...fieldsOf(series), ...times }, remotePart(row));
}

/** Only the fields of an event: `allDay` and `timeZone` of the series are for its times. */
const fieldsOf = ({ allDay: _allDay, timeZone: _timeZone, ...fields }: SeriesFields): RemoteFields => fields;

/** What every external event has in common. */
const base = (id: string, calendarId: string, seriesId: string | null, at: number) =>
	({ id, calendarId, kind: "event", seriesId, rrule: null, exdates: [], originalStart: null, person: null, doneAt: null, createdAt: at, updatedAt: at }) satisfies Partial<Event>;

/** Shown until the series is known. */
const UNKNOWN: Omit<RemoteFields, "uid"> = { title: "", location: "", notes: "", url: "", color: null, alerts: [], status: "confirmed", busy: true, organizer: null, attendees: [], response: null, sequence: 0, link: null };

async function remoteRow(source: SourceRow, e: RemoteEvent, series: SeriesFields | undefined, at: number): Promise<EventRow> {
	const idOf = (remoteId: string) => stableId(`${source.calendar_id}\n${remoteId}`);
	const seriesId = e.remoteSeriesId && (await idOf(e.remoteSeriesId));
	const fields: RemoteFields = e.fields ?? (series ? fieldsOf(series) : { ...UNKNOWN, uid: e.remoteSeriesId ?? e.remoteId });
	let times = { allDay: e.allDay, start: e.start, end: e.end, timeZone: e.timeZone };
	if (e.inherits === 2 && series) {
		const { startAt, endAt } = eventTimes(e, "UTC");
		times = timesBetween(startAt, endAt, series.allDay, series.timeZone) ?? times;
	}
	return eventRow(
		{ ...base(await idOf(e.remoteId), source.calendar_id, seriesId, at), ...fields, ...(e.inherits && series ? { uid: series.uid } : {}), ...times },
		{ remote_id: e.remoteId, remote_series_id: e.remoteSeriesId, inherits: e.inherits, run: source.run },
	);
}

/** Asks for the series that no page had, a few at a time. */
async function fetchSeries(env: AppEnv, budget: Budget, source: SourceRow, call: Call): Promise<boolean> {
	const { user_id: userId, calendar_id: calendarId } = source;
	budget.queries--;
	const { results } = await env.DB.prepare(
		`SELECT DISTINCT remote_series_id AS id FROM events e WHERE user_id = ?1 AND calendar_id = ?2 AND deleted = 0 AND inherits > 0
		 AND NOT EXISTS (SELECT 1 FROM remote_series s WHERE s.user_id = ?1 AND s.calendar_id = ?2 AND s.remote_id = e.remote_series_id) LIMIT 5`,
	)
		.bind(userId, calendarId)
		.all<{ id: string }>();
	const found: Page["series"] = [];
	for (const { id } of results) {
		if (budget.calls < 1) break;
		try {
			found.push({ remoteId: id, fields: await PROVIDERS[source.provider].series!(call, remoteSource(source), id) });
		} catch (err) {
			// One that isn't there keeps its occurrences without a title, and isn't asked for again.
			if (!(err instanceof ProviderError && !err.fromMail && err.status === 404)) throw err;
			found.push({ remoteId: id, fields: { ...UNKNOWN, uid: id, allDay: false, timeZone: "UTC" } });
		}
	}
	const changes = new Changes(env, userId);
	await joinSeries(env, budget, source, found, [], changes, now());
	if (results.length < 5 && found.length === results.length) changes.add("UPDATE sources SET missing_series = 0 WHERE user_id = ?1 AND calendar_id = ?2", calendarId);
	return commit(changes, budget);
}

/** What a failure means for the calendar: start over, wait, or say that something has to be done. Its events stay. */
async function sourceFailed(env: AppEnv, budget: Budget, source: SourceRow, err: unknown): Promise<boolean> {
	const { user_id: userId, calendar_id: calendarId } = source;
	const at = now();
	const provider = PROVIDERS[source.provider].name;
	const changes = new Changes(env, userId);
	const failures = source.failures + 1;
	const { status, fromMail, message } = err instanceof ProviderError ? err : { status: 0, fromMail: true, message: String(err) };
	const wait = (due: number, reset = false) =>
		changes.add(`UPDATE sources SET failures = ?3, lease = 0, due = ?4 ${reset ? ", cursor = NULL, page = NULL, reading_full = 0" : ""} WHERE user_id = ?1 AND calendar_id = ?2`, calendarId, failures, due);

	if (status === 401) {
		accountBroken(changes, source.account_id);
	} else if (!fromMail && (status === 410 || (status === 400 && (source.cursor || source.page)))) {
		// The provider forgot where we were. At once the first time; if that keeps happening, more and more slowly.
		wait(source.failures ? at + backoff(source.failures) : at, true);
	} else {
		wait(at + backoff(source.failures));
		const passing = status === 0 || status === 429 || status >= 500 || /limit|quota/i.test(message);
		// The account or the calendar may be gone: the lists will tell.
		if (fromMail && (status === 403 || status === 404)) changes.add("UPDATE settings SET accounts_due = 0 WHERE user_id = ?1");
		else if (status === 404) changes.add("UPDATE accounts SET due = 0 WHERE user_id = ?1 AND account_id = ?2", source.account_id);
		else if (!passing) setError(changes, `${provider} doesn't let this calendar be read (${status})`, "id = ?3", calendarId);
		else if (failures >= SHOW_AFTER) setError(changes, `${provider} could not be reached; it will be tried again`, "id = ?3", calendarId);
	}
	console.error("calendar refresh failed", userId, calendarId, status, message);
	return commit(changes, budget);
}
