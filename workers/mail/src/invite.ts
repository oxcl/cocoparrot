// Calendar invitations in mails (docs/mail/API.md "Calendar invitations"): what the card shows, answering the organizer,
// and putting events into Coco Calendar. The file comes from a stranger: parsing is @coco/calendar/ics (bounded, runs
// nothing), and an answer goes out only on the user's request, only to that file's organizer.
import { describeRule, eventTimes, formatDate, fromDayNumber, dayOf, localRule, parseRule } from "@coco/calendar";
import { buildReply, MAX_ICS_BYTES, parseIcs, type Attendee, type IcsEvent, type ParsedIcs } from "@coco/calendar/ics";
import { isServiceError, type EventStatus, type InviteResponse, type Occurrence } from "@coco/calendar-sdk";
import type { Hono } from "hono";
import type { AppVars } from "./keys";
import * as P from "./providers";
import type { Env } from "./types";

const SHOWN = 20;
/** Opening a mail doesn't wait longer than this for the calendar. */
const STATUS_TIMEOUT_MS = 4000;
const RESPONSES: readonly unknown[] = ["accepted", "tentative", "declined"] satisfies InviteResponse[];
/** The methods that bring events; the others (REPLY, COUNTER, …) are answers between calendars. */
const IMPORTABLE = ["PUBLISH", "REQUEST", "ADD", "CANCEL"];

interface InviteEvent extends Pick<IcsEvent, "uid" | "sequence" | "title" | "location" | "notes" | "url" | "allDay" | "start" | "end" | "timeZone" | "rrule" | "organizer" | "attendees"> {
	repeats: boolean;
	repeatText: string | null;
	startAt: number;
	endAt: number;
	me: { email: string } | null;
	calendar: EventStatus["calendar"];
	eventId: string | null;
	response: InviteResponse | null;
	outdated: boolean;
}

export interface Invite {
	method: string;
	attachmentId: string | null;
	events: InviteEvent[];
	notes: string[];
	canRespond: boolean;
	more: number;
}

/** The account a message is in, and the address it was sent to there: the account's own, or the alias of an own domain. */
interface Me {
	accountId: number;
	accountEmail: string;
	address: string;
	google: boolean;
}

/** A message's calendar file, read. */
interface Source {
	ics: string;
	attachmentId: string | null;
	parsed: ParsedIcs;
	me: Me;
}

type Message = Parameters<typeof P.calendarFile>[3];

/** One spelling per mailbox: case never matters, and Gmail ignores dots and what follows a plus. */
function canonical(address: string, google: boolean): string {
	const email = address.trim().toLowerCase();
	const at = email.lastIndexOf("@");
	let local = email.slice(0, at);
	const domain = email.slice(at + 1).replace(/^googlemail\.com$/, "gmail.com");
	if (google || domain === "gmail.com") local = local.replace(/\+.*$/, "");
	if (domain === "gmail.com") local = local.replaceAll(".", "");
	return `${local}@${domain}`;
}
const isMe = (address: string, me: Me) => canonical(address, me.google) === canonical(me.address, me.google);

/** One plain address and nothing else: it goes into mail headers and SMTP commands. */
export const isPlainAddress = (s: string) => s.length <= 254 && /^[a-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}@[a-z0-9-]+(\.[a-z0-9-]+)+$/i.test(s);

async function loadMe(env: Env, accountId: number, msgId: string): Promise<Me | null> {
	const row = await env.DB.prepare(
		`SELECT a.email, a.provider, al.address FROM mail_accounts a LEFT JOIN mail_messages m ON m.account_id=a.id AND m.id=?
		 LEFT JOIN mail_aliases al ON al.account_id=a.id AND al.address=m.to_addr WHERE a.id=?`,
	).bind(msgId, accountId).first<{ email: string; provider: string; address: string | null }>();
	return row && { accountId, accountEmail: row.email, address: row.provider === "domain" ? (row.address ?? "") : row.email, google: row.provider === "google" };
}

async function load(env: Env, accountId: number, msgId: string, message: Message): Promise<Source | null> {
	const file = await P.calendarFile(env, accountId, msgId, message);
	const me = file && (await loadMe(env, accountId, msgId));
	if (!file || !me) return null;
	const parsed = file.ics === null
		? { method: "PUBLISH", events: [], notes: [`The calendar file is over ${MAX_ICS_BYTES / 1024 / 1024} MB and wasn't read`] }
		: parseIcs(file.ics);
	return { ics: file.ics ?? "", attachmentId: file.attachmentId, parsed, me };
}

/**
 * The event an answer is about and the attendee who gives it. Null when there is nothing to answer: no request, no organizer
 * with a usable address, "me" isn't invited or is the organizer. A request is about one event (RFC 5546), so a file with
 * several can't be answered with one tap.
 */
function answerable({ parsed, me }: Source): { event: IcsEvent; attendee: Attendee } | null {
	if (parsed.method !== "REQUEST" || new Set(parsed.events.map((e) => e.uid)).size !== 1) return null;
	const found = parsed.events.flatMap((event) => {
		const attendee = event.attendees.find((a) => isMe(a.email, me));
		return attendee && isPlainAddress(attendee.email) && event.organizer && isPlainAddress(event.organizer.email) && !isMe(event.organizer.email, me) ? [{ event, attendee }] : [];
	});
	return found.find((f) => f.event.originalStart === null) ?? found[0] ?? null;
}

/** Which time of a series an event of the file is about; null for a whole one. */
function occurrenceOf(event: IcsEvent, parsed: ParsedIcs): Occurrence | null {
	if (event.originalStart === null) return null;
	// The parser has it in the zone of the file's series, else in the event's own.
	const series = parsed.events.find((e) => e.uid === event.uid && e.originalStart === null);
	return { originalStart: event.originalStart, timeZone: (series ?? event).timeZone };
}

const repeatText = (e: IcsEvent) => {
	const rule = e.rrule ? parseRule(e.rrule) : null;
	return rule && describeRule(localRule(rule, e.allDay ? null : e.timeZone), e.start);
};

async function inTime<T>(work: Promise<T>, ms: number): Promise<T> {
	let timer: ReturnType<typeof setTimeout> | null = null;
	try {
		return await Promise.race([work, new Promise<never>((_, no) => { timer = setTimeout(() => no(new Error("no answer in time")), ms); })]);
	} finally {
		clearTimeout(timer);
	}
}

/** The card. `answer` is one just given, for a calendar that couldn't record it (or, declined, no longer has the event). */
async function describe(env: Env, userId: number, source: Source, answer?: { event: IcsEvent; response: InviteResponse; note?: string }): Promise<Invite> {
	const { parsed, me } = source;
	const series = new Set(parsed.events.filter((e) => e.originalStart === null).map((e) => e.uid));
	// A changed occurrence is part of its series, which is what the card is about.
	const events = parsed.events.filter((e) => e.originalStart === null || !series.has(e.uid));
	const shown = events.slice(0, SHOWN);
	let statuses: EventStatus[] = [];
	try {
		const asked = shown.map((e) => ({ uid: e.uid, sequence: e.sequence, occurrence: occurrenceOf(e, parsed) }));
		if (asked.length) statuses = await inTime(env.CALENDAR.eventStatus(userId, asked), STATUS_TIMEOUT_MS);
	} catch (e) {
		console.error("calendar status failed", e);
	}
	return {
		method: parsed.method,
		attachmentId: source.attachmentId,
		events: shown.map((e, i) => {
			const status = statuses[i];
			// An answer for one time of a series isn't one for the other times in the file.
			const answered = answer && (e.originalStart === null || e === answer.event) ? answer.response : null;
			const mine = e.attendees.find((a) => isMe(a.email, me));
			return {
				uid: e.uid, sequence: e.sequence, title: e.title, location: e.location, notes: e.notes, url: e.url,
				allDay: e.allDay, start: e.start, end: e.end, timeZone: e.timeZone,
				rrule: e.rrule, repeats: e.rrule !== null, repeatText: repeatText(e),
				organizer: e.organizer, attendees: e.attendees.map((a) => ({ ...a, self: a === mine })),
				...eventTimes(e, "UTC"),
				me: mine ? { email: mine.email } : null,
				calendar: status?.calendar ?? null, eventId: status?.eventId ?? null,
				response: answered ?? status?.response ?? null,
				outdated: status?.outdated ?? false,
			};
		}),
		notes: answer?.note ? [...parsed.notes, answer.note] : parsed.notes,
		canRespond: answerable(source) !== null,
		more: events.length - shown.length,
	};
}

/** The `invite` of a message that has just been read; null without a calendar file. Never keeps a message from opening. */
export async function inviteOf(env: Env, userId: number, accountId: number, msgId: string, message: Message): Promise<Invite | null> {
	try {
		const source = await load(env, accountId, msgId, message);
		return source && (await describe(env, userId, source));
	} catch (e) {
		console.error("reading the invitation failed", e);
		return null;
	}
}

const ANSWERED: Record<InviteResponse, string> = { accepted: "Accepted", tentative: "Tentatively accepted", declined: "Declined" };

/** The mail for people (and calendars that don't read the calendar part). */
function replyText(event: IcsEvent, attendee: Attendee, response: InviteResponse): { subject: string; text: string } {
	const title = event.title || "(no title)";
	const date = formatDate("gregorian", fromDayNumber("gregorian", dayOf(event.start)));
	const when = event.allDay ? date : `${date}, ${event.start.slice(11)} (${event.timeZone})`;
	const who = attendee.name ? `${attendee.name} <${attendee.email}>` : attendee.email;
	const repeats = repeatText(event);
	return { subject: `${ANSWERED[response]}: ${title.slice(0, 200)}`, text: [`${who} has ${ANSWERED[response].toLowerCase()} this invitation:`, "", title, when, ...(repeats ? [repeats] : []), ""].join("\n") };
}

export function inviteRoutes(app: Hono<{ Bindings: Env; Variables: AppVars }>) {
	/** The message's calendar file, or the error to send. The answers show the message, so they need `read` as well. */
	const source = async (c: { env: Env; req: { param(name: "account" | "id"): string } }, p: AppVars["p"]): Promise<Source | { error: string; status: 403 | 404 }> => {
		if (!p.scopes.has("read")) return { error: "this login/key lacks the 'read' permission", status: 403 };
		const accountId = Number(c.req.param("account")), id = c.req.param("id");
		return (await load(c.env, accountId, id, await P.readMessage(c.env, accountId, id))) ?? { error: "this message has no calendar file", status: 404 };
	};
	/** A failure of the calendar worker, as ours: its 401 is about the provider's account, not about this caller. */
	const statusOf = (status: number) => (status >= 400 && status < 600 && status !== 401 ? status : 502) as 502;

	app.post("/api/messages/:account/:id/invite/respond", async (c) => {
		const { response } = await c.req.json<{ response?: InviteResponse }>().catch(() => ({ response: undefined }));
		if (!response || !RESPONSES.includes(response)) return c.json({ error: "response must be accepted, tentative or declined" }, 400);
		const s = await source(c, c.get("p"));
		if ("error" in s) return c.json({ error: s.error }, s.status);
		const target = answerable(s);
		if (!target) return c.json({ error: "this message has no invitation for this account to answer" }, 400);
		const { event, attendee } = target;
		const userId = c.get("identity").userId;

		// The provider's calendar, if it has the event, tells the organizer itself.
		try {
			const r = await c.env.CALENDAR.respondExternal(userId, s.me.accountId, event.uid, occurrenceOf(event, s.parsed), response);
			if (isServiceError(r)) {
				// 403 and 404: this user has no such calendar. Anything else may pass, and answering twice would confuse.
				if (r.status !== 403 && r.status !== 404) return c.json({ error: r.error }, statusOf(r.status));
			} else if (r.handled) return c.json(await describe(c.env, userId, s, { event, response }));
		} catch (e) {
			console.error("calendar worker unavailable, answering by mail", e);
		}

		await P.sendCalendar(c.env, { id: s.me.accountId, email: s.me.accountEmail }, {
			from: s.me.address, to: event.organizer!.email, ...replyText(event, attendee, response),
			calendar: {
				method: "REPLY",
				text: buildReply(event, attendee, response, { prodId: "-//Coco//Coco Mail//EN", series: event.originalStart === null ? undefined : s.parsed.events.find((e) => e.originalStart === null) }),
			},
		});

		// The answer is out: what fails from here on is only told.
		let note: string | undefined;
		try {
			const r = await c.env.CALENDAR.importIcs(userId, s.ics, { response });
			if (isServiceError(r) && r.status !== 403) note = `The answer was sent, but Coco Calendar couldn't be updated: ${r.error}`;
		} catch (e) {
			console.error("calendar import after an answer failed", e);
			note = "The answer was sent, but Coco Calendar couldn't be reached";
		}
		return c.json(await describe(c.env, userId, s, { event, response, note }));
	});

	app.post("/api/messages/:account/:id/invite/import", async (c) => {
		const s = await source(c, c.get("p"));
		if ("error" in s) return c.json({ error: s.error }, s.status);
		if (!IMPORTABLE.includes(s.parsed.method) || !s.parsed.events.length) return c.json({ error: "this calendar file has no events to add" }, 400);
		const userId = c.get("identity").userId;
		let r: Awaited<ReturnType<Env["CALENDAR"]["importIcs"]>>;
		try {
			r = await c.env.CALENDAR.importIcs(userId, s.ics, {});
		} catch (e) {
			console.error("calendar import failed", e);
			return c.json({ error: "Coco Calendar can't be reached" }, 502);
		}
		if (isServiceError(r)) return c.json({ error: r.error }, statusOf(r.status));
		return c.json(await describe(c.env, userId, s));
	});
}
