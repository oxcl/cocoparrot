// Work from an agent's side: what is next, handing in the result, giving it back. docs/jobs/API.md "Work".
import { commitChange } from "../activity";
import { COCO, type Agent } from "../caller";
import { again, Conflict, mustChange, NEW_ID } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import { jobName } from "../jobs/known";
import { getSettings } from "../settings";
import type { Fields } from "../target";
import { text, uuid } from "../validation";
import { judge } from "./judge";
import type { Kind } from "./kind";
import { AHEAD, AT_ONCE, CLAIM_MS, COCO_CLAIM_MS, endAttempt, expireClaims, MAX_ATTEMPTS, SELECT_WORK, workName, WRITES_FROM, type WorkKind, type WorkRow } from "./lifecycle";
import { message } from "./message";
import { research } from "./research";
import { RULES } from "./rules";
import { write } from "./write";

export const KINDS: Record<WorkKind, Kind> = { judge, research, write, message };
export const WORK_KINDS = Object.keys(KINDS) as WorkKind[];

/** How many pieces are given out together: they share the profile, and what is learned from one helps with the next. */
export const BATCH: Record<WorkKind, number> = { judge: 5, research: 3, write: 1, message: 1 };

interface Next {
	id: string;
	kind: WorkKind;
	stage: number;
}

/** SQL: the owner has fewer applications to go through than {@link AHEAD}, those being written included. */
const FEW_AHEAD = `(SELECT COUNT(*) FROM (SELECT 1 FROM jobs_jobs WHERE asks > 0 LIMIT ${AHEAD})) + (SELECT COUNT(*) FROM jobs_work WHERE status = 'claimed' AND kind = 'write') < ${AHEAD}`;
const fewAhead = async (env: AppEnv) => (await env.DB.prepare(`SELECT ${FEW_AHEAD} AS few`).first<number>("few")) === 1;

/**
 * What can be done now, first things first, at most `n`: messages for what was sent, while it is fresh, applications (those
 * the owner said something about before new ones), research that leads to one, judging, other research. In each the best
 * job first, then the freshest; what failed before comes last. New applications for jobs below {@link WRITES_FROM} come
 * after judging, and only while the owner has few to go through. A piece of work holds its own place (`stage` and what
 * follows it, docs/jobs/DATA.md), so this reads no more than it answers.
 */
async function next(env: AppEnv, n: number): Promise<Next[]> {
	const of = async (stages: string) =>
		(await env.DB.prepare(`SELECT id, kind, stage FROM jobs_work WHERE status = 'waiting' AND ${stages} ORDER BY stage, attempts, priority DESC, fresh DESC, created_at, id LIMIT ?`).bind(n).all<Next>()).results;
	const first = await of(`stage < ${LOW_WRITES}`);
	if (first.length) return first;
	const low = (await fewAhead(env)) ? await of(`stage = ${LOW_WRITES}`) : [];
	return low.length ? low : of(`stage > ${LOW_WRITES}`);
}
/** The stage of new applications for jobs below {@link WRITES_FROM}. */
const LOW_WRITES = 5;

/** How many pieces {@link next} would answer one after the other. */
async function countNext(env: AppEnv): Promise<number> {
	const stages = [`stage < ${LOW_WRITES}`, `stage > ${LOW_WRITES}`, ...((await fewAhead(env)) ? [`stage = ${LOW_WRITES}`] : [])];
	return (await env.DB.prepare(`SELECT ${stages.map((s) => `(SELECT COUNT(*) FROM jobs_work WHERE status = 'waiting' AND ${s})`).join(" + ")} AS n`).first<number>("n"))!;
}

const heldBy = async (env: AppEnv, agent: Agent): Promise<WorkRow[]> =>
	(await env.DB.prepare(`${SELECT_WORK} WHERE jobs_work.status = 'claimed' AND jobs_work.agent_id = ? ORDER BY jobs_work.claimed_at, jobs_work.created_at, jobs_work.id`).bind(agent.id).all<WorkRow>()).results;

/** Gives these pieces to the agent for a while, as far as they still wait. */
export async function hold(env: AppEnv, agent: Agent, ids: readonly string[]): Promise<void> {
	const at = now();
	await env.DB.prepare(`UPDATE jobs_work SET status = 'claimed', agent_id = ?, claim = ${NEW_ID}, claimed_at = ?, expires_at = ? WHERE id IN (SELECT value FROM json_each(?)) AND status = 'waiting'`)
		.bind(agent.id, at, at + CLAIM_MS, JSON.stringify(ids))
		.run();
}

/**
 * The next piece for Coco itself, or null: when it doesn't work here, rests, has enough in hand or nothing is left. Runs
 * that ask at the same moment never get more than {@link AT_ONCE} together.
 */
export async function takeOne(env: AppEnv): Promise<WorkRow | null> {
	const works = "SELECT 1 FROM jobs_settings WHERE coco_works = 1 AND COALESCE(rests_until, 0) <= ?";
	if (!(await env.DB.prepare(works).bind(now()).first())) return null;
	await expireClaims(env);
	const held = await env.DB.prepare("SELECT COUNT(*) AS n FROM jobs_work WHERE status = 'claimed' AND agent_id = ?").bind(COCO.id).first<number>("n");
	if (held! >= AT_ONCE) return null;
	for (const { id } of await next(env, 2 * AT_ONCE)) {
		const at = now();
		const { meta } = await env.DB.prepare(
			`UPDATE jobs_work SET status = 'claimed', agent_id = ?1, claim = ${NEW_ID}, claimed_at = ?2, expires_at = ?3
			 WHERE id = ?4 AND status = 'waiting' AND (SELECT COUNT(*) FROM jobs_work WHERE status = 'claimed' AND agent_id = ?1) < ${AT_ONCE}`,
		)
			.bind(COCO.id, at, at + COCO_CLAIM_MS, id)
			.run();
		if (meta.changes) return env.DB.prepare(`${SELECT_WORK} WHERE jobs_work.id = ?`).bind(id).first<WorkRow>();
	}
	return null;
}

/** The piece waits again as if it had never been given out. */
export const giveBack = (env: AppEnv, w: WorkRow): D1PreparedStatement =>
	env.DB.prepare("UPDATE jobs_work SET status = 'waiting', claim = NULL, expires_at = NULL WHERE id = ? AND status = 'claimed' AND claim = ?").bind(w.id, w.claim);

export interface CocoAtWork {
	/** What it is at now, longest first. */
	doing: string[];
	/** How many pieces are next. */
	left: number;
	/** The AI can't be asked before then, and why; null while it can. */
	rests: { until: number; why: string } | null;
}

/** What Coco is doing, for Today; null when it doesn't work here. */
export async function cocoAtWork(env: AppEnv): Promise<CocoAtWork | null> {
	const at = now();
	const row = await env.DB.prepare("SELECT coco_works, rests_until, rests_why FROM jobs_settings WHERE id = 1").first<{ coco_works: number; rests_until: number | null; rests_why: string }>();
	if (!env.AI || !row!.coco_works) return null;
	const [held, left] = await Promise.all([heldBy(env, COCO), countNext(env)]);
	const names = held.filter((w) => w.expires_at! > at).map((w) => `${DOING[w.kind]} ${w.job_id ? jobName({ title: w.job_title, company: w.company, url: w.job_url }) : w.company}`);
	return { doing: names, left, rests: (row!.rests_until ?? 0) > at ? { until: row!.rests_until!, why: row!.rests_why } : null };
}
const DOING: Record<WorkKind, string> = { judge: "Judging", research: "Researching", write: "Writing the application for", message: "Drafting messages for" };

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
		const mine = await heldBy(env, agent);
		const [waits, count] = await Promise.all([mine.length ? [] : next(env, Math.max(...Object.values(BATCH))), countNext(env)]);
		const batch = waits.filter((w) => w.stage === waits[0].stage).slice(0, BATCH[waits[0]?.kind]);
		if (!mine.length && !batch.length) {
			return { kind: null, work: [], left: 0, then: "Nothing is left to do. Stop here, and tell the owner in a few sentences what you did." };
		}
		if (batch.length) await hold(env, agent, batch.map((w) => w.id));
		const held = mine.length ? mine : await heldBy(env, agent);
		// Another agent was faster.
		if (!held.length) throw new Conflict();
		const rows = held.filter((w) => w.kind === held[0].kind);
		return {
			...(await handOut(env, agent, rows)),
			left: count - batch.length + held.length - rows.length,
			then: "Do each piece of `work` and hand it in with `POST /work/:id/complete`, or give it back with `POST /work/:id/release` when you can't. Then ask `POST /work/next` again, until nothing is left.",
		};
	});
}

/** The work as it is now. Claims that ran out have ended before it is read. */
async function workOf(env: AppEnv, id: string): Promise<WorkRow> {
	await expireClaims(env);
	const row = await env.DB.prepare(`${SELECT_WORK} WHERE jobs_work.id = ?`).bind(id).first<WorkRow>();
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
			env.DB.prepare("UPDATE jobs_work SET status = 'done', result = ?, done_at = ?, expires_at = NULL WHERE id = ? AND status = 'claimed' AND claim = ? AND expires_at > ?").bind(JSON.stringify(result), at, id, claim, at),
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
