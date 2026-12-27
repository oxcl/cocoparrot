// Dates and times as the pages show them: a day in both calendars (docs/SHARED.md §7), a time on the owner's clock.
import { convert, formatDate, monthName, parseIso, type CalDate } from "@coco/calendar";

const calendars = (day: CalDate, year = true) => [formatDate("gregorian", day, { year }), formatDate("jalali", convert(day, "gregorian", "jalali"), { year })];

/** The day it is somewhere at a moment. */
const dayAt = (at: number, zone: string): CalDate => parseIso(new Intl.DateTimeFormat("en-CA", { timeZone: zone, year: "numeric", month: "2-digit", day: "2-digit" }).format(at))!;

/** "14 July 2026 · 23 Tir 1405" */
export function bothDates(iso: string): string {
	const day = parseIso(iso);
	return day ? calendars(day).join(" · ") : iso;
}

/** The day it is somewhere at a moment, as a form takes it: "2026-07-14". */
export const dayIso = (at: number, zone: string): string => {
	const { y, m, d } = dayAt(at, zone);
	return `${y}-${String(m).padStart(2, "0")}-${String(d).padStart(2, "0")}`;
};
/** The moment it is `hour` o'clock on that day where the owner is. */
export function momentOn(iso: string, hour: number, zone: string): number {
	const utc = Date.parse(`${iso}T${String(hour).padStart(2, "0")}:00Z`);
	return utc - (Date.parse(`${dayIso(utc, zone)}T${clockText(utc, zone)}Z`) - utc);
}

/** The day of a moment, in both calendars. */
export const dayText = (at: number, zone: string): string => calendars(dayAt(at, zone)).join(" · ");
/** "14:05" */
export const clockText = (at: number, zone: string): string => new Intl.DateTimeFormat("en-GB", { timeZone: zone, hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).format(at);
export const momentText = (at: number, zone: string): string => `${dayText(at, zone)}, ${clockText(at, zone)}`;

/** A posting date for the first line of a card, one per calendar; with the year when it isn't this one. */
export function postedText(iso: string, now: number, zone: string): string[] {
	const day = parseIso(iso);
	return day ? calendars(day, day.y !== dayAt(now, zone).y) : [iso];
}

/** "2024-03" as "March 2024", "2024" as it is: Gregorian only, as it goes on a CV. */
export function monthText(month: string): string {
	const [y, m] = month.split("-").map(Number);
	return m ? `${monthName("gregorian", m)} ${y}` : month;
}

/** "March 2024 – now"; null without a single month. */
export function period(start?: string, end?: string | null): string | null {
	if (start) return `${monthText(start)} – ${end ? monthText(end) : "now"}`;
	return end ? `Until ${monthText(end)}` : null;
}

/** The same for what may be open without being now: "Since March 2024". */
export function studied(start?: string, end?: string | null): string | null {
	if (start && end) return start === end ? monthText(start) : period(start, end);
	return start ? `Since ${monthText(start)}` : period(start, end);
}
