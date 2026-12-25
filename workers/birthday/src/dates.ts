// Time zones: "today" for a user is their local date. The calendars themselves (Gregorian, Jalali, converting, recurring
// dates) are @coco/calendar.
import { convert, formatDate, type CalDate, type Calendar } from "@coco/calendar";

export function validTimeZone(tz: unknown): tz is string {
	if (typeof tz !== "string" || !tz || tz.length > 64) return false;
	try {
		new Intl.DateTimeFormat("en-US", { timeZone: tz });
		return true;
	} catch {
		return false;
	}
}

/** The local date in a time zone at an instant. */
export function localDate(ms: number, timeZone: string): CalDate {
	const parts = new Intl.DateTimeFormat("en-CA", { timeZone, year: "numeric", month: "2-digit", day: "2-digit" }).formatToParts(ms);
	const get = (t: string) => Number(parts.find((p) => p.type === t)?.value);
	return { y: get("year"), m: get("month"), d: get("day") };
}

/** A date kept in `calendar`, in it and in the other calendar after it: "14 July · 23 Tir", with `year` "14 July 1990 · 23 Tir 1369". */
export function bothCalendars(calendar: Calendar, date: CalDate, year = false): string {
	const other: Calendar = calendar === "jalali" ? "gregorian" : "jalali";
	return `${formatDate(calendar, date, { year })} · ${formatDate(other, convert(date, calendar, other), { year })}`;
}
