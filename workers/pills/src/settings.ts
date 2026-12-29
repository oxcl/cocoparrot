import { HttpError } from "@coco/worker-kit";
import type { AppEnv } from "./lib";
import { ensureUser } from "./store";

export interface Settings {
	/** IANA zone the web app works in; a phone sends its own when it registers. */
	timeZone: string;
}

export function validTimeZone(tz: unknown): tz is string {
	if (typeof tz !== "string" || !tz || tz.length > 64) return false;
	try {
		new Intl.DateTimeFormat("en-US", { timeZone: tz });
		return true;
	} catch {
		return false;
	}
}

/** The user's settings, created with the defaults on their first request. */
export async function getSettings(env: AppEnv, userId: number): Promise<Settings> {
	await ensureUser(env, userId);
	const row = await env.DB.prepare("SELECT time_zone FROM pills_settings WHERE user_id = ?").bind(userId).first<{ time_zone: string }>();
	return { timeZone: row!.time_zone };
}

/** Changes the given fields ({ timeZone? }); the rest stay. */
export async function updateSettings(env: AppEnv, userId: number, raw: unknown): Promise<Settings> {
	if (!raw || typeof raw !== "object" || Array.isArray(raw)) throw new HttpError(400, "Expected a settings object");
	const b = raw as Record<string, unknown>;
	const next = await getSettings(env, userId);
	if (b.timeZone !== undefined) {
		if (!validTimeZone(b.timeZone)) throw new HttpError(400, "timeZone must be an IANA time zone such as Europe/Berlin");
		next.timeZone = b.timeZone;
	}
	await env.DB.prepare("UPDATE pills_settings SET time_zone = ? WHERE user_id = ?").bind(next.timeZone, userId).run();
	return next;
}
