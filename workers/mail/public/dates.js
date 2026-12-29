// Dates in the reader's time zone, always in both calendars (DESIGN.md, docs/SHARED.md §7).
import { fromDayNumber, monthName } from "./calendar.js";

const clock = (d) => d.toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
const dayNumber = (d) => Math.round(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / 86_400_000);
const jalali = (d) => fromDayNumber("jalali", dayNumber(d));

const isToday = (ms) => dayNumber(new Date(ms)) === dayNumber(new Date());

/** The block of the list a message belongs to. */
export function dayGroup(ms) {
	const days = dayNumber(new Date()) - dayNumber(new Date(ms));
	return days <= 0 ? "Today" : days === 1 ? "Yesterday" : days <= 7 ? "Last week" : "Older";
}

/** What a row says under its block's name: the time today and yesterday, the weekday last week, then the date. */
export function rowTime(ms) {
	const d = new Date(ms), group = dayGroup(ms);
	if (group === "Older") return shortDate(ms);
	return group === "Last week" ? d.toLocaleDateString("en-GB", { weekday: "short" }) : clock(d);
}

/** For a search result: the time today, else "14 Jul · 23 Tir", with the years when it isn't this year. */
export function shortDate(ms) {
	const d = new Date(ms), now = new Date();
	if (isToday(ms)) return clock(d);
	const j = jalali(d), years = j.y !== jalali(now).y || d.getFullYear() !== now.getFullYear();
	const gregorian = d.toLocaleDateString("en-GB", { day: "numeric", month: "short", year: years ? "numeric" : undefined });
	return `${gregorian} · ${j.d} ${monthName("jalali", j.m)}${years ? ` ${j.y}` : ""}`;
}

/** "14 July 2026 · 23 Tir 1405, 09:05" */
export function fullDate(ms) {
	const d = new Date(ms), j = jalali(d);
	return `${d.getDate()} ${monthName("gregorian", d.getMonth() + 1)} ${d.getFullYear()} · ${j.d} ${monthName("jalali", j.m)} ${j.y}, ${clock(d)}`;
}

/** A <time> element for `ms`, with the full date as its tooltip. */
export const timeElement = (ms, text = shortDate(ms)) => coco.h("time", { datetime: new Date(ms).toISOString(), title: fullDate(ms) }, text);
