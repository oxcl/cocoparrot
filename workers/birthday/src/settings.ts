import { HttpError } from "@coco/worker-kit";
import { validTimeZone } from "./dates";
import type { AppEnv } from "./lib";
import { tellCalendar } from "./reminders";

export interface Settings {
	/** The user's own, for what "today" is. */
	timeZone: string;
	/** The local hours (0–23, ascending) at which a day's reminders come. */
	notifyHours: number[];
	/** Days of notice a starred person gets, 0 = only on the day. */
	daysBefore: number;
}

/** As far ahead as an alert of Coco Calendar can be. */
export const MAX_DAYS_BEFORE = 28;
/** A starred person's date has each hour twice, and an event of Coco Calendar at most 10 alerts. */
export const MAX_HOURS = 5;

type Row = { time_zone: string; notify_hours: string; days_before: number };
const toSettings = (r: Row): Settings => ({ timeZone: r.time_zone, notifyHours: r.notify_hours.split(",").map(Number), daysBefore: r.days_before });

/** The user's settings, created with the defaults on their first request. */
export async function getSettings(env: AppEnv, userId: number): Promise<Settings> {
	await env.DB.prepare("INSERT INTO birthday_settings (user_id) VALUES (?) ON CONFLICT DO NOTHING").bind(userId).run();
	const row = await env.DB.prepare("SELECT time_zone, notify_hours, days_before FROM birthday_settings WHERE user_id = ?").bind(userId).first<Row>();
	return toSettings(row!);
}

/** Changes the given fields ({ timeZone?, notifyHours?, daysBefore? }); the rest stay. */
export async function updateSettings(env: AppEnv, userId: number, raw: unknown): Promise<Settings> {
	if (!raw || typeof raw !== "object" || Array.isArray(raw)) throw new HttpError(400, "Expected a settings object");
	const b = raw as Record<string, unknown>;
	const current = await getSettings(env, userId);
	const next = { ...current };
	if (b.timeZone !== undefined) {
		if (!validTimeZone(b.timeZone)) throw new HttpError(400, "timeZone must be an IANA time zone such as Europe/Berlin");
		next.timeZone = b.timeZone;
	}
	if (b.notifyHours !== undefined) {
		const h = b.notifyHours;
		if (!Array.isArray(h) || h.length < 1 || h.length > MAX_HOURS || !h.every((x) => Number.isInteger(x) && x >= 0 && x <= 23)) {
			throw new HttpError(400, `notifyHours must list 1–${MAX_HOURS} hours, each 0–23`);
		}
		next.notifyHours = [...new Set(h as number[])].sort((a, b) => a - b);
	}
	if (b.daysBefore !== undefined) {
		const n = b.daysBefore as number;
		if (!Number.isInteger(n) || n < 0 || n > MAX_DAYS_BEFORE) throw new HttpError(400, `daysBefore must be 0–${MAX_DAYS_BEFORE}`);
		next.daysBefore = n;
	}
	await env.DB.prepare("UPDATE birthday_settings SET time_zone = ?, notify_hours = ?, days_before = ? WHERE user_id = ?")
		.bind(next.timeZone, next.notifyHours.join(","), next.daysBefore, userId)
		.run();
	tellCalendar(env, userId);
	return next;
}
