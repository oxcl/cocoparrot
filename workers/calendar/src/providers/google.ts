// Google Calendar API v3, over Coco Mail. https://developers.google.com/workspace/calendar/api/v3/reference
import { isTimeZone, zonedToEpoch } from "@coco/calendar";
import type { InviteResponse, Occurrence } from "@coco/calendar-sdk";
import { isDate, MAX_ATTENDEES, MAX_LOCATION, MAX_NOTES, MAX_TITLE, type AttendeeStatus } from "../model";
import { alertsAt, clip, hexColor, items, lookedUp, oneLine, ProviderError, startsAs, timesBetween, webUrl, type Json, type Page, type Provider, type RemoteCalendar, type RemoteEvent, type RemoteFields, type RemoteSource, type RemoteTimes } from "./types";

/**
 * Events per page. Google allows 2500, but one page has to be read, compared and written within the CPU time of one run
 * of the worker; a run that dies halfway through a page would never get past it.
 */
const PAGE_SIZE = 250;
/** The calendar Google makes of the birthdays of contacts: Coco Birthday has those. */
const CONTACT_BIRTHDAYS = "#contacts@group.v.calendar.google.com";
const DEFAULT_COLOR = "#4285f4";
/** An event's `colorId` (the API's colors.get, the same for everyone). */
const EVENT_COLORS: Record<string, string> = {
	1: "#a4bdfc", 2: "#7ae7bf", 3: "#dbadff", 4: "#ff887c", 5: "#fbd75b", 6: "#ffb878", 7: "#46d6db", 8: "#e1e1e1", 9: "#5484ed", 10: "#51b749", 11: "#dc2127",
}; // prettier-ignore

const EVENT_FIELDS =
	"id,status,htmlLink,summary,description,location,colorId,organizer(email,displayName),start,end,recurringEventId,transparency,iCalUID,sequence,attendees(email,displayName,self,responseStatus),hangoutLink,conferenceData(entryPoints(entryPointType,uri)),reminders,birthdayProperties(contact)";

const RESPONSES: Record<string, AttendeeStatus> = { accepted: "accepted", tentative: "tentative", declined: "declined", needsAction: "needs-action" };

/** Google's descriptions may be HTML; ours are text. */
function plainText(v: unknown): string {
	if (typeof v !== "string") return "";
	const s = v.slice(0, MAX_NOTES * 4);
	if (!/<\/?[a-z][^<>]*>|&[a-z#0-9]+;/i.test(s)) return clip(s, MAX_NOTES);
	const entities: Record<string, string> = { amp: "&", lt: "<", gt: ">", quot: '"', nbsp: " ", "#39": "'" };
	return clip(
		s
			.replace(/<br\s*\/?>|<\/(?:p|div|li|h[1-6])>/gi, "\n")
			.replace(/<\/?[a-z][^<>]*>/gi, "")
			.replace(/&(amp|lt|gt|quot|nbsp|#39);/g, (_, name: string) => entities[name]),
		MAX_NOTES,
	);
}

const isSelf = (a: Json, source: Pick<RemoteSource, "email" | "mine">) => (source.mine && a.self === true) || String(a.email ?? "").toLowerCase() === source.email.toLowerCase();

function toFields(e: Json, source: RemoteSource): RemoteFields {
	const attendees = items(e.attendees)
		.slice(0, MAX_ATTENDEES)
		.map((a) => ({ name: oneLine(a.displayName, 200), email: oneLine(a.email, 320), status: RESPONSES[a.responseStatus] ?? ("needs-action" as const), self: isSelf(a, source) }));
	const video = items(e.conferenceData?.entryPoints).find((p) => p.entryPointType === "video");
	const overrides = items(e.reminders?.overrides).filter((r) => r.method === "popup");
	return {
		uid: oneLine(e.iCalUID, 1000) || String(e.id),
		title: oneLine(e.summary, MAX_TITLE),
		location: clip(e.location, MAX_LOCATION),
		notes: plainText(e.description),
		url: webUrl(e.hangoutLink) || webUrl(video?.uri),
		color: EVENT_COLORS[e.colorId] ?? null,
		alerts: e.reminders?.useDefault === false ? alertsAt(overrides.map((r) => r.minutes)) : null,
		status: e.status === "tentative" ? "tentative" : "confirmed",
		busy: e.transparency !== "transparent",
		organizer: e.organizer?.email ? { name: oneLine(e.organizer.displayName, 200), email: oneLine(e.organizer.email, 320) } : null,
		attendees,
		response: attendees.find((a) => a.self)?.status ?? null,
		sequence: Number.isInteger(e.sequence) && e.sequence >= 0 ? e.sequence : 0,
		link: webUrl(e.htmlLink) || null,
	};
}

function toTimes(e: Json, source: RemoteSource): RemoteTimes | null {
	const { date, dateTime, timeZone } = (e.start ?? {}) as Json;
	const zone = [timeZone, source.timeZone].find((z) => typeof z === "string" && isTimeZone(z)) ?? "UTC";
	if (isDate(date)) return isDate(e.end?.date) && e.end.date > date ? { allDay: true, start: date, end: e.end.date, timeZone: zone } : null;
	return timesBetween(Date.parse(dateTime), Date.parse(e.end?.dateTime), false, zone);
}

/** An event of the list, or the id of one that isn't there (any more). */
function toEvent(e: Json, source: RemoteSource): RemoteEvent | string {
	const times = e.status === "cancelled" || e.birthdayProperties?.contact ? null : toTimes(e, source);
	if (!times) return String(e.id);
	return { remoteId: String(e.id), remoteSeriesId: e.recurringEventId ? String(e.recurringEventId) : null, ...times, inherits: 0, fields: toFields(e, source) };
}

const eventsPath = (calendar: string, params: Record<string, string>) => `calendars/${encodeURIComponent(calendar)}/events?${new URLSearchParams(params)}`;

const eventPath = (calendar: string, event: string) => `calendars/${encodeURIComponent(calendar)}/events/${encodeURIComponent(event)}`;

/** An instance's id is its series' and the original start: `abc_20270112T120000Z`, `abc_20270112` for all-day. */
function isInstance(remoteId: string, occurrence: Occurrence): boolean {
	const m = /_(\d{4})(\d{2})(\d{2})(?:T(\d{2})(\d{2})(\d{2})Z)?$/.exec(remoteId);
	if (!m) return false;
	const date = `${m[1]}-${m[2]}-${m[3]}`;
	return startsAs(occurrence, m[4] ? null : date, m[4] ? Date.parse(`${date}T${m[4]}:${m[5]}:${m[6]}Z`) : NaN);
}

export const google: Provider = {
	name: "Google",

	async calendars(call) {
		const out: RemoteCalendar[] = [];
		let pageToken = "";
		do {
			const params = new URLSearchParams({ maxResults: "250", ...(pageToken ? { pageToken } : {}) });
			const body = (await call({ method: "GET", path: `users/me/calendarList?${params}` })) as Json | null;
			for (const c of items(body?.items)) {
				if (c.hidden || c.deleted || typeof c.id !== "string" || c.id.endsWith(CONTACT_BIRTHDAYS)) continue;
				out.push({
					remoteId: c.id,
					name: oneLine(c.summaryOverride ?? c.summary, 100) || c.id.slice(0, 100),
					color: hexColor(c.backgroundColor, DEFAULT_COLOR),
					visible: c.selected === true,
					timeZone: typeof c.timeZone === "string" && isTimeZone(c.timeZone) ? c.timeZone : "UTC",
					mine: c.primary === true,
					alerts: alertsAt(items(c.defaultReminders).filter((r) => r.method === "popup").map((r) => r.minutes)),
				});
			}
			pageToken = typeof body?.nextPageToken === "string" ? body.nextPageToken : "";
		} while (pageToken);
		return out;
	},

	async page(call, source, { cursor, page }): Promise<Page> {
		const iso = (at: number) => new Date(at).toISOString();
		const body = (await call({
			method: "GET",
			path: eventsPath(source.remoteId, {
				singleEvents: "true",
				maxResults: String(PAGE_SIZE),
				fields: `nextPageToken,nextSyncToken,items(${EVENT_FIELDS})`,
				// A syncToken already stands for the window it began with, and Google refuses both together.
				...(cursor ? { syncToken: cursor } : { timeMin: iso(source.windowFrom), timeMax: iso(source.windowTo) }),
				...(page ? { pageToken: page } : {}),
			}),
		})) as Json | null;
		const read = items(body?.items).map((e) => toEvent(e, source));
		return {
			events: read.filter((e): e is RemoteEvent => typeof e !== "string"),
			series: [],
			removed: read.filter((e): e is string => typeof e === "string"),
			next: typeof body?.nextPageToken === "string" ? body.nextPageToken : null,
			cursor: typeof body?.nextSyncToken === "string" ? body.nextSyncToken : null,
		};
	},

	async find(call, uid) {
		const body = (await call({ method: "GET", path: eventsPath("primary", { iCalUID: uid, maxResults: "10", fields: "items(id,recurringEventId,status)" }) })) as Json | null;
		const found = items(body?.items).filter((e) => e.status !== "cancelled");
		const event = found.find((e) => !e.recurringEventId) ?? found[0];
		return event ? { calendar: "primary", event: String(event.id) } : null;
	},

	isInstance,

	async instance(call, calendar, series, occurrence) {
		const { originalStart, timeZone } = occurrence;
		const start = originalStart.length === 10 ? originalStart : new Date(zonedToEpoch(originalStart, timeZone)).toISOString();
		const params = new URLSearchParams({ originalStart: start, fields: "items(id,status,originalStartTime)" });
		const body = await lookedUp(call({ method: "GET", path: `${eventPath(calendar, series)}/instances?${params}` }));
		const found = items(body?.items).find((e) => e.status !== "cancelled" && startsAs(occurrence, e.originalStartTime?.date ?? null, Date.parse(e.originalStartTime?.dateTime)));
		return found ? String(found.id) : null;
	},

	async respond(call, calendar, event, email, response: InviteResponse) {
		const path = eventPath(calendar, event);
		for (let attempt = 0; ; attempt++) {
			const e = (await call({ method: "GET", path })) as Json;
			// The list is replaced as a whole, so it goes back as it came, with the user's own entry changed.
			const attendees = items(e.attendees);
			const me = attendees.find((a) => isSelf(a, { email, mine: calendar === "primary" || calendar.toLowerCase() === email.toLowerCase() }));
			if (!me) return false;
			me.responseStatus = response;
			try {
				await call({ method: "PATCH", path: `${path}?sendUpdates=all`, body: { attendees, ...(e.attendeesOmitted ? { attendeesOmitted: true } : {}) }, headers: e.etag ? { "if-match": e.etag } : {} });
				return true;
			} catch (err) {
				// Someone else changed the event in between: read it again, once.
				if (!(err instanceof ProviderError && err.status === 412 && attempt === 0)) throw err;
			}
		}
	},
};
