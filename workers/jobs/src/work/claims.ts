// Work from an agent's side: what waits, claiming it, handing in the result, giving it back. docs/jobs/API.md "Work".
import { commitChange } from "../activity";
import { isOwner, type Agent, type Caller } from "../caller";
import { again, Conflict, mustChange } from "../db";
import { HttpError, newId, now, type AppEnv } from "../lib";
import { priorityOf } from "../jobs/known";
import type { Fields } from "../target";
import { text, uuid } from "../validation";
import { judge } from "./judge";
import type { Kind } from "./kind";
import { CLAIM_MS, endAttempt, expireClaims, MAX_ATTEMPTS, SELECT_WORK, workName, WORK_NAMES, type WorkKind, type WorkRow } from "./lifecycle";
import { research } from "./research";
import { write } from "./write";

/** The kinds of work. Each needs the right of its own name. */
export const KINDS: Record<WorkKind, Kind> = { judge, research, write };
export const WORK_KINDS = Object.keys(KINDS) as WorkKind[];

export interface Work {
	id: string;
	kind: WorkKind;
	job: { id: string; title: string; company: string } | null;
	company: string;
	createdAt: number;
	attempts: number;
}

const toWork = (r: WorkRow): Work => ({
	id: r.id,
	kind: r.kind,
	job: r.job_id ? { id: r.job_id, title: r.job_title!, company: r.company ?? "" } : null,
	company: r.company ?? "",
	createdAt: r.created_at,
	attempts: r.attempts,
});

const mayDo = (caller: Caller): WorkKind[] => WORK_KINDS.filter((kind) => isOwner(caller) || caller.rights.has(kind));

/** SQL: when the job was posted, or else found. */
export const freshnessOf = (jobs: string): string => `COALESCE(unixepoch(${jobs}.posted_on) * 1000, ${jobs}.created_at)`;

/** What waits and this caller may do: the highest priority first, then the freshest job. Research counts as the best of the jobs waiting for it. */
export async function listWork(env: AppEnv, caller: Caller): Promise<Work[]> {
	await expireClaims(env);
	const best = (what: string) => `(SELECT MAX(${what}) FROM jobs j WHERE j.id = work.job_id OR (j.company_id = work.company_id AND j.status = 'shortlisted'))`;
	const { results } = await env.DB.prepare(
		`${SELECT_WORK} WHERE work.status = 'waiting' AND work.kind IN (SELECT value FROM json_each(?))
		 ORDER BY ${best(priorityOf("j"))} DESC, ${best(freshnessOf("j"))} DESC, work.created_at, work.id LIMIT 200`,
	)
		.bind(JSON.stringify(mayDo(caller)))
		.all<WorkRow>();
	return results.map(toWork);
}

/** The work, if this agent's key may do it. Claims that ran out have ended before it is read. */
async function workOf(env: AppEnv, agent: Agent, id: string): Promise<WorkRow> {
	await expireClaims(env);
	const row = await env.DB.prepare(`${SELECT_WORK} WHERE work.id = ?`).bind(id).first<WorkRow>();
	if (!row) throw new HttpError(404, "No such work. GET /work lists what waits");
	if (!agent.rights.has(row.kind)) throw new HttpError(403, `This is ${WORK_NAMES[row.kind]} work, and this key may not do it: it needs the right ${row.kind}`);
	return row;
}

const holds = (w: WorkRow, agent: Agent) => w.status === "claimed" && w.agent_id === agent.id;

/** Why there is nothing to claim or hand in any more, when that is so whoever asks. */
function over(w: WorkRow): HttpError | null {
	if (w.status === "done") return new HttpError(409, "This work is done already. GET /work lists what waits");
	if (w.status === "cancelled") return new HttpError(409, "This work isn't needed any more: its job has moved on. There is nothing left to do for it. GET /work lists what waits");
	if (w.status === "failed") return new HttpError(409, `This work failed ${MAX_ATTEMPTS} times and has stopped. Only the owner can start it again`);
	return null;
}

/** Gives the work to this agent for a while, with everything needed to do it. Asking again answers the same claim. */
export async function claimWork(env: AppEnv, agent: Agent, id: string, forMs = CLAIM_MS): Promise<Record<string, unknown>> {
	const w = await again(async () => {
		const row = await workOf(env, agent, id);
		if (holds(row, agent)) return row;
		const ended = over(row);
		if (ended) throw ended;
		if (row.status === "claimed") throw new HttpError(409, `Another agent is on this work until ${new Date(row.expires_at!).toISOString()}. GET /work lists what else waits`);
		const at = now();
		const [claim, expiresAt] = [newId(), at + forMs];
		const { meta } = await env.DB.prepare("UPDATE work SET status = 'claimed', agent_id = ?, claim = ?, claimed_at = ?, expires_at = ? WHERE id = ? AND status = 'waiting'").bind(agent.id, claim, at, expiresAt, id).run();
		if (!meta.changes) throw new Conflict();
		return { ...row, claim, expires_at: expiresAt };
	});
	return { work: toWork(w), claim: w.claim, expiresAt: w.expires_at, ...(await KINDS[w.kind].payload(env, agent, w)) };
}

/** Refuses a claim that isn't the one the work is held with, and says what became of it. */
function checkClaim(w: WorkRow, agent: Agent, claim: string): void {
	if (holds(w, agent) && w.claim === claim) return;
	if (w.agent_id === agent.id && w.claim === claim && w.status === "waiting") {
		throw new HttpError(409, `This claim has ended: it ran out after ${CLAIM_MS / 3_600_000} hours, or you released it. Nothing was saved. Claim the work again and use the new claim`);
	}
	throw over(w) ?? new HttpError(409, "This isn't the current claim of this work, so nothing was saved: it never was, or it ran out and the work went to somebody else. GET /work lists what waits");
}

const readClaim = (v: unknown) => {
	if (v === undefined) throw new HttpError(400, "claim is missing: the claim that POST /work/:id/claim answered");
	return uuid(v, "claim");
};

/** The kind of a piece of work, for reading its result. */
export const kindOf = async (env: AppEnv, agent: Agent, id: string): Promise<Kind> => KINDS[(await workOf(env, agent, id)).kind];

/** Takes the result. The same claim again answers what the first time answered, whatever is sent with it. */
export function completeWork(env: AppEnv, agent: Agent, id: string, { claim: sent, ...body }: Fields, runId: string | null): Promise<Record<string, unknown>> {
	const claim = readClaim(sent);
	return again(async () => {
		const w = await workOf(env, agent, id);
		if (w.status === "done" && w.agent_id === agent.id && w.claim === claim) return JSON.parse(w.result!);
		checkClaim(w, agent, claim);
		const at = now();
		const { result, statements, after } = await KINDS[w.kind].complete(env, agent, w, body, runId, at);
		await commitChange(env, agent, [
			env.DB.prepare("UPDATE work SET status = 'done', result = ?, done_at = ?, expires_at = NULL WHERE id = ? AND status = 'claimed' AND claim = ? AND expires_at > ?").bind(JSON.stringify(result), at, id, claim, at),
			mustChange(env),
			...statements,
		]);
		await after?.();
		return result;
	});
}

/** Gives the work back undone, which counts as an attempt. Doing it twice is fine. */
export async function releaseWork(env: AppEnv, agent: Agent, id: string, body: Fields, runId: string | null): Promise<void> {
	const claim = readClaim(body.claim);
	const problem = text(body.problem, "problem", 2000);
	await again(async () => {
		const w = await workOf(env, agent, id);
		if (w.agent_id === agent.id && w.claim === claim && (w.status === "waiting" || w.status === "failed")) return;
		checkClaim(w, agent, claim);
		await endAttempt(env, agent, w, { problem: problem || `${agent.name} gave it back without saying why.`, summary: `Gave back ${workName(w)}${problem ? `: ${problem}` : ""}`, runId }, now());
	});
}
