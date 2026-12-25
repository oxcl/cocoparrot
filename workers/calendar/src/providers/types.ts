// What Google's and Microsoft's calendars have in common, for src/refresh.ts. Every call goes through Coco Mail, which
// holds the tokens (MailAccounts in @coco/calendar-sdk).
import { epochToZoned, zonedToEpoch } from "@coco/calendar";
import type { InviteResponse, Occurrence, ProviderRequest } from "@coco/calendar-sdk";
import { MAX_ALERTS, MAX_BEFORE, MIN_BEFORE, notification, type Alert, type Event } from "../model";

/** One call to the provider: the body of a 2xx answer, or a ProviderError. */
export type Call = (request: ProviderRequest) => Promise<unknown>;

export class ProviderError extends Error {
	constructor(
		/** The provider's HTTP status, or Mail's when the call didn't get there. */
		readonly status: number,
		message: string,
		/** Mail refused the call or couldn't make it. */
		readonly fromMail: boolean,
	) {
		super(message);
	}
}

export interface RemoteCalendar {
	remoteId: string;
	name: string;
	color: string;
	visible: boolean;
	timeZone: string;
	/** The account's own calendar: its attendee "self" is the user. */
	mine: boolean;
	alerts: Alert[];
}

/** What says what an event is; the times are apart because Microsoft's occurrences have only those. */
export type RemoteFields = Pick<Event, "uid" | "title" | "location" | "notes" | "url" | "color" | "alerts" | "status" | "busy" | "organizer" | "attendees" | "response" | "sequence" | "link">;

export type RemoteTimes = Pick<Event, "allDay" | "start" | "end" | "timeZone">;

export interface RemoteEvent extends RemoteTimes {
	remoteId: string;
	remoteSeriesId: string | null;
	/** 1: its UID is that of its series; 2: so is everything else but the times, and `fields` is null. */
	inherits: 0 | 1 | 2;
	fields: RemoteFields | null;
}

/** What a series gives its occurrences. */
export type SeriesFields = RemoteFields & Pick<Event, "allDay" | "timeZone">;

/** A calendar being read, as far as a provider needs to know it. */
export interface RemoteSource {
	remoteId: string;
	email: string;
	timeZone: string;
	mine: boolean;
	/** Epoch ms. */
	windowFrom: number;
	windowTo: number;
}

export interface Page {
	events: RemoteEvent[];
	/** Series whose occurrences may be among the events, here or on another page (Microsoft). */
	series: { remoteId: string; fields: SeriesFields }[];
	/** Ids of events (or whole series) that are gone. */
	removed: string[];
	/** Where the next page is; null on the last one, which has the `cursor` for the next time. */
	next: string | null;
	cursor: string | null;
}

export interface Provider {
	/** For texts: "Google". */
	name: string;
	/** Every calendar of the account that is to be shown. */
	calendars(call: Call, email: string): Promise<RemoteCalendar[]>;
	/** One page: of what changed since `cursor`, or of everything in the window without one. */
	page(call: Call, source: RemoteSource, at: { cursor: string | null; page: string | null }): Promise<Page>;
	/** The fields of a series that didn't come with its occurrences. Only where occurrences inherit. */
	series?(call: Call, source: RemoteSource, remoteId: string): Promise<SeriesFields>;
	/** The invitation with this UID in the account's main calendar. */
	find(call: Call, uid: string): Promise<{ calendar: string; event: string } | null>;
	/** Whether an id alone says that it is that occurrence of its series. Only where ids name the original start. */
	isInstance?(remoteId: string, occurrence: Occurrence): boolean;
	/** The id of that occurrence of a series, also when it was moved; null when the provider has no such one. */
	instance(call: Call, calendar: string, series: string, occurrence: Occurrence): Promise<string | null>;
	/** The user's answer to an invitation (one occurrence or a whole series); the provider tells the organizer. False: the user isn't invited to it. */
	respond(call: Call, calendar: string, event: string, email: string, response: InviteResponse): Promise<boolean>;
}

// ---------- Reading what a provider sends ----------

/** From one moment to another as an event's times in a zone; null when that is no event. */
export function timesBetween(from: number, to: number, allDay: boolean, timeZone: string): RemoteTimes | null {
	if (!(from <= to)) return null;
	if (!allDay) return { allDay, start: epochToZoned(from, timeZone), end: epochToZoned(to, timeZone), timeZone };
	// Midnight of the day in UTC, or that of another zone: the nearest one is the one that is meant.
	const day = (at: number) => new Date(at + 43_200_000 - 1).toISOString().slice(0, 10);
	const [start, end] = [day(from), day(to)];
	return end > start ? { allDay, start, end, timeZone } : null;
}

/** Whether an occurrence's original start at a provider (a date, or a moment in epoch ms) is the one that is meant. */
export const startsAs = ({ originalStart, timeZone }: Occurrence, date: string | null, at: number): boolean =>
	originalStart.length === 10 ? originalStart === date : zonedToEpoch(originalStart, timeZone) === at;

/** A lookup's answer, or null when the provider has no such thing (also: what was asked for instances isn't a series). */
export async function lookedUp(request: Promise<unknown>): Promise<Json | null> {
	try {
		return (await request) as Json | null;
	} catch (err) {
		if (err instanceof ProviderError && !err.fromMail && (err.status === 400 || err.status === 404 || err.status === 410)) return null;
		throw err;
	}
}

export type Json = Record<string, any>;
export const items = (v: unknown): Json[] => (Array.isArray(v) ? v.filter((x) => x && typeof x === "object") : []);

/** Text without control characters, cut to what a field may hold. */
export const clip = (v: unknown, max: number): string =>
	typeof v === "string"
		? v
				.replace(/\r\n?/g, "\n")
				.replace(/[\u0000-\u0008\u000b-\u001f\u007f]/g, "")
				.trim()
				.slice(0, max)
				// Not half of an emoji.
				.replace(/[\ud800-\udbff]$/, "")
		: "";
export const oneLine = (v: unknown, max: number) => clip(v, max).replace(/\s+/g, " ");
export const webUrl = (v: unknown): string => (typeof v === "string" && v.length <= 2000 && /^https?:\/\/\S+$/i.test(v) ? v : "");
export const hexColor = (v: unknown, fallback: string): string => (typeof v === "string" && /^#[0-9a-f]{6}$/i.test(v) ? v.toLowerCase() : fallback);

/** Reminders, minutes before the start, as plain alerts. */
export const alertsAt = (minutes: unknown[]): Alert[] =>
	[...new Set(minutes.filter((m): m is number => Number.isInteger(m) && (m as number) >= MIN_BEFORE && (m as number) <= MAX_BEFORE))].slice(0, MAX_ALERTS).map(notification);
