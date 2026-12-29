// Agents: made and revoked in Control. Each is one Coco Auth agent user with one key; Coco Auth keeps the key, the
// rights are kept here. An agent that was made stays listed once revoked, because history names it.
import { isAuthError, type AuthError } from "@coco/auth-sdk";
import { randomHex } from "@coco/worker-kit";
import { commitChange, record } from "./activity";
import { RIGHTS, type Owner, type Right } from "./caller";
import { Conflict, insert, must, mustChange } from "./db";
import { APP, HttpError, newId, now, type AppEnv } from "./lib";
import type { Fields } from "./target";
import { list, oneOf, requiredText } from "./validation";

export interface AgentInfo {
	id: string;
	name: string;
	rights: Right[];
	createdAt: number;
	lastSeenAt: number | null;
	revokedAt: number | null;
}

interface AgentRow {
	id: string;
	name: string;
	auth_user_id: number;
	key_id: number;
	rights: string;
	created_at: number;
	last_seen_at: number | null;
	revoked_at: number | null;
}
const COLUMNS = "id, name, auth_user_id, key_id, rights, created_at, last_seen_at, revoked_at";
const toAgent = (r: AgentRow): AgentInfo => ({ id: r.id, name: r.name, rights: JSON.parse(r.rights), createdAt: r.created_at, lastSeenAt: r.last_seen_at, revokedAt: r.revoked_at });

export async function listAgents(env: AppEnv): Promise<AgentInfo[]> {
	return (await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_agents ORDER BY revoked_at IS NOT NULL, created_at DESC, id`).all<AgentRow>()).results.map(toAgent);
}

export const countAgents = async (env: AppEnv): Promise<number> => (await env.DB.prepare("SELECT COUNT(*) AS n FROM jobs_agents WHERE revoked_at IS NULL").first<number>("n"))!;

/** Whether anybody works here for the owner: Coco itself or an assistant. Without, Coco Jobs is a job tracker, and says nothing of what only they do. */
export const isAssisted = async (env: AppEnv): Promise<boolean> =>
	!!(await env.DB.prepare("SELECT EXISTS (SELECT 1 FROM jobs_agents WHERE revoked_at IS NULL) OR (? AND EXISTS (SELECT 1 FROM jobs_settings WHERE coco_works = 1)) AS assisted").bind(env.AI ? 1 : 0).first<number>("assisted"));

/** Who does the next thing on a job, as the owner is told: Coco by itself and soon, or the assistant when it works next. */
export const whoWorks = async (env: AppEnv): Promise<"coco" | "assistant"> => (env.AI && (await env.DB.prepare("SELECT coco_works FROM jobs_settings WHERE id = 1").first<number>("coco_works")) ? "coco" : "assistant");

/** The names history uses for who isn't an agent. */
const TAKEN = ["owner", "system", "coco"];

function readName(v: unknown): string {
	const name = requiredText(v, "name", 60);
	if (TAKEN.includes(name.toLowerCase())) throw new HttpError(400, `An agent can't be called ${name}: history uses that name for someone else`);
	return name;
}

/** The rights in their usual order, each once. */
function readRights(v: unknown): Right[] {
	const given = new Set(list(v, "rights", RIGHTS.length, (r, what) => oneOf(r, what, RIGHTS)));
	if (!given.size) throw new HttpError(400, "rights is empty: an agent needs at least one");
	return RIGHTS.filter((r) => given.has(r));
}

/** SQL: no other live agent has this name. */
const NAME_FREE = "NOT EXISTS (SELECT 1 FROM jobs_agents a WHERE a.name = ? COLLATE NOCASE AND a.revoked_at IS NULL AND a.id <> ?)";

const nameTaken = (name: string) => new HttpError(409, `There already is an agent called ${name}`);

async function checkNameFree(env: AppEnv, name: string, id: string): Promise<void> {
	if (!(await env.DB.prepare(`SELECT ${NAME_FREE} AS free`).bind(name, id).first<number>("free"))) throw nameTaken(name);
}

const refused = (what: string, e: AuthError) => {
	console.error("Coco Auth refused", what, e.status, e.error);
	return new HttpError(502, `Coco Auth didn't ${what} (${e.message ?? e.error})`);
};

/** Makes the agent, its Coco Auth user and its key. The key is answered here and never again. */
export async function createAgent(env: AppEnv, owner: Owner, body: Fields): Promise<{ agent: AgentInfo; key: string }> {
	const id = newId();
	const name = readName(body.name);
	const rights = readRights(body.rights);
	await checkNameFree(env, name, id);

	const slug = name.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 40) || "agent";
	const made = await env.AUTH.createUser(owner.identity, { username: `jobs-agent-${slug}-${randomHex(4)}`, kind: "agent", apps: [APP] });
	if (isAuthError(made)) throw refused("make the agent", made);
	// Disabling the user ends its key too, so a failure on the way leaves nothing that could sign in.
	const discard = () => env.AUTH.updateUser(owner.identity, made.user.id, { disabled: true });
	const key = await env.AUTH.createApiKey(owner.identity, { name, userId: made.user.id });
	if (isAuthError(key)) {
		await discard();
		throw refused("make the key", key);
	}

	const at = now();
	const row = insert(env, "jobs_agents", { id, name, auth_user_id: made.user.id, key_id: key.id, rights: JSON.stringify(rights), created_at: at }, NAME_FREE, name, id);
	try {
		await commitChange(env, owner, [row, mustChange(env), record(env, owner, { action: "agent.add", targetType: "agent", targetId: id, summary: `Made the agent ${name}`, after: { name, rights } }, at)]);
	} catch (err) {
		await discard();
		throw err instanceof Conflict ? nameTaken(name) : err;
	}
	return { agent: { id, name, rights, createdAt: at, lastSeenAt: null, revokedAt: null }, key: key.key };
}

/** Gives an agent a new key, answered here and never again. The old one stops working. */
export async function renewKey(env: AppEnv, owner: Owner, id: string): Promise<{ agent: AgentInfo; key: string }> {
	const row = await getLive(env, id);
	const key = await env.AUTH.createApiKey(owner.identity, { name: row.name, userId: row.auth_user_id });
	if (isAuthError(key)) throw refused("make the key", key);
	try {
		await commitChange(env, owner, [
			env.DB.prepare("UPDATE jobs_agents SET key_id = ? WHERE id = ? AND key_id = ? AND revoked_at IS NULL").bind(key.id, id, row.key_id),
			mustChange(env),
			record(env, owner, { action: "agent.key", targetType: "agent", targetId: id, summary: `Gave the agent ${row.name} a new key` }),
		]);
	} catch (err) {
		await env.AUTH.revokeApiKey(owner.identity, key.id);
		throw err;
	}
	// It no longer opens anything here; this ends it in Coco Auth too.
	const old = await env.AUTH.revokeApiKey(owner.identity, row.key_id);
	if (isAuthError(old) && old.error !== "not_found") console.error("the old key wasn't revoked", old.status, old.error);
	return { agent: toAgent(row), key: key.key };
}

async function getLive(env: AppEnv, id: string): Promise<AgentRow> {
	const row = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_agents WHERE id = ?`).bind(id).first<AgentRow>();
	if (!row) throw new HttpError(404, "No such agent");
	if (row.revoked_at !== null) throw new HttpError(409, "This agent is revoked. Make a new one");
	return row;
}

/** The new rights count from the agent's next request. */
export async function updateAgent(env: AppEnv, owner: Owner, id: string, body: Fields): Promise<AgentInfo> {
	const row = await getLive(env, id);
	const from = { name: row.name, rights: JSON.parse(row.rights) as Right[] };
	const to = { name: body.name === undefined ? from.name : readName(body.name), rights: body.rights === undefined ? from.rights : readRights(body.rights) };
	if (JSON.stringify(from) !== JSON.stringify(to)) {
		await checkNameFree(env, to.name, id);
		await commitChange(env, owner, [
			must(env, NAME_FREE, to.name, id),
			env.DB.prepare("UPDATE jobs_agents SET name = ?, rights = ? WHERE id = ? AND name = ? AND rights = ? AND revoked_at IS NULL").bind(to.name, JSON.stringify(to.rights), id, row.name, row.rights),
			mustChange(env),
			record(env, owner, { action: "agent.edit", targetType: "agent", targetId: id, summary: `Changed the agent ${to.name}`, before: from, after: to }),
		]);
	}
	return { ...toAgent(row), ...to };
}

/** Revokes the key in Coco Auth first: if anything fails after that, the agent is locked out and revoking can be repeated. */
export async function revokeAgent(env: AppEnv, owner: Owner, id: string): Promise<void> {
	const row = await getLive(env, id);
	const r = await env.AUTH.revokeApiKey(owner.identity, row.key_id);
	if (isAuthError(r) && r.error !== "not_found") throw refused("revoke the key", r);
	const at = now();
	await commitChange(env, owner, [
		env.DB.prepare("UPDATE jobs_agents SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL").bind(at, id),
		mustChange(env),
		record(env, owner, { action: "agent.revoke", targetType: "agent", targetId: id, summary: `Revoked the agent ${row.name}` }, at),
	]);
}
