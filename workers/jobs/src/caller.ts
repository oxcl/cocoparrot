// Who is calling: the owner (a Coco Auth session opened for jobs) or an agent (its own key, made in Control).
// Nobody else, and an API key never is the owner. docs/jobs/API.md "Who may call".
import type { Identity } from "@coco/auth-sdk";
import { createMiddleware } from "hono/factory";
import { HttpError, now, type AppEnv } from "./lib";

/** `search`: finds jobs. `work`: does everything that is to be done with them. `manage`: changes what the owner can. */
export const RIGHTS = ["search", "work", "manage"] as const;
export type Right = (typeof RIGHTS)[number];

/** What `manage` brings along. Not the work. */
const MANAGE_INCLUDES: readonly Right[] = ["search"];

export interface Owner {
	kind: "owner";
	/** `Coco` when it does what the owner just told it ({@link onTheirWord}). */
	name: "owner" | "Coco";
	userId: number;
	username: string;
	sessionId: string;
	clientName: string;
	/** For the calls Coco Auth makes on the owner's behalf (agents). */
	identity: Identity;
	/** The undoable activity rows this request wrote, oldest first: the X-Activity header. */
	changes: number[];
	/** All the rows, when somebody wants to know them. */
	wrote?: number[];
}

export interface Agent {
	kind: "agent";
	id: string;
	name: string;
	rights: ReadonlySet<Right>;
}

export type Caller = Owner | Agent;

/** Coco itself, who answers the owner (jobs/talk.ts): an agent without a key, so nobody can call as it. */
export const COCO: Agent = { kind: "agent", id: "coco", name: "Coco", rights: new Set() };

/** Coco doing what the owner just said in the chat (chat/tools.ts): it may what they may, and history says that it was Coco. */
export const onTheirWord = (): Owner & { wrote: number[] } => ({
	kind: "owner",
	name: COCO.name as "Coco",
	userId: 0,
	username: "",
	sessionId: "",
	clientName: "",
	get identity(): never {
		throw new Error("Coco has no sign-in of its own");
	},
	changes: [],
	wrote: [],
});

/** What time brings about (cron.ts) is nobody's doing. */
export const SYSTEM = { kind: "system", name: "system" } as const;

/** Who history says did something. */
export type Actor = Caller | typeof SYSTEM;

export const isOwner = (caller: Caller): caller is Owner => caller.kind === "owner";
export const agentId = (actor: Actor): string | null => (actor.kind === "agent" ? actor.id : null);

/** The rights a key works with: the stored ones and what they include. */
export const effectiveRights = (stored: readonly Right[]): ReadonlySet<Right> => new Set(stored.includes("manage") ? [...stored, ...MANAGE_INCLUDES] : stored);

/** "Last seen" is written at most this often. */
const SEEN_EVERY_MS = 60_000;

async function agentOf(env: AppEnv, identity: Identity): Promise<Agent | null> {
	const row = await env.DB.prepare("SELECT id, name, rights, last_seen_at, quiet_since FROM jobs_agents WHERE key_id = ? AND auth_user_id = ? AND revoked_at IS NULL")
		.bind(identity.keyId ?? -1, identity.userId)
		.first<{ id: string; name: string; rights: string; last_seen_at: number | null; quiet_since: number | null }>();
	if (!row) return null;
	const at = now();
	if (row.quiet_since !== null || at - (row.last_seen_at ?? 0) > SEEN_EVERY_MS) {
		await env.DB.batch([
			env.DB.prepare("UPDATE jobs_agents SET last_seen_at = ?, quiet_since = NULL WHERE id = ?").bind(at, row.id),
			// That it went quiet isn't news any more.
			...(row.quiet_since === null ? [] : [env.DB.prepare("UPDATE jobs_items SET state = 'cancelled', closed_at = ? WHERE type = 'quiet' AND ref_id = ? AND state = 'open'").bind(at, row.id)]),
		]);
	}
	return { kind: "agent", id: row.id, name: row.name, rights: effectiveRights(JSON.parse(row.rights)) };
}

/** Null for whoever is neither the owner nor one of the agents. */
export async function callerOf(env: AppEnv, i: Identity): Promise<Caller | null> {
	if (i.via === "session" && i.kind === "owner" && i.sessionId) {
		return { kind: "owner", name: "owner", userId: i.userId, username: i.username, sessionId: i.sessionId, clientName: i.clientName, identity: i, changes: [] };
	}
	return i.via === "key" && i.kind === "agent" ? agentOf(env, i) : null;
}

/** After cocoAuth: sets `caller`, or refuses with 403 whoever is neither the owner nor one of the agents. */
export const identifyCaller = createMiddleware<{ Bindings: AppEnv; Variables: { identity: Identity; caller: Caller } }>(async (c, next) => {
	const caller = await callerOf(c.env, c.var.identity);
	if (!caller) {
		throw new HttpError(
			403,
			c.var.identity.via === "key"
				? "This key isn't an agent of Coco Jobs. The owner makes agents and their keys in Control; a key of the owner's own user never works here."
				: "Coco Jobs is only for its owner.",
		);
	}
	c.set("caller", caller);
	await next();
});
