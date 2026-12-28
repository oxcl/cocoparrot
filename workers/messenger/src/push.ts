// Which phones get pushes, and how: the registration kept with each device row, and the check with Coco Auth before
// every delivery. The transports themselves are @coco/push. docs/messenger/API.md §5
import { deliver, endPush, keepContainers, type PushRegistration, type PushTarget, type PushTransport } from "@coco/push";
import { APP, loadGrants, type User } from "./auth";
import { now, type AppEnv } from "./lib";

/**
 * Phones that haven't talked to us for this long get no pushes: their Coco Auth session can't still be alive (refresh
 * tokens expire after 30 days without use), so a phone that was signed out or revoked elsewhere stops receiving message
 * contents after this at the latest. Every push also asks Coco Auth which sessions are still live and who may use
 * messenger, so a revoked or signed-out phone and a user who is disabled or lost the app are cut off at once (below).
 */
export const PUSH_MAX_IDLE_MS = 30 * 86_400_000;

type PushRow = { id: string; user_id: number; session_id: string | null; push_transport: PushTransport; push_token: string | null };
const COLS = "d.id, d.user_id, d.session_id, d.push_transport, d.push_token";

export async function pushRows(env: AppEnv, where: string, ...binds: (string | number)[]): Promise<PushRow[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLS} FROM messenger_devices d WHERE ${where}`).bind(...binds).all<PushRow>();
	return results;
}

/** Closes and forgets what the row's transport holds for the session the row is (or was) signed in with. */
export async function endPushOf(env: AppEnv, d: PushRow) {
	if (d.session_id) await endPush(env, { id: d.id, sessionId: d.session_id, transport: d.push_transport });
}

/** The phone chose how it gets its pushes. What it used before ends. */
export async function setPush(env: AppEnv, deviceId: string, push: PushRegistration) {
	const [before] = await pushRows(env, "d.id = ?", deviceId);
	await env.DB.batch([
		env.DB.prepare("UPDATE messenger_devices SET push_transport = ?, push_token = ? WHERE id = ?").bind(push.transport, push.token, deviceId),
		// One address is one phone: two rows of the same phone (two users signed in on it, a reset) must not both get pushes.
		env.DB.prepare("UPDATE messenger_devices SET push_transport = 'none', push_token = NULL WHERE push_transport = ? AND push_token = ? AND id <> ?").bind(
			push.transport,
			push.token,
			deviceId,
		),
	]);
	if (before && before.push_transport !== push.transport) await endPushOf(env, before);
}

/** These phones get nothing more until they register again. A phone that registered anew in the meantime is left alone. */
async function dropPush(env: AppEnv, phones: PushRow[]) {
	if (!phones.length) return;
	const dropped = await env.DB.batch(
		phones.map((d) =>
			env.DB.prepare(
				`UPDATE messenger_devices SET push_transport = 'none', push_token = NULL
				 WHERE id = ? AND session_id IS ? AND push_transport = ? AND push_token IS ?`,
			).bind(d.id, d.session_id, d.push_transport, d.push_token),
		),
	);
	await Promise.all(phones.filter((_, i) => dropped[i].meta.changes > 0).map((d) => endPushOf(env, d)));
}

/** Every phone of a user whose sessions just ended. */
export async function dropUserPush(env: AppEnv, userId: number) {
	await dropPush(env, await pushRows(env, "d.user_id = ? AND d.push_transport <> 'none'", userId));
}

/**
 * What a user may read just changed: messages waiting for their phones from lines they can't read any more are deleted
 * (they were checked when they were sent, not when the phone fetches them).
 */
export async function dropUnreadable(env: AppEnv, user: Pick<User, "id" | "kind">) {
	const grants = await loadGrants(env, user);
	if (!grants || grants.all?.read) return;
	const readable = [...grants.lines].filter(([, g]) => g.read).map(([line]) => String(line));
	const phones = await pushRows(env, "d.user_id = ? AND d.push_transport <> 'none'", user.id);
	await Promise.all(phones.map((d) => keepContainers(env, { id: d.id, transport: d.push_transport }, readable)));
}

/** Sends one data message to each of these phones that has push on and whose user may still get it. */
export async function pushTo(env: AppEnv, deviceIds: string[], data: Record<string, string>) {
	if (!deviceIds.length) return;
	const { results } = await env.DB.prepare(
		`SELECT ${COLS}, u.auth_user_id FROM messenger_devices d JOIN messenger_users u ON u.id = d.user_id
		 WHERE d.push_transport <> 'none' AND d.session_id IS NOT NULL AND d.last_seen_at > ? AND d.id IN (SELECT value FROM json_each(?))`,
	)
		.bind(now() - PUSH_MAX_IDLE_MS, JSON.stringify(deviceIds))
		.all<PushRow & { session_id: string; auth_user_id: number | null }>();
	if (!results.length) return;
	// A phone whose Coco Auth session ended (signed out, revoked from the console, expired) gets nothing more: its
	// registration is dropped until it signs in and registers again.
	const alive = new Set((await env.AUTH.liveCredentials({ sessionIds: [...new Set(results.map((d) => d.session_id))] })).sessionIds);
	// Only to people Coco Auth still knows as enabled and allowed to use messenger. Everyone else's phones are cut off the
	// same way: a phone left registered would go on showing "connected" and keep what was waiting for it.
	const ids = [...new Set(results.flatMap((d) => (d.auth_user_id === null ? [] : [d.auth_user_id])))];
	const profiles = new Map((ids.length ? await env.AUTH.getUsers(ids) : []).map((u) => [u.id, u]));
	const dead = results.filter((d) => {
		const u = d.auth_user_id === null ? undefined : profiles.get(d.auth_user_id);
		return !u || u.disabled || !u.apps.includes(APP) || !alive.has(d.session_id);
	});
	await dropPush(env, dead);
	const live = results.filter((d) => !dead.includes(d));
	const targets = live.map((row) => ({ id: row.id, sessionId: row.session_id, transport: row.push_transport, token: row.push_token, row }));
	const gone = await deliver<PushTarget & { row: PushRow }>(env, targets, data);
	await dropPush(env, gone.map((t) => t.row));
}
