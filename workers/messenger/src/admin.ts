// Administration. Identity (creating people and agents, passwords, disabling, API keys) belongs to Coco Auth and is
// done through its RPC with the caller's identity as the actor (Coco Auth re-checks that it is the owner); messenger
// keeps only its own permissions (grants per line) and the local user rows. docs/messenger/API.md §4.
import { nothingMoreFrom } from "./attachments";
import { isAuthError, type AuthError, type PublicUser } from "@coco/auth-sdk";
import { endLive } from "@coco/live";
import type { PushTransport } from "@coco/push";
import { HttpError } from "@coco/worker-kit";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { APP, isOwner, OWNER_ID, type Principal, type UserKind } from "./auth";
import { ApiError, lineName } from "./core";
import { now, ONLINE_MS, type AppEnv, type Waiter } from "./lib";
import { dropUnreadable, dropUserPush, endPushOf, pushRows } from "./push";
import { showLines, showLinesOf, showUser } from "./tell";

export interface GrantInput {
	line: number; // 0 = every line
	read?: boolean;
	send?: boolean;
	organize?: boolean;
}

const ownerOnly = (p: Principal) => {
	if (!isOwner(p)) throw new ApiError(403, "Only the owner can do this");
};

/** A Coco Auth failure becomes this API's error (same status; Coco Auth's message, else its code). */
function check<R>(r: R): Exclude<R, { error: string }> {
	if (isAuthError(r)) throw new HttpError((r as AuthError).status as ContentfulStatusCode, (r as AuthError).message ?? (r as AuthError).error);
	return r as Exclude<R, { error: string }>;
}

function cleanGrants(grants: unknown): GrantInput[] {
	if (!Array.isArray(grants)) throw new ApiError(400, "grants must be an array of { line, read, send, organize }");
	return grants
		.filter((g): g is GrantInput => !!g && Number.isInteger((g as GrantInput).line) && (g as GrantInput).line >= 0)
		.map((g) => ({ line: g.line, read: g.read !== false, send: !!g.send, organize: !!g.organize }));
}

/** Replaces a user's grants, here and in what already waits for their phones. */
async function writeGrants(env: AppEnv, user: { id: number; kind: UserKind }, grants: GrantInput[]) {
	await env.DB.batch([
		env.DB.prepare("DELETE FROM messenger_grants WHERE user_id = ?").bind(user.id),
		...grants.map((g) =>
			env.DB.prepare("INSERT INTO messenger_grants (user_id, line_id, can_read, can_send, can_organize) VALUES (?, ?, ?, ?, ?)").bind(
				user.id,
				g.line,
				g.read ? 1 : 0,
				g.send ? 1 : 0,
				g.organize ? 1 : 0,
			),
		),
	]);
	await Promise.all([dropUnreadable(env, user), showUser(env, user.id)]);
}

/** Coco Auth profiles by id (getUsers takes at most 500 ids per call). */
async function authUsers(env: AppEnv, ids: number[]): Promise<Map<number, PublicUser>> {
	const out = new Map<number, PublicUser>();
	const unique = [...new Set(ids)];
	for (let i = 0; i < unique.length; i += 500) {
		for (const u of await env.AUTH.getUsers(unique.slice(i, i + 500))) out.set(u.id, u);
	}
	return out;
}

type LocalRow = { id: number; auth_user_id: number | null; username: string; kind: UserKind };

async function localRow(env: AppEnv, id: number) {
	return env.DB.prepare("SELECT id, auth_user_id, username, kind FROM messenger_users WHERE id = ?").bind(id).first<LocalRow>();
}

// ---------- Users ----------

export async function listUsers(env: AppEnv, p: Principal) {
	ownerOnly(p);
	const [users, grants, devices] = await Promise.all([
		env.DB.prepare("SELECT id, auth_user_id, username, kind, feed_since, created_at FROM messenger_users ORDER BY id").all<{
			id: number;
			auth_user_id: number | null;
			username: string;
			kind: UserKind;
			feed_since: number;
			created_at: number;
		}>(),
		env.DB.prepare("SELECT user_id, line_id, can_read, can_send, can_organize FROM messenger_grants").all<{
			user_id: number;
			line_id: number;
			can_read: number;
			can_send: number;
			can_organize: number;
		}>(),
		env.DB.prepare("SELECT id, user_id, name, last_seen_at FROM messenger_devices ORDER BY created_at").all<{
			id: string;
			user_id: number;
			name: string;
			last_seen_at: number;
		}>(),
	]);
	const profiles = await authUsers(env, users.results.flatMap((u) => (u.auth_user_id === null ? [] : [u.auth_user_id])));
	const keys = check(await env.AUTH.listApiKeys(p.identity)).keys.filter((k) => k.revokedAt === null);
	return {
		users: users.results.map((u) => {
			const a = u.auth_user_id === null ? undefined : profiles.get(u.auth_user_id);
			const kind = a?.kind ?? u.kind;
			return {
				id: u.id,
				authUserId: u.auth_user_id,
				username: a?.username ?? u.username,
				kind,
				hasPassword: kind !== "agent",
				mfa: a?.mfa ?? false,
				feedSince: u.feed_since,
				createdAt: u.created_at,
				/** Disabled in Coco Auth, or no longer allowed to use messenger. */
				disabled: a ? a.disabled || !a.apps.includes(APP) : false,
				grants:
					kind === "owner"
						? [{ line: 0, read: true, send: true, organize: true }]
						: grants.results
								.filter((g) => g.user_id === u.id)
								.map((g) => ({ line: g.line_id, read: !!g.can_read, send: !!g.can_send, organize: !!g.can_organize })),
				keys: keys
					.filter((k) => u.auth_user_id !== null && k.userId === u.auth_user_id)
					.map((k) => ({ id: k.id, name: k.name, createdAt: k.createdAt, lastUsedAt: k.lastUsedAt })),
				devices: devices.results
					.filter((d) => d.user_id === u.id)
					.map((d) => ({ id: d.id, name: d.name, lastSeenAt: d.last_seen_at })),
			};
		}),
	};
}

/** The local row for a Coco Auth user the owner just created or added. */
async function localRowFor(env: AppEnv, user: PublicUser, feedSince: number): Promise<number> {
	const linked = await env.DB.prepare("SELECT id FROM messenger_users WHERE auth_user_id = ?").bind(user.id).first<{ id: number }>();
	if (linked) return linked.id;
	const insert = (username: string) =>
		env.DB.prepare("INSERT INTO messenger_users (username, kind, feed_since, created_at, auth_user_id) VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING RETURNING id")
			.bind(username, user.kind, feedSince, now(), user.id)
			.first<{ id: number }>();
	const row = (await insert(user.username)) ?? (await insert(`${user.username}#${user.id}`));
	if (!row) throw new ApiError(409, "That username is taken");
	return row.id;
}

/**
 * Create a member (a person: signs in with a password, can pair phones) or an agent (API keys only) in Coco Auth, with
 * access to messenger, plus the local row and its grants. `authUserId` instead adds an existing Coco Auth user (e.g.
 * someone who only had mail) to messenger. Members created without a password get a generated one, returned once.
 */
export async function createUser(
	env: AppEnv,
	p: Principal,
	input: { username?: string; kind?: string; password?: string; grants?: unknown; feed?: "new" | "all"; keyName?: string; authUserId?: number },
) {
	ownerOnly(p);
	const grants = cleanGrants(input.grants ?? []);
	const feedSince = input.feed === "all" ? 0 : now();
	let user: PublicUser;
	let password: string | undefined;
	if (input.authUserId !== undefined) {
		if (!Number.isInteger(input.authUserId)) throw new ApiError(400, "authUserId must be a Coco Auth user id");
		const found = (await authUsers(env, [input.authUserId])).get(input.authUserId);
		if (!found) throw new ApiError(404, "No such Coco Auth user");
		if (found.kind === "owner") throw new ApiError(400, "The owner already has every app");
		user = found.apps.includes(APP) ? found : check(await env.AUTH.updateUser(p.identity, found.id, { apps: [...found.apps, APP] })).user;
	} else {
		const kind = input.kind === "agent" ? "agent" : input.kind === "member" ? "member" : null;
		if (!kind) throw new ApiError(400, "kind must be 'member' or 'agent'");
		const username = input.username?.trim().toLowerCase() ?? "";
		const created = check(
			await env.AUTH.createUser(p.identity, { username, kind, apps: [APP], ...(kind === "member" && input.password ? { password: input.password } : {}) }),
		);
		user = created.user;
		password = created.password;
	}
	const id = await localRowFor(env, user, feedSince);
	await writeGrants(env, { id, kind: user.kind }, grants);
	const key = user.kind === "agent" ? await createKey(env, p, { name: input.keyName || `${user.username} key`, userId: id }) : null;
	return { id, authUserId: user.id, username: user.username, kind: user.kind, ...(password ? { password } : {}), key };
}

/**
 * The owner sets a user's grants here. `disabled` and `password` are forwarded to Coco Auth: disabling turns the Coco
 * account off for every app and ends all of its sessions and keys. Your own password is changed in Coco Auth.
 */
export async function updateUser(
	env: AppEnv,
	p: Principal,
	userId: number,
	input: { password?: string; disabled?: boolean; grants?: unknown },
) {
	if (userId === p.user.id && input.password !== undefined) {
		throw new ApiError(400, "Change your own password in the Coco Auth console (it needs your current password)");
	}
	ownerOnly(p);
	if (userId === OWNER_ID && input.disabled) throw new ApiError(400, "The owner can't be disabled");
	const user = await localRow(env, userId);
	if (!user) throw new ApiError(404, "No such user");
	if (input.grants !== undefined && user.kind !== "owner") await writeGrants(env, user, cleanGrants(input.grants));
	if (input.disabled !== undefined || input.password !== undefined) {
		if (user.auth_user_id === null) throw new ApiError(404, "No such user"); // only the owner row before the owner's first request
		if (input.password !== undefined && typeof input.password !== "string") throw new ApiError(400, "password must be a string");
		check(
			await env.AUTH.updateUser(p.identity, user.auth_user_id, {
				...(input.disabled !== undefined ? { disabled: !!input.disabled } : {}),
				...(input.password !== undefined ? { password: input.password } : {}),
			}),
		);
		// Coco Auth ended their sessions: their phones and open screens hear nothing more.
		if (input.disabled || input.password !== undefined) await Promise.all([dropUserPush(env, userId), endLive(env, userId)]);
	}
	return { ok: true };
}

// ---------- API keys (stored in Coco Auth; a key acts as its user) ----------

export async function createKey(env: AppEnv, p: Principal, input: { name?: string; userId?: number }) {
	const userId = input.userId ?? p.user.id;
	if (userId !== p.user.id) ownerOnly(p);
	const user = await localRow(env, userId);
	if (!user) throw new ApiError(404, "No such user");
	const authUserId = userId === p.user.id ? p.user.authUserId : user.auth_user_id;
	if (authUserId === null) throw new ApiError(404, "No such user"); // only the owner row before the owner's first request
	const name = (input.name?.trim() || "API key").slice(0, 80);
	const k = check(await env.AUTH.createApiKey(p.identity, { name, userId: authUserId }));
	return { id: k.id, name: k.name, userId, key: k.key };
}

/** Live keys: your own; the owner sees the keys of every messenger user. */
export async function listKeys(env: AppEnv, p: Principal) {
	const keys = check(await env.AUTH.listApiKeys(p.identity)).keys.filter((k) => k.revokedAt === null);
	const { results } = await env.DB.prepare("SELECT id, auth_user_id, username FROM messenger_users WHERE auth_user_id IN (SELECT value FROM json_each(?))")
		.bind(JSON.stringify([...new Set(keys.map((k) => k.userId))]))
		.all<{ id: number; auth_user_id: number; username: string }>();
	const local = new Map(results.map((r) => [r.auth_user_id, r]));
	return {
		keys: keys.flatMap((k) => {
			const u = local.get(k.userId);
			if (!u) return [];
			return [{ id: k.id, userId: u.id, authUserId: k.userId, username: u.username, name: k.name, createdAt: k.createdAt, lastUsedAt: k.lastUsedAt }];
		}),
	};
}

export async function revokeKey(env: AppEnv, p: Principal, id: number) {
	check(await env.AUTH.revokeApiKey(p.identity, id));
	return { ok: true };
}

// ---------- Lines and phones (owner) ----------

export async function updateLine(env: AppEnv, ctx: Waiter, p: Principal, id: number, input: { label?: string | null; removed?: boolean }) {
	ownerOnly(p);
	const label = input.label === undefined ? undefined : input.label?.trim().slice(0, 60) || null;
	const r = await env.DB.prepare(
		`UPDATE messenger_lines SET label = CASE WHEN ?1 THEN ?2 ELSE label END,
		   removed_at = CASE WHEN ?3 IS NULL THEN removed_at WHEN ?3 = 1 THEN ?4 ELSE NULL END, updated_at = ?4 WHERE id = ?5`,
	)
		.bind(label !== undefined ? 1 : 0, label ?? null, input.removed === undefined ? null : input.removed ? 1 : 0, now(), id)
		.run();
	if (!r.meta.changes) throw new ApiError(404, "No such line");
	ctx.waitUntil(showLines(env, [id]));
	return { ok: true };
}

export async function listDevices(env: AppEnv, p: Principal) {
	const { results } = await env.DB.prepare(
		`SELECT d.id, d.name, d.user_id, u.username, d.created_at, d.last_seen_at, d.push_transport AS push, d.session_id IS NOT NULL AS paired
		 FROM messenger_devices d JOIN messenger_users u ON u.id = d.user_id WHERE ? = 1 OR d.user_id = ? ORDER BY d.created_at`,
	)
		.bind(isOwner(p) ? 1 : 0, p.user.id)
		.all<{ id: string; name: string; user_id: number; username: string; created_at: number; last_seen_at: number; push: PushTransport; paired: number }>();
	const { results: lines } = await env.DB.prepare("SELECT id, device_id, label, number, slot FROM messenger_lines WHERE removed_at IS NULL").all<{
		id: number;
		device_id: string;
		label: string | null;
		number: string | null;
		slot: number | null;
	}>();
	const t = now();
	return {
		devices: results.map((d) => ({
			id: d.id,
			name: d.name,
			userId: d.user_id,
			username: d.username,
			createdAt: d.created_at,
			lastSeenAt: d.last_seen_at,
			online: d.paired === 1 && t - d.last_seen_at < ONLINE_MS,
			/** false: the phone has no Coco Auth session here any more (sign in on the phone again). */
			paired: d.paired === 1,
			/** How the phone gets its pushes ("none": it only checks by itself). */
			push: d.push,
			lines: lines.filter((l) => l.device_id === d.id).map((l) => ({ id: l.id, name: lineName(l) })),
		})),
	};
}

/**
 * Unpair a phone: its Coco Auth session is ended (so its access token stops working everywhere) and its lines leave the
 * sidebar. Its messages stay. The session ends first: if Coco Auth can't be reached nothing has changed, and removing the
 * phone again does all of it.
 */
export async function removeDevice(env: AppEnv, ctx: Waiter, p: Principal, id: string) {
	const [phone] = await pushRows(env, "d.id = ? AND (? = 1 OR d.user_id = ?)", id, isOwner(p) ? 1 : 0, p.user.id);
	if (!phone) throw new ApiError(404, "No such phone");
	if (phone.session_id) await env.AUTH.logout(phone.session_id);
	const t = now();
	await env.DB.batch([
		env.DB.prepare("DELETE FROM messenger_devices WHERE id = ?").bind(id),
		env.DB.prepare("UPDATE messenger_lines SET removed_at = ? WHERE device_id = ? AND removed_at IS NULL").bind(t, id),
		// Nothing else can send these: say so instead of leaving them waiting forever.
		env.DB.prepare(
			`UPDATE messenger_outbox SET status = 'failed', error = 'The phone for this line was disconnected', updated_at = ?
			 WHERE status IN ('pending', 'sending') AND line_id IN (SELECT id FROM messenger_lines WHERE device_id = ?)`,
		).bind(t, id),
		nothingMoreFrom(env, id),
	]);
	await endPushOf(env, phone);
	if (phone.session_id) await endLive(env, phone.user_id, phone.session_id);
	ctx.waitUntil(showLinesOf(env, id));
	return { ok: true };
}
