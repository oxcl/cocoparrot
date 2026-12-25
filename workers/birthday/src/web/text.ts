// How dates and ages read.
import { fromDayNumber, occurrenceIn, parseIso, toDayNumber } from "@coco/calendar";
import { bothCalendars } from "../dates";
import type { PersonEvent } from "../people";
import type { UpcomingEvent } from "./people-data";

export const KIND_NAMES = { birthday: "Birthday", anniversary: "Anniversary", death: "Passed away", other: "Other" } as const;

export const plural = (n: number, one: string) => `${n} ${one}${n === 1 ? "" : "s"}`;

/** Words that stay on one line: an age or a date is never broken in the middle, lines break after the dot between them. */
const whole = (text: string) => text.replaceAll(" ", "\u00a0");
const inBoth = (...date: Parameters<typeof bothCalendars>) => bothCalendars(...date).split(" · ").map(whole).join("\u00a0· ");

export function whenText(days: number): string {
	if (days === 0) return "Today";
	if (days === 1) return "Tomorrow";
	return days < 31 ? `In ${days} days` : `In ${plural(Math.round(days / 30.4), "month")}`;
}

export const kindText = (e: Pick<PersonEvent, "kind" | "label">) => (e.kind === "other" ? e.label : KIND_NAMES[e.kind]);

/** "Turns 31" or "12 years", when the first year is known. */
export function ageText(e: UpcomingEvent): string | null {
	if (!e.turning) return null;
	return whole(e.kind === "birthday" ? `Turns ${e.turning}` : plural(e.turning, "year"));
}

/** "Birthday · turns 31" */
export const describe = (e: UpcomingEvent) => [kindText(e), ageText(e)?.replace("Turns", "turns")].filter(Boolean).join(" · ");

/** The next time it comes round: "27 December · 6 Dey". */
export const nextText = (e: UpcomingEvent) => inBoth(e.calendar, parseIso(e.nextDate)!);

/** The day it all began, with the year: "Born 27 December 1995 · 6 Dey 1374". */
export function beganText(e: PersonEvent): string | null {
	if (!e.year) return null;
	const word = e.kind === "birthday" ? "Born" : "Since";
	return `${word} ${inBoth(e.calendar, occurrenceIn(e.calendar, e.year, e.month, e.day), true)}`;
}

const WEEKDAYS = ["Thursday", "Friday", "Saturday", "Sunday", "Monday", "Tuesday", "Wednesday"];

/** The weekday of an ISO Gregorian date (day 0, 1 January 1970, was a Thursday). */
export const weekday = (iso: string) => WEEKDAYS[((toDayNumber("gregorian", parseIso(iso)!) % 7) + 7) % 7];

export const hourText = (h: number) => `${String(h).padStart(2, "0")}:00`;

/** "08:00", "08:00 and 18:00", "08:00, 12:00 and 18:00" */
export const listText = (items: string[]) => (items.length < 2 ? items.join("") : `${items.slice(0, -1).join(", ")} and ${items.at(-1)}`);
