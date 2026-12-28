// Who is calling. Identity (users, passwords, sessions, API keys) lives in Coco Auth; this file maps an authenticated
// Coco Auth identity to messenger's own user row (local id, feed start, grants) and to the client it uses (a paired
// phone, a web or app session, or an API key). docs/ARCHITECTURE.md §4.
import type { Identity } from "@coco/auth-sdk";
import { now, ONLINE_MS, type AppEnv, type Waiter } from "./lib";
import { showLinesOf } from "./tell";

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "messenger";

export const PERMS = ["read", "send", "organize"] as const;
export type Perm = (typeof PERMS)[number];
export type UserKind = "owner" | "member" | "agent";

export interface User {
	/** The local messenger user id (grants, read state, drafts and the outbox are keyed by it). */
	id: number;
	authUserId: number;
	username: string;
	kind: UserKind;
	feedSince: number;
}

export interface Perms {
	read: boolean;
	send: boolean;
	organize: boolean;
}

/** Who is calling: a user, through one of their clients. */
export interface Principal {
	user: User;
	identity: Identity;
	/** device = a paired phone (found by its Coco Auth session), session = any other signed-in client, key = an API key. */
	client: { kind: "session" | "device" | "key"; id: string; name: string };
	/** null = the owner: every permission on every line. */
	grants: { all: Perms | null; lines: Map<number, Perms> } | null;
	/** When the call came in: whatever it reads is at least this new. */
	at: number;
}

/** The local user the Coco Auth owner maps to. */
export const OWNER_ID = 1;

const ALL: Perms = { read: true, send: true, organize: true };
const NONE: Perms = { read: false, send: false, organize: false };

// ---------- Permissions ----------

export function permsFor(p: Principal, lineId: number): Perms {
	if (!p.grants) return ALL;
	const line = p.grants.lines.get(lineId);
	const all = p.grants.all;
	if (!line && !all) return NONE;
	return {
		read: !!(line?.read || all?.read),
		send: !!(line?.send || all?.send),
		organize: !!(line?.organize || all?.organize),
	};
}

export const can = (p: Principal, lineId: number, perm: Perm) => permsFor(p, lineId)[perm];

/** SQL fragment limiting `col` to the lines the caller may read. Ids come from our own DB (integers). */
export function readableClause(p: Principal, col: string): string {
	if (!p.grants || p.grants.all?.read) return "";
	const ids = [...p.grants.lines].filter(([, g]) => g.read).map(([id]) => Number(id)).filter(Number.isInteger);
	return ` AND ${col} IN (${ids.join(",") || "NULL"})`;
}

export const isOwner = (p: Principal) => p.user.kind === "owner";

// ---------- Identity → local user ----------

type UserRow = { id: number; auth_user_id: number | null; username: string; kind: UserKind; feed_since: number };

const toUser = (r: UserRow, authUserId: number): User => ({ id: r.id, authUserId, username: r.username, kind: r.kind, feedSince: r.feed_since });
const COLS = "id, auth_user_id, username, kind, feed_since";

/**
 * The local user row of a Coco Auth identity, created on first sight (just-in-time):
 *   1. the row already linked to this Coco Auth user;
 *   2. the Coco Auth owner ↔ local owner row (id 1), whatever its username;
 *   3. otherwise a new row (incoming messages older than now start out read for them).
 * The local username and kind follow Coco Auth (best effort for the username: never steals another row's name).
 */
export async function localUser(env: AppEnv, identity: Identity): Promise<User> {
	const authId = identity.userId;
	const kind: UserKind = identity.kind;
	let row = await env.DB.prepare(`SELECT ${COLS} FROM messenger_users WHERE auth_user_id = ?`).bind(authId).first<UserRow>();
	if (row && kind === "owner" && row.id !== OWNER_ID) row = null; // the owner always maps to the local owner row
	if (!row && kind === "owner") {
		// Exactly one owner in Coco Auth; make sure no other row holds that link, then claim row 1.
		const [, claimed] = await env.DB.batch([
			env.DB.prepare("UPDATE messenger_users SET auth_user_id = NULL WHERE auth_user_id = ? AND id <> ?").bind(authId, OWNER_ID),
			env.DB.prepare(`UPDATE messenger_users SET auth_user_id = ?, kind = 'owner' WHERE id = ? RETURNING ${COLS}`).bind(authId, OWNER_ID),
		]);
		row = (claimed.results[0] as UserRow | undefined) ?? null;
	}
	if (!row) {
		const t = now();
		const insert = (username: string) =>
			env.DB.prepare(
				`INSERT INTO messenger_users (username, kind, feed_since, created_at, auth_user_id) VALUES (?, ?, ?, ?, ?)
				 ON CONFLICT DO NOTHING RETURNING ${COLS}`,
			)
				.bind(username, kind, t, t, authId)
				.first<UserRow>();
		// Another local row (e.g. the owner row before the owner's first request) may use the name: keep a distinct one.
		row = (await insert(identity.username)) ?? (await insert(`${identity.username}#${authId}`));
		// Lost a race with a parallel first request of the same user.
		row ??= await env.DB.prepare(`SELECT ${COLS} FROM messenger_users WHERE auth_user_id = ?`).bind(authId).first<UserRow>();
		if (!row) throw new Error("could not create the local user");
	}
	if (row.kind !== kind || row.username !== identity.username) {
		await env.DB.prepare(
			`UPDATE messenger_users SET kind = ?1,
			   username = CASE WHEN EXISTS (SELECT 1 FROM messenger_users o WHERE o.username = ?2 AND o.id <> ?3) THEN username ELSE ?2 END
			 WHERE id = ?3`,
		)
			.bind(kind, identity.username, row.id)
			.run();
		row = (await env.DB.prepare(`SELECT ${COLS} FROM messenger_users WHERE id = ?`).bind(row.id).first<UserRow>())!;
	}
	return toUser(row, authId);
}

// ---------- Loading a principal ----------

export async function loadGrants(env: AppEnv, user: Pick<User, "id" | "kind">): Promise<Principal["grants"]> {
	if (user.kind === "owner") return null;
	// Stored grants, plus (for members) full access to the lines of the phones they paired themselves, whatever the
	// owner later writes into their grants.
	const { results } = await env.DB.prepare(
		`SELECT line_id, can_read, can_send, can_organize FROM messenger_grants WHERE user_id = ?1
		 UNION ALL
		 SELECT l.id, 1, 1, 1 FROM messenger_lines l JOIN messenger_devices d ON d.id = l.device_id WHERE d.user_id = ?1 AND ?2 = 'member'`,
	)
		.bind(user.id, user.kind)
		.all<{ line_id: number; can_read: number; can_send: number; can_organize: number }>();
	const grants: NonNullable<Principal["grants"]> = { all: null, lines: new Map() };
	for (const g of results) {
		const perms = { read: !!g.can_read, send: !!g.can_send, organize: !!g.can_organize };
		if (g.line_id === 0) grants.all = perms;
		else {
			const had = grants.lines.get(g.line_id);
			grants.lines.set(g.line_id, had ? { read: had.read || perms.read, send: had.send || perms.send, organize: had.organize || perms.organize } : perms);
		}
	}
	return grants;
}

/** The paired phone of a Coco Auth session, if any. */
export async function deviceOfSession(env: AppEnv, sessionId: string | undefined, userId: number) {
	if (!sessionId) return null;
	return env.DB.prepare("SELECT id, name, last_seen_at FROM messenger_devices WHERE session_id = ? AND user_id = ?")
		.bind(sessionId, userId)
		.first<{ id: string; name: string; last_seen_at: number }>();
}

/** The caller behind an authenticated Coco Auth identity. A session that registered a phone is that phone. */
export async function principalFor(env: AppEnv, ctx: Waiter, identity: Identity): Promise<Principal> {
	const at = now();
	const user = await localUser(env, identity);
	let client: Principal["client"];
	if (identity.via === "key") {
		client = { kind: "key", id: String(identity.keyId ?? ""), name: identity.clientName };
	} else {
		const device = await deviceOfSession(env, identity.sessionId, user.id);
		if (device) {
			client = { kind: "device", id: device.id, name: device.name };
			if (device.last_seen_at < now() - 60_000) {
				const seen = env.DB.prepare("UPDATE messenger_devices SET last_seen_at = ? WHERE id = ?").bind(now(), device.id).run();
				// After this long it was shown as offline.
				ctx.waitUntil(device.last_seen_at < now() - ONLINE_MS ? seen.then(() => showLinesOf(env, device.id)) : seen);
			}
		} else {
			client = { kind: "session", id: identity.sessionId ?? "", name: identity.clientName };
		}
	}
	return { user, identity, client, grants: await loadGrants(env, user), at };
}
