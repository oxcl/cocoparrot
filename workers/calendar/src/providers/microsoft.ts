// Outlook calendars through Microsoft Graph v1.0, over Coco Mail. https://learn.microsoft.com/graph/api/resources/event
//
// calendarView/delta gives an occurrence of a series as bare times and the series itself (`seriesMaster`) as an entry of
// its own, maybe on another page; src/refresh.ts puts the two together.
import { isTimeZone, zonedToEpoch } from "@coco/calendar";
import type { InviteResponse } from "@coco/calendar-sdk";
import { MAX_ATTENDEES, MAX_LOCATION, MAX_NOTES, MAX_TITLE, type AttendeeStatus } from "../model";
import { alertsAt, clip, hexColor, items, lookedUp, oneLine, startsAs, timesBetween, webUrl, type Json, type Page, type Provider, type RemoteCalendar, type RemoteFields, type RemoteSource, type SeriesFields } from "./types";

/** Smaller than Google's: every entry has the whole body of the event. */
const PAGE_SIZE = 100;
const PREFER = `outlook.timezone="UTC", outlook.body-content-type="text", odata.maxpagesize=${PAGE_SIZE}`;
/** calendarColor names, for calendars without a hexColor. */
const COLORS: Record<string, string> = {
	lightBlue: "#a6d1f5", lightGreen: "#87d28e", lightOrange: "#fcab73", lightGray: "#c0c0c0", lightYellow: "#f3dc65", lightTeal: "#4adacc", lightPink: "#ff8bcb", lightBrown: "#c59d7b", lightRed: "#f88c9b",
}; // prettier-ignore
const DEFAULT_COLOR = "#0078d4";

/** The user's own answer; "none" and "organizer" are no answers to an invitation. */
const RESPONSES: Record<string, AttendeeStatus> = { accepted: "accepted", tentativelyAccepted: "tentative", declined: "declined", notResponded: "needs-action" };
const ANSWERS: Record<InviteResponse, string> = { accepted: "accept", tentative: "tentativelyAccept", declined: "decline" };

const id = (v: string) => encodeURIComponent(v);

/** Graph's dateTimeTimeZone in UTC ("2026-12-24T17:30:00.0000000"), epoch ms. */
const utc = (v: Json | undefined) => Date.parse(`${String(v?.dateTime ?? "").slice(0, 19)}Z`);

const zoneOf = (e: Json) => (typeof e.originalStartTimeZone === "string" && isTimeZone(e.originalStartTimeZone) ? e.originalStartTimeZone : "UTC");

/**
 * The UID the invitation had in the mail. Exchange wraps one from another program into its own hexadecimal form
 * ([MS-OXCICAL] 2.1.3.1.1.20.26): "vCal-Uid", 1 as four bytes, then the UID.
 */
export function originalUid(uid: string): string {
	const m = /^040000008200E00074C5B7101A82E008[0-9A-F]*?7643616C2D55696401000000((?:[0-9A-F]{2})+)$/i.exec(uid);
	if (!m) return uid;
	const bytes = Uint8Array.from(m[1].match(/../g)!, (h) => parseInt(h, 16));
	return new TextDecoder().decode(bytes).replace(/\0+$/, "") || uid;
}

/** The other way round: what Exchange may have made of a UID. */
function outlookUid(uid: string): string {
	const bytes = [...new TextEncoder().encode("vCal-Uid"), 1, 0, 0, 0, ...new TextEncoder().encode(uid), 0];
	const size = [0, 8, 16, 24].map((shift) => (bytes.length >> shift) & 255);
	return `040000008200E00074C5B7101A82E008${"0".repeat(40)}${[...size, ...bytes].map((b) => b.toString(16).padStart(2, "0")).join("").toUpperCase()}`;
}

function toFields(e: Json, source: Pick<RemoteSource, "email" | "mine">): RemoteFields {
	const me = source.email.toLowerCase();
	const response = source.mine ? (RESPONSES[e.responseStatus?.response] ?? null) : null;
	const attendees = items(e.attendees)
		.slice(0, MAX_ATTENDEES)
		.map((a) => {
			const email = oneLine(a.emailAddress?.address, 320);
			const self = email.toLowerCase() === me;
			return { name: oneLine(a.emailAddress?.name, 200), email, status: (self && response) || (RESPONSES[a.status?.response] ?? "needs-action"), self };
		});
	const organizer = e.organizer?.emailAddress;
	return {
		uid: originalUid(oneLine(e.iCalUId, 1000)) || String(e.id),
		title: oneLine(e.subject, MAX_TITLE),
		location: clip(e.location?.displayName, MAX_LOCATION),
		notes: clip(e.body?.content, MAX_NOTES),
		url: webUrl(e.onlineMeeting?.joinUrl) || webUrl(e.onlineMeetingUrl),
		color: null,
		alerts: e.isReminderOn ? alertsAt([e.reminderMinutesBeforeStart]) : [],
		status: e.isCancelled ? "cancelled" : e.showAs === "tentative" ? "tentative" : "confirmed",
		busy: e.showAs !== "free" && e.showAs !== "workingElsewhere",
		organizer: organizer?.address ? { name: oneLine(organizer.name, 200), email: oneLine(organizer.address, 320) } : null,
		attendees,
		response,
		// Graph doesn't say which version of an invitation it has.
		sequence: 0,
		link: webUrl(e.webLink) || null,
	};
}

/** How far from its original start an occurrence is looked for: Graph lists instances by where they are now. */
const MOVED_MS = 45 * 86_400_000;

const toSeries = (e: Json, source: RemoteSource): SeriesFields => ({ ...toFields(e, source), allDay: e.isAllDay === true, timeZone: zoneOf(e) });

export const microsoft: Provider = {
	name: "Microsoft",

	async calendars(call, email) {
		const out: RemoteCalendar[] = [];
		let path: string | null = "me/calendars?$top=100";
		while (path) {
			const body = (await call({ method: "GET", path })) as Json | null;
			for (const c of items(body?.value)) {
				if (typeof c.id !== "string") continue;
				out.push({
					remoteId: c.id,
					name: oneLine(c.name, 100) || "Calendar",
					color: hexColor(c.hexColor, COLORS[c.color] ?? DEFAULT_COLOR),
					visible: true,
					timeZone: "UTC",
					mine: c.isDefaultCalendar === true || String(c.owner?.address ?? email).toLowerCase() === email.toLowerCase(),
					// Every event says itself whether it reminds.
					alerts: [],
				});
			}
			path = typeof body?.["@odata.nextLink"] === "string" ? body["@odata.nextLink"] : null;
		}
		return out;
	},

	async page(call, source, { cursor, page }): Promise<Page> {
		const window = new URLSearchParams({ startDateTime: new Date(source.windowFrom).toISOString(), endDateTime: new Date(source.windowTo).toISOString() });
		const body = (await call({ method: "GET", path: page ?? cursor ?? `me/calendars/${id(source.remoteId)}/calendarView/delta?${window}`, headers: { prefer: PREFER } })) as Json | null;
		const out: Page = {
			events: [],
			series: [],
			removed: [],
			next: typeof body?.["@odata.nextLink"] === "string" ? body["@odata.nextLink"] : null,
			cursor: typeof body?.["@odata.deltaLink"] === "string" ? body["@odata.deltaLink"] : null,
		};
		for (const e of items(body?.value)) {
			if (typeof e.id !== "string") continue;
			if (e["@removed"]) out.removed.push(e.id);
			else if (e.type === "seriesMaster") out.series.push({ remoteId: e.id, fields: toSeries(e, source) });
			else {
				const bare = e.type === "occurrence";
				// Whether a bare one is all day only its series says.
				const times = timesBetween(utc(e.start), utc(e.end), !bare && e.isAllDay === true, zoneOf(e));
				const remoteSeriesId = typeof e.seriesMasterId === "string" ? e.seriesMasterId : null;
				if (times) out.events.push({ remoteId: e.id, remoteSeriesId, ...times, inherits: bare ? 2 : remoteSeriesId ? 1 : 0, fields: bare ? null : toFields(e, source) });
				else out.removed.push(e.id);
			}
		}
		return out;
	},

	async series(call, source, remoteId) {
		return toSeries((await call({ method: "GET", path: `me/events/${id(remoteId)}`, headers: { prefer: PREFER } })) as Json, source);
	},

	async find(call, uid) {
		const either = [uid, outlookUid(uid)].map((u) => `iCalUId eq '${u.replace(/'/g, "''")}'`).join(" or ");
		const filter = new URLSearchParams({ $filter: either, $top: "1", $select: "id,seriesMasterId,responseStatus" });
		const [event] = items(((await call({ method: "GET", path: `me/events?${filter}` })) as Json | null)?.value);
		// Not one of the user's own making, which can't be answered.
		return event && RESPONSES[event.responseStatus?.response] ? { calendar: "", event: String(event.seriesMasterId ?? event.id) } : null;
	},

	async instance(call, _calendar, series, occurrence) {
		const at = zonedToEpoch(occurrence.originalStart, occurrence.timeZone);
		const window = new URLSearchParams({ startDateTime: new Date(at - MOVED_MS).toISOString(), endDateTime: new Date(at + MOVED_MS).toISOString(), $select: "id,originalStart", $top: "100" });
		let path: string | null = `me/events/${id(series)}/instances?${window}`;
		while (path) {
			const body: Json | null = await lookedUp(call({ method: "GET", path, headers: { prefer: PREFER } }));
			// An all-day one starts at midnight of some zone: the nearest date is its date.
			const found = items(body?.value).find((e) => {
				const original = Date.parse(e.originalStart);
				return Number.isFinite(original) && startsAs(occurrence, new Date(original + 43_200_000 - 1).toISOString().slice(0, 10), original);
			});
			if (found) return String(found.id);
			path = typeof body?.["@odata.nextLink"] === "string" ? body["@odata.nextLink"] : null;
		}
		return null;
	},

	async respond(call, _calendar, event, _email, response) {
		await call({ method: "POST", path: `me/events/${id(event)}/${ANSWERS[response]}`, body: { sendResponse: true } });
		return true;
	},
};
