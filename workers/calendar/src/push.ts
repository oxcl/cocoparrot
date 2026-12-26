// Telling the user's phones that something changed. The phones keep their own alarms, also offline; push is only the
// "sync now" nudge, plus the test notice. The transports are @coco/push; the payload is docs/SHARED.md §5.
import { deliver, endPush, isSupported, type PushRegistration, type PushTransport } from "@coco/push";
import { APP, now, type AppEnv } from "./lib";

/**
 * Phones that haven't talked to us for this long get nothing (their Coco Auth session can't still be alive). A phone
 * on the socket can stay connected longer than this without a new request, so for those only the session counts.
 */
export const PUSH_MAX_IDLE_MS = 30 * 86_400_000;

/** Shown to a phone whose Coco Auth session has ended, once, so the person knows the calendar no longer syncs. */
const SIGNED_OUT = { kind: "notice", app: APP, notice: "signed-out", message: "Coco Calendar was signed out, so it no longer syncs. Open the app and sign in again." };

export const syncPush = { kind: "sync", app: APP };
export const testPush = { kind: "notice", app: APP, notice: "test", message: "This is a test. Coco Calendar can reach this phone." };

export interface PushResult {
	/** Phones that could have received it. */
	devices: number;
	/** Phones it was handed to: accepted by FCM, or written to an open socket. */
	delivered: number;
	/** Phones that aren't connected now and get it when they connect. */
	waiting: number;
}

/** What a device row says about its push. */
export interface PushRow {
	id: string;
	session_id: string | null;
	push_transport: PushTransport;
	push_token: string | null;
}
export const PUSH_COLUMNS = "id, session_id, push_transport, push_token";

const target = (d: PushRow) => ({ id: d.id, sessionId: d.session_id!, transport: d.push_transport, token: d.push_token });

/** Closes and forgets what the row's transport holds for the session the row is (or was) signed in with. */
export async function endPushOf(env: AppEnv, d: PushRow): Promise<void> {
	if (d.session_id) await endPush(env, target(d));
}

/** The phone chose how it gets its pushes. What it used before ends. */
export async function setPush(env: AppEnv, deviceId: string, push: PushRegistration): Promise<void> {
	const before = await env.DB.prepare(`SELECT ${PUSH_COLUMNS} FROM devices WHERE id = ?`).bind(deviceId).first<PushRow>();
	await env.DB.batch([
		env.DB.prepare("UPDATE devices SET push_transport = ?, push_token = ? WHERE id = ?").bind(push.transport, push.token, deviceId),
		// One token is one phone: two rows of the same phone (two users signed in on it, a reset) must not both get pushes.
		env.DB.prepare("UPDATE devices SET push_transport = 'none', push_token = NULL WHERE push_transport = ? AND push_token = ? AND id <> ?").bind(push.transport, push.token, deviceId),
	]);
	if (before && before.push_transport !== push.transport) await endPushOf(env, before);
}

/**
 * Sends `data` to every phone of a user, or to those in `only` (ids), except the one signed in with `except` (the one that made
 * the change).
 * A phone whose session ended gets nothing more until it registers again: it is told "signed out" once (unless the
 * user was disabled or lost access) and its registration ends. A token FCM no longer knows is forgotten.
 */
export async function pushToUser(env: AppEnv, userId: number, data: Record<string, string>, to: { only?: string[]; except?: string } = {}): Promise<PushResult> {
	const { results } = await env.DB.prepare(
		`SELECT ${PUSH_COLUMNS} FROM devices WHERE user_id = ? AND push_transport <> 'none' AND session_id IS NOT NULL AND (push_transport = 'socket' OR last_seen_at > ?)`,
	)
		.bind(userId, now() - PUSH_MAX_IDLE_MS)
		.all<PushRow & { session_id: string }>();
	const phones = results.filter((d) => isSupported(env, d.push_transport) && (!to.only || to.only.includes(d.id)));
	if (!phones.length) return { devices: 0, delivered: 0, waiting: 0 };

	const alive = new Set((await env.AUTH.liveCredentials({ sessionIds: [...new Set(phones.map((d) => d.session_id))] })).sessionIds);
	const user = (await env.AUTH.getUsers([userId]))[0];
	const allowed = !!user && !user.disabled && user.apps.includes(APP);
	const usable = (d: (typeof phones)[number]) => allowed && alive.has(d.session_id);

	/** Turns a phone's push off. False when it registered again meanwhile. */
	const forget = async (d: PushRow) => {
		const r = await env.DB.prepare("UPDATE devices SET push_transport = 'none', push_token = NULL WHERE id = ? AND session_id = ? AND push_transport = ? AND push_token IS ?")
			.bind(d.id, d.session_id, d.push_transport, d.push_token)
			.run();
		return r.meta.changes > 0;
	};
	// Forgetting comes first, so that of two pushes at once only one sends the notice.
	const drop = async (d: (typeof phones)[number]) => {
		if (!(await forget(d))) return;
		if (allowed) await deliver(env, [target(d)], SIGNED_OUT);
		await endPushOf(env, d);
	};

	const live = phones.filter((d) => usable(d) && d.session_id !== to.except);
	const result = { devices: live.length, delivered: 0, waiting: 0 };
	const send = async () => {
		const targets = live.map((row) => ({ ...target(row), row }));
		const gone = await deliver(env, targets, data, (_, r) => {
			if (r.ok) result[r.waiting ? "waiting" : "delivered"]++;
		});
		await Promise.all(gone.map(async ({ row }) => (await forget(row)) && (await endPushOf(env, row))));
	};
	await Promise.all([send(), ...phones.filter((d) => !usable(d)).map(drop)]);
	return result;
}

/** Every minute: the phones whose next alarm is due look at their alarms now, also those that dropped the alarm itself. */
export async function wakePhones(env: AppEnv, at = now()): Promise<void> {
	const { results } = await env.DB.prepare("UPDATE devices SET wake_at = NULL WHERE wake_at <= ? RETURNING id, user_id").bind(at).all<{ id: string; user_id: number }>();
	const byUser = Map.groupBy(results, (d) => d.user_id);
	await Promise.all([...byUser].map(([userId, phones]) => pushToUser(env, userId, syncPush, { only: phones.map((d) => d.id) })));
}
