// The service bindings around Coco Calendar (docs/calendar/API.md "Between the workers"). Every method takes the Coco
// Auth user id the calling worker has authenticated; the answering worker applies its own permissions for that user.
// Expected failures come back as `{ error, status }`, never as exceptions.
import type { Calendar } from "@coco/calendar";

export interface ServiceError {
	error: string;
	/** An HTTP status that fits. */
	status: number;
}
export const isServiceError = (v: unknown): v is ServiceError => !!v && typeof v === "object" && "error" in v && "status" in v;

// ---------- Mail → Calendar: entrypoint "MailAccounts" of the worker `cocomail`, binding MAIL ----------

/** A connected Google or Microsoft account whose sign-in covers its calendars. */
export interface CalendarAccount {
	id: number;
	email: string;
	provider: "google" | "microsoft";
	/** False: the account has to be connected again in Mail. */
	ok: boolean;
}

export interface ProviderRequest {
	method: "GET" | "POST" | "PATCH";
	/**
	 * Path and query under the provider's calendar API, e.g. `users/me/calendarList` (Google, under
	 * https://www.googleapis.com/calendar/v3/) or `me/calendars` (Microsoft, under https://graph.microsoft.com/v1.0/).
	 * A full URL is accepted only when it starts with that same base (Graph's nextLink and deltaLink).
	 */
	path: string;
	/** Sent as JSON. */
	body?: unknown;
	headers?: Record<string, string>;
}

export interface ProviderResponse {
	status: number;
	/** The parsed JSON body, or null. */
	body: unknown;
}

export interface MailAccountsMethods {
	/** The user's Google and Microsoft accounts with calendar access. Accounts without it (mail-only consent) are left out. */
	calendarAccounts(userId: number): Promise<CalendarAccount[]>;
	/**
	 * Every address the user has in Mail: of each account they may use, whatever its provider, and each alias of their own
	 * domains. To find the user among an event's attendees.
	 */
	ownAddresses(userId: number): Promise<string[]>;
	/** One call to the provider's calendar API with the account's own token. The token never leaves Mail. */
	calendarRequest(userId: number, accountId: number, request: ProviderRequest): Promise<ProviderResponse | ServiceError>;
}

// ---------- Birthday → Calendar: entrypoint "BirthdayService" of `coco-birthday-api`, binding BIRTHDAY ----------

/** At `hour` (0–23) on the phone's clock, so many days before the date; 0 is the day itself. */
export interface BirthdayReminder {
	daysBefore: number;
	hour: number;
}

export interface BirthdayDate {
	/** Stable while the person and date exist. */
	id: string;
	personId: string;
	name: string;
	kind: "birthday" | "anniversary" | "death" | "other";
	/** Only for "other". */
	label: string;
	calendar: Calendar;
	month: number;
	day: number;
	/** The year it began, in `calendar`, if known. */
	year: number | null;
	/** What the user plans to give them that day. */
	presents: string[];
	/** When Calendar reminds of it, at most 10 times. */
	reminders: BirthdayReminder[];
}

export interface BirthdayServiceMethods {
	/** Every date of the user's people. Empty for a user without the birthday app. */
	dates(userId: number): Promise<BirthdayDate[]>;
}

// ---------- Pills → Calendar: entrypoint "PillsService" of `coco-pills-api`, binding PILLS ----------

/** One dose of a pill, past or to come. */
export interface PillDose {
	pillId: string;
	/** The pill's name and strength. */
	title: string;
	/** "Take 1 tablet · with food". */
	notes: string;
	/** `#rrggbb`. */
	color: string;
	/** Epoch ms. */
	dueAt: number;
	/** `pending`: not answered (yet). */
	status: "pending" | "taken" | "skipped" | "missed";
	/** When it was taken or skipped (epoch ms), else null. */
	answeredAt: number | null;
}

export interface PillDoses {
	/** The zone the user's clock times are in. */
	timeZone: string;
	doses: PillDose[];
}

export interface PillsServiceMethods {
	/** The doses due in [from, to] (epoch ms), those to come as if nobody answered from now on. Null for a user without the pills app. */
	doses(userId: number, from: number, to: number): Promise<PillDoses | null>;
}

// ---------- Calendar → Mail, Birthday and Pills: entrypoint "CalendarService" of `coco-calendar-api`, binding CALENDAR ----------

export type InviteResponse = "accepted" | "tentative" | "declined";

/** One time of a series, as an invitation's RECURRENCE-ID names it. */
export interface Occurrence {
	/** The start it has by the series' rule: "YYYY-MM-DD" for all-day, else local wall time "YYYY-MM-DDTHH:MM" in `timeZone`. */
	originalStart: string;
	/** IANA; ignored for a date. */
	timeZone: string;
}

/** Where an event of an .ics file already is, for the card Mail shows. */
export interface EventStatus {
	uid: string;
	/** The event's id in Coco Calendar, null when it isn't there. */
	eventId: string | null;
	/** The calendar it is in. `external`: a Google or Outlook calendar (the provider keeps it up to date itself). */
	calendar: { id: string; name: string; external: boolean } | null;
	/** The user's answer recorded with it. */
	response: InviteResponse | null;
	/**
	 * The file holds a newer version (higher SEQUENCE) than the calendar. For one occurrence in an own calendar also:
	 * its change or cancellation isn't applied there yet.
	 */
	outdated: boolean;
}

export interface CalendarServiceMethods {
	/** From Birthday: dates, presents or reminders changed, so they are read again and the phones told. */
	birthdaysChanged(userId: number): Promise<void>;
	/** From Pills: a pill or a dose changed, so the Pills calendar is read again. */
	pillsChanged(userId: number): Promise<void>;
	/**
	 * For each event of a mail's calendar file: is it in the user's calendars? The answers are in the order asked.
	 * `occurrence`: null for a whole event, else the one time of a series the file is about.
	 */
	eventStatus(userId: number, events: { uid: string; sequence: number; occurrence: Occurrence | null }[]): Promise<EventStatus[]>;
	/**
	 * Puts the events of an .ics text into the user's own calendar, or updates them there (same UID). METHOD:CANCEL
	 * removes them. `response` is stored as the user's answer; "declined" removes the event from the own calendar.
	 */
	importIcs(userId: number, ics: string, options: { response?: InviteResponse }): Promise<{ events: EventStatus[] } | ServiceError>;
	/**
	 * Answers an invitation through the Google or Outlook calendar that holds it (the organizer is told by the provider).
	 * With an `occurrence` only that one is answered, never its series. `handled: false` when no external calendar of
	 * `accountId` has the event (or that occurrence): Mail then answers by mail (iMIP REPLY).
	 */
	respondExternal(userId: number, accountId: number, uid: string, occurrence: Occurrence | null, response: InviteResponse): Promise<{ handled: boolean } | ServiceError>;
}
