// What the pages about people show: everyone, whose date comes first, in groups by how soon that is.
import { normalize } from "@coco/items";
import { convert, monthName, parseIso, type CalDate } from "@coco/calendar";
import { withNext } from "../api";
import { localDate } from "../dates";
import { now } from "../lib";
import { listPeople, type Person } from "../people";
import { getSettings, type Settings } from "../settings";
import { describe, nextText } from "./text";
import type { Ctx } from "./view";
import type { Where } from "./where";

export type Upcoming = ReturnType<typeof withNext>;
export type UpcomingEvent = Upcoming["events"][number];

export interface People {
	settings: Settings;
	today: CalDate;
	/** Everyone, soonest first, each with their own dates soonest first. */
	all: Upcoming[];
}

/** Everyone, read once for a page: the frame around it counts them too. */
export async function loadPeople(c: Ctx, userId: number): Promise<People> {
	const { env } = c;
	const [settings, people] = await Promise.all([getSettings(env, userId), listPeople(env, userId)]);
	const today = localDate(now(), settings.timeZone);
	// listPeople sorts by name and sorting keeps that order for people on the same day.
	const all = people.map((p) => withNext(p, today)).sort((a, b) => a.events[0].daysAway - b.events[0].daysAway);
	const data = { settings, today, all };
	c.set("people", data);
	return data;
}

/** One line of the list: a date and whose it is. Someone with several dates has several lines. */
export interface Line {
	p: Upcoming;
	e: UpcomingEvent;
}

/** What a search looks through: the name, the notes, the planned presents, and the date as shown, its Shamsi month in Persian script too. */
const searchable = ({ p, e }: Line) =>
	normalize([p.name, p.notes, ...p.presents, describe(e), nextText(e), monthName("jalali", convert(parseIso(e.nextDate)!, e.calendar, "jalali").m, "fa")].join(" "));

/** The dates of these people that the search leaves, soonest first. */
export function inView(all: Upcoming[], where: Where): Line[] {
	const words = normalize(where.q).split(/\s+/).filter(Boolean);
	return all
		.filter((p) => !where.starred || p.starred)
		.flatMap((p) => p.events.map((e) => ({ p, e })))
		.filter((line) => {
			const text = words.length ? searchable(line) : "";
			return words.every((w) => text.includes(w));
		})
		.sort((a, b) => a.e.daysAway - b.e.daysAway);
}

const GROUPS: [title: string, within: number][] = [
	["Today", 0],
	["Next 7 days", 7],
	["Next 30 days", 30],
	["Later", Infinity],
];

export const grouped = (lines: Line[]) =>
	GROUPS.map(([title, within], i) => {
		const after = i === 0 ? -1 : GROUPS[i - 1][1];
		return { title, lines: lines.filter(({ e }) => e.daysAway > after && e.daysAway <= within) };
	}).filter((g) => g.lines.length);
