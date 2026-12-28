// History: one row per change, written in the batch of the change itself (change.ts), never read as the current state.
import { agentId, isOwner, type Actor, type Caller, type Owner } from "./caller";
import { commit } from "./db";
import { HttpError, now, type AppEnv } from "./lib";
import type { Fields } from "./target";
import { targetOf } from "./targets";
import { UUID } from "./validation";
import { activityVisible } from "./visible";

export type ActivityKind = "run" | "found" | "skipped" | "email" | "error" | "other";

/** What the list can be narrowed to, and the kind that is. */
const FILTERS: Record<string, ActivityKind | null> = { all: null, runs: "run", found: "found", skipped: "skipped", emails: "email", errors: "error" };

const PAGE = 50;

export interface Activity {
	id: number;
	at: number;
	actor: string;
	action: string;
	kind: ActivityKind;
	summary: string;
	jobId: string | null;
	runId: string | null;
	canUndo: boolean;
	undoneAt: number | null;
	before?: Fields | null;
	after?: Fields | null;
}

export interface ActivityRow {
	id: number;
	at: number;
	actor: string;
	action: string;
	kind: ActivityKind;
	target_type: string;
	target_id: string;
	job_id: string | null;
	run_id: string | null;
	summary: string;
	before: string | null;
	after: string | null;
	undone_at: number | null;
}
const COLUMNS = "id, at, actor, action, kind, target_type, target_id, job_id, run_id, summary, before, after, undone_at";

/** What to write about a change. `before` and `after` are what makes it undoable. */
export interface Entered {
	/** "material.add", "job.status"… */
	action: string;
	targetType: string;
	targetId: string;
	/** One plain sentence. */
	summary: string;
	kind?: ActivityKind;
	jobId?: string | null;
	runId?: string | null;
	before?: Fields;
	after?: Fields;
	/** When it happened, if that wasn't just now. */
	at?: number;
}

/** The statement that writes one or more of them down, in their order; it answers the rows. */
export function record(env: AppEnv, actor: Actor, entered: Entered | readonly Entered[], at = now()): D1PreparedStatement {
	const rows = [entered].flat().map((r) => ({
		...r,
		kind: r.kind ?? "other",
		before: r.before && JSON.stringify(r.before),
		after: r.after && JSON.stringify(r.after),
	}));
	const each = ["action", "kind", "targetType", "targetId", "jobId", "runId", "summary", "before", "after"].map((name) => `value ->> '$.${name}'`).join(", ");
	return env.DB.prepare(
		`INSERT INTO jobs_activity (at, actor, agent_id, action, kind, target_type, target_id, job_id, run_id, summary, before, after)
		 SELECT COALESCE(value ->> '$.at', ?), ?, ?, ${each} FROM json_each(?) ORDER BY key RETURNING ${COLUMNS}`,
	).bind(at, actor.name, agentId(actor), JSON.stringify(rows));
}

/** Runs the batch of a change, its {@link record} included, and tells the owner's request which rows it can undo. */
export async function commitChange(env: AppEnv, actor: Actor, statements: D1PreparedStatement[]): Promise<ActivityRow[]> {
	const written = (await commit(env, statements)).flatMap((r) => r.results as unknown as ActivityRow[]).filter((r) => r.target_type !== undefined && r.summary !== undefined);
	if (actor.kind === "owner") {
		actor.changes.push(...written.filter(undoable).map((r) => r.id));
		actor.wrote?.push(...written.map((r) => r.id));
	}
	return written;
}

/** Whether there is an undo for this kind of row at all. Whether it still fits is found out by trying. */
export const undoable = (row: ActivityRow): boolean => targetOf(row.target_type) !== undefined && row.before !== null && row.after !== null && row.undone_at === null;

export function toActivity(caller: Caller, r: ActivityRow): Activity {
	const owner = isOwner(caller);
	return {
		id: r.id,
		at: r.at,
		actor: r.actor,
		action: r.action,
		kind: r.kind,
		summary: r.summary,
		jobId: r.job_id,
		runId: r.run_id,
		canUndo: owner && undoable(r),
		undoneAt: r.undone_at,
		...(owner ? { before: r.before ? JSON.parse(r.before) : null, after: r.after ? JSON.parse(r.after) : null } : {}),
	};
}

export async function activityRow(env: AppEnv, caller: Caller, id: number): Promise<ActivityRow> {
	const row = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_activity WHERE id = ? AND ${activityVisible(caller)}`).bind(id).first<ActivityRow>();
	if (!row) throw new HttpError(404, "No such activity");
	return row;
}

/** These rows, oldest first. */
export async function activityOf(env: AppEnv, owner: Owner, ids: readonly number[]): Promise<Activity[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_activity WHERE id IN (SELECT value FROM json_each(?)) ORDER BY id`).bind(JSON.stringify(ids)).all<ActivityRow>();
	return results.map((r) => toActivity(owner, r));
}

/** The newest of one job, for its page. */
export async function jobActivity(env: AppEnv, owner: Owner, jobId: string, limit: number): Promise<Activity[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_activity WHERE job_id = ? ORDER BY id DESC LIMIT ?`).bind(jobId, limit).all<ActivityRow>();
	return results.map((r) => toActivity(owner, r));
}

/** Newest first. `job` and `run` narrow it to one of them, `before` is the `next` of the page before. */
export async function listActivity(env: AppEnv, caller: Caller, q: { filter?: string; job?: string; run?: string; before?: string }): Promise<{ activity: Activity[]; next: number | null }> {
	const filter = q.filter ?? "all";
	if (!Object.hasOwn(FILTERS, filter)) throw new HttpError(400, `filter must be one of: ${Object.keys(FILTERS).join(", ")}`);
	if (q.before !== undefined && !/^\d{1,15}$/.test(q.before)) throw new HttpError(400, "before must be the `next` of the page before");
	for (const id of [q.job, q.run]) if (id !== undefined && !UUID.test(id)) throw new HttpError(400, "job and run must be ids");
	const { results } = await env.DB.prepare(
		`SELECT ${COLUMNS} FROM jobs_activity
		 WHERE ${activityVisible(caller)} AND (?1 IS NULL OR kind = ?1) AND (?2 IS NULL OR job_id = ?2) AND (?3 IS NULL OR run_id = ?3) AND (?4 IS NULL OR id < ?4)
		 ORDER BY id DESC LIMIT ${PAGE + 1}`,
	)
		.bind(FILTERS[filter], q.job ?? null, q.run ?? null, q.before === undefined ? null : Number(q.before))
		.all<ActivityRow>();
	const page = results.slice(0, PAGE);
	return { activity: page.map((r) => toActivity(caller, r)), next: results.length > PAGE ? page[PAGE - 1].id : null };
}
