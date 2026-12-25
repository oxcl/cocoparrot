// Telling the user's phones that something changed. FCM data messages with high priority; the phones keep their own
// alarms (they work offline), so push is only the "sync now" nudge, plus the test notice. docs/SHARED.md §5.
import { fcmFor } from "./fcm";
import { APP, now, type AppEnv } from "./lib";

/** Phones that haven't talked to us for this long get nothing (their Coco Auth session can't still be alive). */
export const PUSH_MAX_IDLE_MS = 30 * 86_400_000;

/** Shown to a phone whose Coco Auth session has ended, once, so the person knows the calendar no longer syncs. */
const SIGNED_OUT = { kind: "notice", app: APP, notice: "signed-out", message: "Coco Calendar was signed out, so it no longer syncs. Open the app and sign in again." };

export const syncPush = { kind: "sync", app: APP };

export interface PushResult {
	/** Phones that could have received it. */
	devices: number;
	/** Phones FCM accepted it for. */
	delivered: number;
}

/**
 * Sends `data` to every live phone of a user, or to those in `only` (ids), except the one signed in with the session
 * `except` (the one that made the change). A phone whose session ended is dropped from future pushes (after the one "signed out" notice, unless the
 * user was disabled or lost access); a token FCM no longer knows is forgotten.
 */
export async function pushToUser(env: AppEnv, userId: number, data: Record<string, string>, to: { only?: string[]; except?: string } = {}): Promise<PushResult> {
	const fcm = fcmFor(env);
	const none = { devices: 0, delivered: 0 };
	if (!fcm) return none;
	const found = await env.DB.prepare(
		"SELECT id, fcm_token, session_id FROM devices WHERE user_id = ? AND fcm_token IS NOT NULL AND session_id IS NOT NULL AND last_seen_at > ?",
	)
		.bind(userId, now() - PUSH_MAX_IDLE_MS)
		.all<{ id: string; fcm_token: string; session_id: string }>();
	const results = to.only ? found.results.filter((d) => to.only!.includes(d.id)) : found.results;
	if (!results.length) return none;

	const alive = new Set((await env.AUTH.liveCredentials({ sessionIds: [...new Set(results.map((d) => d.session_id))] })).sessionIds);
	const user = (await env.AUTH.getUsers([userId]))[0];
	const allowed = !!user && !user.disabled && user.apps.includes(APP);
	const live = results.filter((d) => alive.has(d.session_id) && allowed && d.session_id !== to.except);
	const dead = results.filter((d) => !alive.has(d.session_id) || !allowed);
	const forget = (d: { id: string; fcm_token: string }) => env.DB.prepare("UPDATE devices SET fcm_token = NULL WHERE id = ? AND fcm_token = ?").bind(d.id, d.fcm_token);
	if (dead.length) {
		if (allowed) await Promise.all(dead.map((d) => fcm.send(d.fcm_token, SIGNED_OUT).catch((err) => console.error("FCM push failed", d.id, String(err)))));
		await env.DB.batch(dead.map(forget));
	}

	let delivered = 0;
	await Promise.all(
		live.map(async (d) => {
			try {
				const r = await fcm.send(d.fcm_token, data);
				if (r.ok) return void delivered++;
				console.error("FCM push failed", d.id, r.status, r.error);
				if (r.unregistered) await forget(d).run();
			} catch (err) {
				console.error("FCM push failed", d.id, String(err));
			}
		}),
	);
	return { devices: live.length, delivered };
}

/** Every minute: the phones whose next alarm is due look at their alarms now, also those that dropped the alarm itself. */
export async function wakePhones(env: AppEnv, at = now()): Promise<void> {
	const { results } = await env.DB.prepare("UPDATE devices SET wake_at = NULL WHERE wake_at <= ? RETURNING id, user_id").bind(at).all<{ id: string; user_id: number }>();
	const byUser = Map.groupBy(results, (d) => d.user_id);
	await Promise.all([...byUser].map(([userId, phones]) => pushToUser(env, userId, syncPush, { only: phones.map((d) => d.id) })));
}
