// Coco Calendar has the dates as events with alerts; when those ring is decided here (docs/birthday/API.md, "What gets reminded").
import type { BirthdayReminder } from "@coco/calendar-sdk";
import { waitUntil } from "cloudflare:workers";
import type { AppEnv } from "./lib";
import type { Person } from "./people";
import type { Settings } from "./settings";

/** When to remind of a person's dates: everyone's on the day, a starred person's some days ahead too, at each of the hours. */
export function remindersFor(person: Pick<Person, "starred">, { notifyHours, daysBefore }: Settings): BirthdayReminder[] {
	const days = person.starred && daysBefore > 0 ? [daysBefore, 0] : [0];
	return days.flatMap((d) => notifyHours.map((hour) => ({ daysBefore: d, hour })));
}

/**
 * Has Coco Calendar read the dates again and tell the phones. Call it after every change to them or to when they are
 * reminded of. In the background: a change is saved whether or not Calendar answers, which also reads them by itself.
 */
export function tellCalendar(env: AppEnv, userId: number): void {
	waitUntil((async () => env.CALENDAR?.birthdaysChanged(userId))().catch((err) => console.error("telling the calendar failed", userId, String(err))));
}
