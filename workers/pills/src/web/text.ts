// How the web app writes dates, times and amounts.
import { convert, daysUntil, formatDate, monthName, parseIso, toDayNumber } from "@coco/calendar";
import type { Pill } from "../model";
import { localDateTime } from "../schedule";

export const timeText = (ms: number, tz: string) => new Intl.DateTimeFormat("en-GB", { timeZone: tz, hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).format(ms);

const dateOf = (ms: number, tz: string) => parseIso(localDateTime(ms, tz).date)!;
const weekday = (ms: number, tz: string) => new Intl.DateTimeFormat("en-GB", { timeZone: tz, weekday: "long" }).format(ms);

/** "Wednesday 23 December · 2 Dey": both calendars. With the Gregorian year when it isn't the current one. */
export function dayText(ms: number, tz: string, now = Date.now()): string {
	const g = dateOf(ms, tz);
	const j = convert(g, "gregorian", "jalali");
	const year = g.y !== dateOf(now, tz).y;
	return `${weekday(ms, tz)} ${formatDate("gregorian", g, { year })} · ${j.d} ${monthName("jalali", j.m)}${year ? ` ${j.y}` : ""}`;
}

/** "today", "yesterday", "tomorrow", or null for any other day. */
export function nearDay(ms: number, tz: string, now = Date.now()): string | null {
	const days = daysUntil(dateOf(now, tz), toDayNumber("gregorian", dateOf(ms, tz)));
	return days === 0 ? "today" : days === 1 ? "tomorrow" : days === -1 ? "yesterday" : null;
}

/** "today at 20:00", "Saturday 26 December · 5 Dey at 08:00". */
export const whenText = (ms: number, tz: string) => `${nearDay(ms, tz) ?? dayText(ms, tz)} at ${timeText(ms, tz)}`;

export const capital = (s: string) => s.slice(0, 1).toUpperCase() + s.slice(1);

export const num = (n: number) => String(Math.round(n * 100) / 100);

/** Units with a plural; anything else (ml, IU, a person's own word) is written as it is. */
const COUNTED = new Set(["tablet", "capsule", "pill", "drop", "sachet", "injection", "scoop", "puff", "spray", "spoon", "dose"]);

/** "1 tablet", "9 tablets", "5 ml". */
export const amountText = (n: number, unit: string) => `${num(n)} ${n > 1 || n === 0 ? (COUNTED.has(unit) ? `${unit}s` : unit === "patch" ? "patches" : unit) : unit}`;

export const doseText = (p: Pick<Pill, "doseAmount" | "doseUnit">) => amountText(p.doseAmount, p.doseUnit);

/** The value of a `datetime-local` input. */
export function toLocalInput(ms: number, tz: string): string {
	const { date, minutes } = localDateTime(ms, tz);
	return `${date}T${String(Math.floor(minutes / 60)).padStart(2, "0")}:${String(minutes % 60).padStart(2, "0")}`;
}
