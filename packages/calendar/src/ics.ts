// iCalendar files (RFC 5545, .ics) <-> Coco Calendar's events. Pure code, for the workers; docs/SHARED.md §7.
export { parseIcs, MAX_ICS_BYTES, MAX_ICS_EVENTS, type ParsedIcs, type ParseIcsOptions } from "./icsParse";
export { buildReply, writeIcs, type WriteIcsOptions } from "./icsWrite";

export type AlertStyle = "notification" | "nag" | "alarm";

/** docs/calendar/API.md "Alert". */
export interface Alert {
	before: number;
	style: AlertStyle;
	snoozeMin: number;
	nagEveryMin: number;
	nagMax: number;
}

export type AttendeeStatus = "accepted" | "tentative" | "declined" | "needs-action";

export interface Mailbox {
	name: string;
	email: string;
}

export interface Attendee extends Mailbox {
	status: AttendeeStatus;
	/** The user. A file doesn't know: always false after parsing. */
	self: boolean;
}

/** An event as an .ics file has it: docs/calendar/API.md "Event" without what only our own rows have (ids, link, person, times of change). */
export interface IcsEvent {
	uid: string;
	title: string;
	location: string;
	notes: string;
	url: string;
	allDay: boolean;
	start: string;
	end: string;
	timeZone: string;
	color: string | null;
	rrule: string | null;
	exdates: string[];
	/** Always null: the series is the event with the same `uid` and no `originalStart`. */
	seriesId: string | null;
	/** Set on an event that replaces one occurrence; in the form and zone of its series when the file has that too, else its own. */
	originalStart: string | null;
	alerts: Alert[] | null;
	status: "confirmed" | "tentative" | "cancelled";
	busy: boolean;
	organizer: Mailbox | null;
	attendees: Attendee[];
	response: AttendeeStatus | null;
	sequence: number;
}
