// The Birthdays calendar: the dates of Coco Birthday as yearly all-day events (docs/calendar/API.md). Coco Birthday decides
// when a date is reminded of and what is planned for it; reminding is done here.
import { daysInMonth, formatRule, fromDayNumber, isLeap, newRule, toDayNumber, toIso, validMonthDay } from "@coco/calendar";
import type { BirthdayDate } from "@coco/calendar-sdk";
import { stableId } from "./lib";
import { MAX_TITLE, notification, type Event } from "./model";
import type { Product } from "./products";

/** The app whose users have the calendar even while it is empty. */
const BIRTHDAY_APP = "birthday";

export const birthdays: Product = {
	kind: "birthdays",
	name: "Birthdays",
	color: "#d9467a",
	readAt: "birthdays_at",
	async events(env, userId, calendarId, at) {
		if (!env.BIRTHDAY) return null;
		const dates = await env.BIRTHDAY.dates(userId);
		if (!dates.length && !(await env.AUTH.getUsers([userId]))[0]?.apps.includes(BIRTHDAY_APP)) return null;
		return Promise.all(dates.filter((d) => validMonthDay(d.calendar, d.month, d.day)).map((d) => birthdayEvent(d, calendarId, at)));
	},
};

const WHAT = { anniversary: "anniversary", death: "passed away" } as const;
const titleOf = (d: BirthdayDate) => (d.kind === "birthday" ? d.name : `${d.name}: ${d.kind === "other" ? d.label || "date" : WHAT[d.kind]}`).slice(0, MAX_TITLE);

/** The year the series starts in: the date's own, or the last leap year before 2000, which has every day there is. */
function firstYear(d: BirthdayDate): number {
	if (d.year !== null) return d.year;
	let year = d.calendar === "jalali" ? 1378 : 1999;
	while (!isLeap(d.calendar, year)) year--;
	return year;
}

async function birthdayEvent(d: BirthdayDate, calendarId: string, at: number): Promise<Event> {
	const y = firstYear(d);
	// Someone may have entered 29 February of a year without one: that year it is the 28th, the rule still says the 29th.
	const first = toDayNumber(d.calendar, { y, m: d.month, d: Math.min(d.day, daysInMonth(d.calendar, y, d.month)) });
	const day = (n: number) => toIso(fromDayNumber("gregorian", n));
	const alerts = d.reminders.map((r) => notification(r.daysBefore * 1440 - r.hour * 60));
	return {
		id: await stableId(`${calendarId}\n${d.id}`),
		calendarId,
		kind: "event",
		uid: `${d.id}@birthday.coco`,
		title: titleOf(d),
		location: "",
		notes: d.presents.length ? `Planned ${d.presents.length === 1 ? "present" : "presents"}: ${d.presents.join(", ")}` : "",
		url: "",
		allDay: true,
		start: day(first),
		end: day(first + 1),
		timeZone: "UTC",
		color: null,
		rrule: formatRule(newRule("YEARLY", { calendar: d.calendar, skip: "backward", byMonth: [d.month], byMonthDay: [d.day] })),
		exdates: [],
		seriesId: null,
		originalStart: null,
		alerts,
		status: "confirmed",
		busy: false,
		organizer: null,
		attendees: [],
		response: null,
		sequence: 0,
		link: null,
		person: { kind: d.kind, label: d.label, calendar: d.calendar, month: d.month, day: d.day, year: d.year },
		doneAt: null,
		createdAt: at,
		updatedAt: at,
	};
}
