import { isTimeZone } from "@coco/calendar";
import { HttpError, now, type AppEnv } from "./lib";
import { ensureUser } from "./store";

const WEEK_STARTS = ["monday", "saturday", "sunday"] as const;

export interface Settings {
	/** IANA zone the web app and date ranges work in; a phone sends its own when it registers. */
	timeZone: string;
	weekStart: (typeof WEEK_STARTS)[number];
}

export const validTimeZone = (tz: unknown): tz is string => typeof tz === "string" && isTimeZone(tz);

/** The user's settings. Their first request creates them, with the first calendar. */
export async function getSettings(env: AppEnv, userId: number): Promise<Settings> {
	const read = () => env.DB.prepare("SELECT time_zone AS timeZone, week_start AS weekStart FROM calendar_settings WHERE user_id = ?").bind(userId).first<Settings>();
	const known = await read();
	if (known) return known;
	await ensureUser(env, userId, now());
	return (await read())!;
}

/** Changes the given fields ({ timeZone?, weekStart? }); the rest stay. */
export async function updateSettings(env: AppEnv, userId: number, raw: Record<string, unknown>): Promise<Settings> {
	const next = await getSettings(env, userId);
	if (raw.timeZone !== undefined) {
		if (!validTimeZone(raw.timeZone)) throw new HttpError(400, "timeZone must be an IANA time zone such as Europe/Berlin");
		next.timeZone = raw.timeZone;
	}
	if (raw.weekStart !== undefined) {
		if (!(WEEK_STARTS as readonly unknown[]).includes(raw.weekStart)) throw new HttpError(400, `weekStart must be one of ${WEEK_STARTS.join(", ")}`);
		next.weekStart = raw.weekStart as Settings["weekStart"];
	}
	await env.DB.prepare("UPDATE calendar_settings SET time_zone = ?, week_start = ? WHERE user_id = ?").bind(next.timeZone, next.weekStart, userId).run();
	return next;
}
