// The Pills calendar: the doses of Coco Pills as reminders, done when they were taken or skipped. It only shows them. What
// rings is a list the Pills app gives the Calendar app on the phone (docs/SHARED.md §12), so they have no alerts here.
import { epochToZoned } from "@coco/calendar";
import type { PillDose } from "@coco/calendar-sdk";
import { stableId } from "./lib";
import { MAX_TITLE, type Event } from "./model";
import type { Product } from "./products";

const DAY = 86_400_000;
/** The days shown. When the next dose counts from the last one, every answer moves all that follow: not too many ahead. */
const BACK = 31 * DAY;
const AHEAD = 35 * DAY;

export const pills: Product = {
	kind: "pills",
	name: "Pills",
	color: "#0f8b8d",
	readAt: "pills_at",
	async events(env, userId, calendarId, at) {
		const found = await env.PILLS?.doses(userId, at - BACK, at + AHEAD);
		if (!found) return null;
		// A dose is known by its pill, its day and which one of that day it is: one that moves keeps its row.
		const nth = new Map<string, number>();
		return Promise.all(
			found.doses
				.sort((a, b) => a.dueAt - b.dueAt)
				.map((d) => {
					const start = epochToZoned(d.dueAt, found.timeZone);
					const day = `${d.pillId}\n${start.slice(0, 10)}`;
					nth.set(day, (nth.get(day) ?? 0) + 1);
					return doseEvent(d, start, found.timeZone, `${day}\n${nth.get(day)}`, calendarId, at);
				}),
		);
	},
};

const titleOf = (d: PillDose) => {
	const status = d.status === "skipped" || d.status === "missed" ? ` (${d.status})` : "";
	return d.title.slice(0, MAX_TITLE - status.length) + status;
};

async function doseEvent(d: PillDose, start: string, timeZone: string, key: string, calendarId: string, at: number): Promise<Event> {
	const id = await stableId(`${calendarId}\n${key}`);
	return {
		id,
		calendarId,
		kind: "reminder",
		uid: `${id}@pills.coco`,
		title: titleOf(d),
		location: "",
		notes: d.notes,
		url: "",
		allDay: false,
		start,
		end: start,
		timeZone,
		color: d.color,
		rrule: null,
		exdates: [],
		seriesId: null,
		originalStart: null,
		alerts: [],
		status: "confirmed",
		busy: false,
		organizer: null,
		attendees: [],
		response: null,
		sequence: 0,
		link: null,
		person: null,
		doneAt: d.answeredAt,
		createdAt: at,
		updatedAt: at,
	};
}
