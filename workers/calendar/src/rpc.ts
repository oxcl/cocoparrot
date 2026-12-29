// For Coco's other workers, over service bindings: they have authenticated the user and pass the id.
import { WorkerEntrypoint } from "cloudflare:workers";
import { isOccurrence, zonedToEpoch } from "@coco/calendar";
import type { CalendarServiceMethods, EventStatus, InviteResponse, Occurrence, ServiceError } from "@coco/calendar-sdk";
import type { McpMessage, McpServiceMethods } from "@coco/worker-kit";
import { birthdays } from "./birthdays";
import { importEvents, readIcs } from "./ics";
import { APP, HttpError, now, type AppEnv } from "./lib";
import { answerMcp } from "./mcp";
import { pills } from "./pills";
import { refreshProduct, type Product } from "./products";
import { pushToUser, syncPush } from "./push";
import { google } from "./providers/google";
import { isResponse, replacingRow, respondInAccount, startInSeries } from "./respond";
import { getSettings } from "./settings";
import type { EventRow } from "./store";

const NO_ACCESS: ServiceError = { error: "This user doesn't have Coco Calendar", status: 403 };

async function mayUse(env: AppEnv, userId: number): Promise<boolean> {
	const [user] = await env.AUTH.getUsers([userId]);
	return !!user && !user.disabled && user.apps.includes(APP);
}

type StatusRow = Pick<
	EventRow,
	"id" | "uid" | "response" | "sequence" | "end_at" | "calendar_id" | "all_day" | "starts" | "time_zone" | "rrule" | "exdates" | "original_start" | "remote_id"
> & { name: string; kind: "own" | "external" };

type Asked = Parameters<CalendarServiceMethods["eventStatus"]>[1][number];

const none = (uid: string): EventStatus => ({ uid, eventId: null, calendar: null, response: null, outdated: false });
const answerOf = (rows: StatusRow[]): InviteResponse | null => rows.map((r) => r.response).find(isResponse) ?? null;
const inCalendar = (uid: string, row: StatusRow, response: InviteResponse | null, outdated: boolean): EventStatus => ({
	uid,
	eventId: row.id,
	calendar: { id: row.calendar_id, name: row.name, external: row.kind === "external" },
	response,
	outdated,
});

/** A whole event. `rows`: those of its UID, the calendar to show first. */
function wholeStatus(rows: StatusRow[], { uid, sequence }: Asked, at: number): EventStatus {
	if (!rows.length) return none(uid);
	const there = rows.filter((r) => r.calendar_id === rows[0].calendar_id);
	const external = rows[0].kind === "external";
	// A provider's series is here as single occurrences: the next one is the one to open.
	const event = (external && there.find((r) => r.end_at >= at)) || there[0];
	return inCalendar(uid, event, answerOf([event, ...rows]), !external && sequence > event.sequence);
}

/** One occurrence of a series: in our own calendars if they have something to say about it, else in a provider's. */
function occurrenceStatus(rows: StatusRow[], asked: Asked, occurrence: Occurrence, at: number): EventStatus {
	const { uid, sequence } = asked;
	const own = rows.filter((r) => r.kind === "own");
	const replacing = replacingRow(own, occurrence);
	if (replacing) return inCalendar(uid, replacing, answerOf([replacing]), sequence > replacing.sequence);
	const series = own.find((r) => r.original_start === null && r.rrule);
	if (series) {
		const start = startInSeries(occurrence, series);
		// Only the start and the rule say which times a series has.
		const event = { rrule: series.rrule, allDay: !!series.all_day, start: series.starts, end: series.starts, timeZone: series.time_zone, exdates: [] };
		if (isOccurrence(event, start)) {
			if ((JSON.parse(series.exdates) as string[]).includes(start)) return none(uid);
			// The file says something about this time that isn't stored yet, unless it is older than the series.
			return inCalendar(uid, series, answerOf([series]), sequence >= series.sequence);
		}
	}
	const external = rows.filter((r) => r.kind === "external");
	if (!external.length) return none(uid);
	// By what its id says (also moved ones), else by where it is.
	const found =
		external.find((r) => google.isInstance!(r.remote_id!, occurrence)) ??
		external.find((r) => (occurrence.originalStart.length === 10 ? r.starts === occurrence.originalStart : !r.all_day && zonedToEpoch(r.starts, r.time_zone) === zonedToEpoch(occurrence.originalStart, occurrence.timeZone)));
	// The provider keeps its calendar up to date: without that time, the series is still what there is to open.
	return found ? inCalendar(uid, found, answerOf([found]), false) : { ...wholeStatus(external, asked, at), response: null };
}

/** The MCP server for Coco Assistant (contract: @coco/worker-kit). */
export class McpService extends WorkerEntrypoint<AppEnv> implements McpServiceMethods {
	async answer(userId: number, message: unknown): Promise<McpMessage | null> {
		if (await mayUse(this.env, userId)) return answerMcp(this.env, userId, message);
		return { jsonrpc: "2.0", id: (message as { id?: unknown } | null)?.id ?? null, error: { code: -32000, message: NO_ACCESS.error } };
	}
}

/** What Coco Mail does with the calendar, and what Coco Birthday and Coco Pills tell it (contract: @coco/calendar-sdk). */
export class CalendarService extends WorkerEntrypoint<AppEnv> implements CalendarServiceMethods {
	async birthdaysChanged(userId: number): Promise<void> {
		await this.productChanged(userId, birthdays);
	}

	async pillsChanged(userId: number): Promise<void> {
		await this.productChanged(userId, pills);
	}

	async eventStatus(userId: number, events: Asked[]): Promise<EventStatus[]> {
		if (!events.length || !(await mayUse(this.env, userId))) return events.map((e) => none(e.uid));
		// In the order the views choose from doubles; whole events before the ones that replace an occurrence.
		const { results } = await this.env.DB.prepare(
			`SELECT e.id, e.uid, e.response, e.sequence, e.end_at, e.calendar_id, e.all_day, e.starts, e.time_zone, e.rrule, e.exdates, e.original_start, e.remote_id, c.name, c.kind
			 FROM calendar_events e JOIN calendar_calendars c ON c.user_id = e.user_id AND c.id = e.calendar_id
			 WHERE e.user_id = ?1 AND e.deleted = 0 AND c.deleted = 0 AND c.kind IN ('own', 'external') AND e.uid IN (SELECT value FROM json_each(?2))
			 ORDER BY c.kind = 'own' DESC, c.position, e.original_start IS NOT NULL, e.start_at`,
		)
			.bind(userId, JSON.stringify(events.map((e) => e.uid)))
			.all<StatusRow>();
		const at = now();
		return events.map((asked) => {
			const rows = results.filter((r) => r.uid === asked.uid);
			return asked.occurrence ? occurrenceStatus(rows, asked, asked.occurrence, at) : wholeStatus(rows, asked, at);
		});
	}

	async importIcs(userId: number, ics: string, options: { response?: InviteResponse }): Promise<{ events: EventStatus[] } | ServiceError> {
		return this.attempt(userId, async () => {
			const { timeZone } = await getSettings(this.env, userId);
			const file = readIcs(ics, timeZone);
			const done = await importEvents(this.env, userId, file, { response: options.response });
			if (done.created || done.updated || done.removed) this.tellPhones(userId);
			// A changed occurrence is part of its series when the file has that.
			const series = new Set(file.events.filter((e) => e.originalStart === null).map((e) => e.uid));
			const asked = file.events
				.filter((e) => e.originalStart === null || !series.has(e.uid))
				.map((e) => ({ uid: e.uid, sequence: e.sequence, occurrence: e.originalStart === null ? null : { originalStart: e.originalStart, timeZone: e.timeZone } }));
			return { events: await this.eventStatus(userId, asked) };
		});
	}

	async respondExternal(userId: number, accountId: number, uid: string, occurrence: Occurrence | null, response: InviteResponse): Promise<{ handled: boolean } | ServiceError> {
		return this.attempt(userId, async () => {
			if (!isResponse(response)) throw new HttpError(400, "response must be accepted, tentative or declined");
			await getSettings(this.env, userId);
			const handled = await respondInAccount(this.env, userId, accountId, uid, occurrence, response);
			if (handled) this.tellPhones(userId);
			return { handled };
		});
	}

	/** Runs `work` for a user who may use the calendar; what goes wrong for them comes back as a value. */
	private async attempt<T>(userId: number, work: () => Promise<T>): Promise<T | ServiceError> {
		if (!(await mayUse(this.env, userId))) return NO_ACCESS;
		try {
			return await work();
		} catch (err) {
			if (err instanceof HttpError) return { error: err.message, status: err.status };
			throw err;
		}
	}

	private async productChanged(userId: number, product: Product): Promise<void> {
		if (await refreshProduct(this.env, userId, product, true)) await pushToUser(this.env, userId, syncPush);
	}

	private tellPhones(userId: number): void {
		this.ctx.waitUntil(pushToUser(this.env, userId, syncPush).catch((err) => console.error("sync push failed", String(err))));
	}
}
