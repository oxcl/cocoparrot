// Work from an agent's side: what is next, handing in the result, giving it back. docs/jobs/API.md "Work".
import { commitChange } from "../activity";
import type { Agent } from "../caller";
import { again, Conflict, mustChange, NEW_ID } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import { priorityOf } from "../jobs/known";
import { getSettings } from "../settings";
import type { Fields } from "../target";
import { text, uuid } from "../validation";
import { judge } from "./judge";
import type { Kind } from "./kind";
import { AT_ONCE, CLAIM_MS, endAttempt, expireClaims, MAX_ATTEMPTS, SELECT_WORK, workName, WRITES_FROM, type WorkKind, type WorkRow } from "./lifecycle";
import { message } from "./message";
import { research } from "./research";
import { RULES } from "./rules";
import { write } from "./write";

export const KINDS: Record<WorkKind, Kind> = { judge, research, write, message };
export const WORK_KINDS = Object.keys(KINDS) as WorkKind[];

/** How many pieces are given out together: they share the profile, and what is learned from one helps with the next. */
export const BATCH: Record<WorkKind, number> = { judge: 5, research: 3, write: 1, message: 1 };

/** SQL: when the job was posted, or else found. */
const freshnessOf = (jobs: string): string => `COALESCE(unixepoch(${jobs}.posted_on) * 1000, ${jobs}.created_at)`;

/** How many applications are with the owner. */
const openApplications = async (env: AppEnv): Promise<number> =>
	(await env.DB.prepare("SELECT COUNT(*) AS n FROM cvs JOIN jobs ON jobs.id = cvs.job_id WHERE jobs.status IN ('preparing', 'ready')").first<number>("n"))!;

/**
 * What can be done now, first things first: messages for what was sent, while it is fresh, applications (those the owner
 * said something about before new ones, and new ones only while there is `room` with the owner), research that leads to one, judging, other research. In each the best
 * job first, then the freshest; what failed before comes last. Research counts as the best of the jobs waiting for it.
 */
async function waiting(env: AppEnv, room: boolean): Promise<{ id: string; kind: WorkKind; stage: number }[]> {
	const best = (what: string) => `(SELECT MAX(${what}) FROM jobs j WHERE j.id = work.job_id OR (j.company_id = work.company_id AND j.status = 'shortlisted'))`;
	const { results } = await env.DB.prepare(
		`SELECT id, kind, CASE WHEN kind = 'message' THEN 0 WHEN kind = 'write' THEN IIF(begun, 1, 2) WHEN kind = 'judge' THEN 4 WHEN priority >= ${WRITES_FROM} THEN 3 ELSE 5 END AS stage
		 FROM (SELECT work.id, work.kind, work.attempts, work.created_at, cvs.job_id IS NOT NULL AS begun, ${best(priorityOf("j"))} AS priority, ${best(freshnessOf("j"))} AS fresh
		       FROM work LEFT JOIN cvs ON cvs.job_id = work.job_id WHERE work.status = 'waiting')
		 WHERE kind <> 'write' OR begun OR (? AND priority >= ${WRITES_FROM})
		 ORDER BY stage, attempts, priority DESC, fresh DESC, created_at, id`,
	)
		.bind(room ? 1 : 0)
		.all<{ id: string; kind: WorkKind; stage: number }>();
	return results;
}

const heldBy = async (env: AppEnv, agent: Agent): Promise<WorkRow[]> =>
	(await env.DB.prepare(`${SELECT_WORK} WHERE work.status = 'claimed' AND work.agent_id = ? ORDER BY work.claimed_at, work.created_at, work.id`).bind(agent.id).all<WorkRow>()).results;

/** Gives these pieces to the agent for a while, as far as they still wait. */
export async function hold(env: AppEnv, agent: Agent, ids: readonly string[]): Promise<void> {
	const at = now();
	await env.DB.prepare(`UPDATE work SET status = 'claimed', agent_id = ?, claim = ${NEW_ID}, claimed_at = ?, expires_at = ? WHERE id IN (SELECT value FROM json_each(?)) AND status = 'waiting'`)
		.bind(agent.id, at, at + CLAIM_MS, JSON.stringify(ids))
		.run();
}

/** Work of one kind as it is given out: with how it is done and everything needed to do it. */
export async function handOut(env: AppEnv, agent: Agent, rows: readonly WorkRow[]): Promise<Record<string, unknown>> {
	const { kind } = rows[0];
	const { about, gives, fields, example, rules, shared, payload } = KINDS[kind];
	const [{ guideText }, common, work] = await Promise.all([
		getSettings(env),
		shared(env, agent),
		Promise.all(
			rows.map(async (w) => ({
				id: w.id,
				claim: w.claim,
				expiresAt: w.expires_at,
				...(w.last_problem && { lastProblem: w.last_problem }),
				...(await payload(env, agent, w)),
			})),
		),
	]);
	return { kind, how: { about, gives, result: fields, example, rules: [...rules, ...RULES] }, rules: guideText, ...common, work };
}

/**
 * What the agent does next: a small batch of one kind, or `kind: null` when there is nothing. What it was given and
 * hasn't handed in comes first, with the same claims, so asking again is safe and nothing is forgotten.
 */
export async function nextWork(env: AppEnv, agent: Agent): Promise<Record<string, unknown>> {
	await expireClaims(env);
	return again(async () => {
		const [mine, applications] = await Promise.all([heldBy(env, agent), openApplications(env)]);
		const waits = await waiting(env, applications < AT_ONCE);
		const batch = mine.length ? [] : waits.filter((w) => w.stage === waits[0].stage).slice(0, BATCH[waits[0]?.kind]);
		if (!mine.length && !batch.length) {
			const full = applications >= AT_ONCE ? ` ${applications} applications are with the owner, in Today. New ones are written once fewer than ${AT_ONCE} are.` : "";
			return { kind: null, work: [], left: 0, then: `Nothing is left to do. Stop here, and tell the owner in a few sentences what you did.${full}` };
		}
		if (batch.length) await hold(env, agent, batch.map((w) => w.id));
		const held = mine.length ? mine : await heldBy(env, agent);
		// Another agent was faster.
		if (!held.length) throw new Conflict();
		const rows = held.filter((w) => w.kind === held[0].kind);
		return {
			...(await handOut(env, agent, rows)),
			left: waits.length - batch.length + held.length - rows.length,
			then: "Do each piece of `work` and hand it in with `POST /work/:id/complete`, or give it back with `POST /work/:id/release` when you can't. Then ask `POST /work/next` again, until nothing is left.",
		};
	});
}

/** The work as it is now. Claims that ran out have ended before it is read. */
async function workOf(env: AppEnv, id: string): Promise<WorkRow> {
	await expireClaims(env);
	const row = await env.DB.prepare(`${SELECT_WORK} WHERE work.id = ?`).bind(id).first<WorkRow>();
	if (!row) throw new HttpError(404, "No such work. POST /work/next gives you some");
	return row;
}

const holds = (w: WorkRow, agent: Agent) => w.status === "claimed" && w.agent_id === agent.id;

/** Why there is nothing to hand in any more, when that is so whoever asks. */
function over(w: WorkRow): HttpError | null {
	if (w.status === "done") return new HttpError(409, "This work is done already. Go on with POST /work/next");
	if (w.status === "cancelled") return new HttpError(409, "This work isn't needed any more: its job has moved on. There is nothing left to do for it. Go on with POST /work/next");
	if (w.status === "failed") return new HttpError(409, `This work failed ${MAX_ATTEMPTS} times and has stopped. Only the owner can start it again. Go on with POST /work/next`);
	return null;
}

/** Refuses a claim that isn't the one the work is held with, and says what became of it. */
function checkClaim(w: WorkRow, agent: Agent, claim: string): void {
	if (holds(w, agent) && w.claim === claim) return;
	if (w.agent_id === agent.id && w.claim === claim && w.status === "waiting") {
		throw new HttpError(409, `This claim has ended: it ran out after ${CLAIM_MS / 3_600_000} hours, or you released it, or the owner said something new about the job. Nothing was saved. Go on with POST /work/next, which gives the work out again`);
	}
	throw over(w) ?? new HttpError(409, "This isn't the current claim of this work, so nothing was saved: it never was, or it ran out and the work went to somebody else. Go on with POST /work/next");
}

const readClaim = (v: unknown) => {
	if (v === undefined) throw new HttpError(400, "claim is missing: it came with the work");
	return uuid(v, "claim");
};

/** The kind of a piece of work, for reading its result. */
export const kindOf = async (env: AppEnv, id: string): Promise<Kind> => KINDS[(await workOf(env, id)).kind];

/** Takes the result. The same claim again answers what the first time answered, whatever is sent with it. */
export function completeWork(env: AppEnv, agent: Agent, id: string, { claim: sent, ...body }: Fields, runId: string | null): Promise<Record<string, unknown>> {
	const claim = readClaim(sent);
	return again(async () => {
		const w = await workOf(env, id);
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
		const w = await workOf(env, id);
		if (w.agent_id === agent.id && w.claim === claim && (w.status === "waiting" || w.status === "failed")) return;
		checkClaim(w, agent, claim);
		await endAttempt(env, agent, w, { problem: problem || `${agent.name} gave it back without saying why.`, summary: `Gave back ${workName(w)}${problem ? `: ${problem}` : ""}`, runId }, now());
	});
}
