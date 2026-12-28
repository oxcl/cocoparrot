// Work from the outside: what makes a piece of it, takes it back and ends an attempt. docs/jobs/API.md "Work".
// Which work a job has follows from its status alone, so starting and cancelling are one statement each for any number of jobs.
import { commitChange, record } from "../activity";
import { COCO, SYSTEM, type Actor } from "../caller";
import { Conflict, mustChange, NEW_ID } from "../db";
import { closeFailed, openItems } from "../items";
import { jobName, NEEDS_DETAILS } from "../jobs/known";
import type { Status } from "../jobs/status";
import { now, type AppEnv } from "../lib";
import { tell } from "../push";

export type WorkKind = "judge" | "research" | "write" | "message";

/** The status of a job in which it needs this kind of work. Research is the company's: one piece for all of its jobs. */
const STAGE: Record<WorkKind, Status> = { judge: "found", research: "shortlisted", write: "preparing", message: "submitted" };

export const WORK_NAMES: Record<WorkKind, string> = { judge: "Judge", research: "Research", write: "Write", message: "Messages" };

export const CLAIM_MS = 2 * 60 * 60_000;
export const MAX_ATTEMPTS = 3;
/** Coco's own claims are short: when a run of it is cut off, the piece waits again soon. */
export const COCO_CLAIM_MS = 11 * 60_000;
/** Pieces Coco works on at the same time. */
export const AT_ONCE = 3;
/** The lowest priority an application is written for in any case: High. `work.stage` says the same (docs/jobs/DATA.md). */
export const WRITES_FROM = 4;
/** The others are written, best first, as long as the owner has fewer applications than this to go through. */
export const AHEAD = 10;
/** How long research about a company is used. */
export const RESEARCH_DAYS = 30;

/** SQL: this row of `companies` was researched recently enough. */
export const researchedSince = (at: number, companies = "companies"): string => `COALESCE(${companies}.researched_at > ${at - RESEARCH_DAYS * 86_400_000}, 0)`;

/** SQL: this row of `work` isn't over. The index of open work is only found by these very words. */
export const OPEN = "status IN ('waiting', 'claimed', 'failed')";
const LISTED = "(SELECT value FROM json_each(?))";

/** Makes the work these jobs (JSON list of ids) need in the status they have now, unless it is open already. */
export function startWork(env: AppEnv, jobIds: string, at: number): D1PreparedStatement[] {
	const ofJob = (kind: WorkKind, when = "1") =>
		env.DB.prepare(
			`INSERT INTO work (id, kind, job_id, status, created_at) SELECT ${NEW_ID}, '${kind}', jobs.id, 'waiting', ? FROM jobs
			 WHERE jobs.id IN ${LISTED} AND jobs.status = '${STAGE[kind]}' AND ${when} ON CONFLICT DO NOTHING`,
		).bind(at, jobIds);
	const companies = `SELECT company_id FROM jobs WHERE id IN ${LISTED} AND status = '${STAGE.research}'`;
	return [
		ofJob("judge", `(jobs.verdict IS NULL OR ${NEEDS_DETAILS})`),
		ofJob("write"),
		// Another job of the company may have left failed research behind: somebody wants it again now.
		...restartWork(env, `kind = 'research' AND company_id IN (${companies})`, [jobIds], at),
		env.DB.prepare(`INSERT INTO work (id, kind, company_id, status, created_at) SELECT ${NEW_ID}, 'research', company_id, 'waiting', ? FROM (${companies} GROUP BY company_id) WHERE 1 ON CONFLICT DO NOTHING`).bind(at, jobIds),
	];
}

/**
 * Another round of Write for the jobs `which` (SQL answering ids) once nothing is asked for them any more, when the owner
 * answered something that the last round didn't know.
 */
export const startNextRound = (env: AppEnv, which: string, binds: unknown[], at: number): D1PreparedStatement =>
	env.DB.prepare(
		`INSERT INTO work (id, kind, job_id, status, created_at) SELECT ${NEW_ID}, 'write', jobs.id, 'waiting', ? FROM jobs
		 WHERE jobs.id IN (${which}) AND jobs.status = '${STAGE.write}'
		   AND NOT EXISTS (SELECT 1 FROM items WHERE items.job_id = jobs.id AND items.type = 'answer' AND items.state = 'open')
		   AND EXISTS (SELECT 1 FROM items WHERE items.job_id = jobs.id AND items.type = 'answer' AND items.state = 'done' AND items.ref_id IS NOT NULL
		     AND items.closed_at >= COALESCE((SELECT MAX(claimed_at) FROM work w WHERE w.job_id = jobs.id AND w.kind = 'write' AND w.status = 'done'), 0))
		 ON CONFLICT DO NOTHING`,
	).bind(at, ...binds);

/**
 * The applications of these jobs (JSON list of ids) are put together anew, with what the owner said since. One that is
 * being written at this moment is begun again: whoever writes it doesn't know of that. Nothing for a job without an
 * application, or whose application was sent.
 */
export const rewriteApplications = (env: AppEnv, jobIds: string, at: number): D1PreparedStatement[] => [
	env.DB.prepare(`UPDATE work SET status = 'waiting', claim = NULL, expires_at = NULL WHERE ${OPEN} AND kind = 'write' AND status = 'claimed' AND job_id IN ${LISTED}`).bind(jobIds),
	...restartWork(env, `kind = 'write' AND job_id IN ${LISTED}`, [jobIds], at),
	env.DB.prepare(
		`INSERT INTO work (id, kind, job_id, status, created_at) SELECT ${NEW_ID}, 'write', jobs.id, 'waiting', ? FROM jobs JOIN cvs ON cvs.job_id = jobs.id
		 WHERE jobs.id IN ${LISTED} AND jobs.status IN ('preparing', 'ready') ON CONFLICT DO NOTHING`,
	).bind(at, jobIds),
];

/** Cancels the open work of these jobs (JSON list of ids) that doesn't fit the status they have now; research once no job of the company waits for it. */
export function cancelWork(env: AppEnv, jobIds: string, at: number): D1PreparedStatement[] {
	return [
		env.DB.prepare(
			`UPDATE work SET status = 'cancelled', done_at = ? WHERE ${OPEN} AND job_id IN ${LISTED}
			   AND (SELECT status FROM jobs WHERE id = work.job_id) <> CASE kind WHEN 'judge' THEN '${STAGE.judge}' WHEN 'message' THEN '${STAGE.message}' ELSE '${STAGE.write}' END`,
		).bind(at, jobIds),
		env.DB.prepare(
			`UPDATE work SET status = 'cancelled', done_at = ? WHERE ${OPEN} AND company_id IN (SELECT company_id FROM jobs WHERE id IN ${LISTED})
			   AND NOT EXISTS (SELECT 1 FROM jobs WHERE jobs.company_id = work.company_id AND jobs.status = '${STAGE.research}')`,
		).bind(at, jobIds),
		closeFailed(env, at),
	];
}

/** Starts failed work (`which` is SQL about `work`) over: it waits again, with all its attempts. */
export const restartWork = (env: AppEnv, which: string, binds: unknown[], at: number): D1PreparedStatement[] => [
	env.DB.prepare(`UPDATE work SET status = 'waiting', attempts = 0, last_problem = '' WHERE ${OPEN} AND status = 'failed' AND ${which}`).bind(...binds),
	closeFailed(env, at),
];

export interface WorkRow {
	id: string;
	kind: WorkKind;
	job_id: string | null;
	company_id: string | null;
	status: "waiting" | "claimed" | "done" | "failed" | "cancelled";
	attempts: number;
	last_problem: string;
	agent_id: string | null;
	claim: string | null;
	expires_at: number | null;
	result: string | null;
	created_at: number;
	job_title: string | null;
	job_url: string | null;
	company: string | null;
	/** Whoever claimed it last. */
	agent: string | null;
}

/** Every reader of work starts from this: the row with the names around it. */
export const SELECT_WORK = `
	SELECT work.id, work.kind, work.job_id, work.company_id, work.status, work.attempts, work.last_problem, work.agent_id, work.claim, work.expires_at, work.result, work.created_at,
	       jobs.title AS job_title, jobs.url AS job_url, companies.name AS company, CASE work.agent_id WHEN '${COCO.id}' THEN '${COCO.name}' ELSE agents.name END AS agent
	FROM work LEFT JOIN jobs ON jobs.id = work.job_id LEFT JOIN companies ON companies.id = COALESCE(work.company_id, jobs.company_id) LEFT JOIN agents ON agents.id = work.agent_id`;

/** "Judge for Engineer, Acme". */
export const workName = (w: WorkRow): string => `${WORK_NAMES[w.kind]} for ${w.job_id ? jobName({ title: w.job_title, company: w.company, url: w.job_url }) : w.company}`;

/**
 * Ends a claim without a result. The work waits for another try, or after the last one it has failed and the owner is
 * told. A {@link Conflict} when the claim had ended already.
 */
export async function endAttempt(env: AppEnv, actor: Actor, w: WorkRow, said: { problem: string; summary: string; runId?: string | null }, at: number): Promise<void> {
	const failed = w.attempts + 1 >= MAX_ATTEMPTS;
	const name = workName(w);
	const text = `${name} failed ${MAX_ATTEMPTS} times. ${said.problem}`;
	await commitChange(env, actor, [
		// The claim stays readable, so whoever held it can be told what became of it.
		env.DB.prepare("UPDATE work SET status = ?, attempts = attempts + 1, last_problem = ?, expires_at = NULL WHERE id = ? AND status = 'claimed' AND claim = ?").bind(
			failed ? "failed" : "waiting",
			said.problem,
			w.id,
			w.claim,
		),
		mustChange(env),
		...(failed ? [openItems(env, "failed", "update", { sql: "SELECT ? AS about, ? AS job_id, ? AS ref_id, ? AS data", binds: [w.id, w.job_id, w.id, JSON.stringify({ text })] }, at, true)] : []),
		record(
			env,
			actor,
			{ action: "work.fail", kind: "error", targetType: "work", targetId: w.id, jobId: w.job_id, runId: said.runId, summary: failed ? `${said.summary}. It failed ${MAX_ATTEMPTS} times and stops` : said.summary },
			at,
		),
	]);
	if (failed) await tell(env, "failed", `${name} failed ${MAX_ATTEMPTS} times. You can start it again in Today.`);
}

/** Ends the claims that ran out. Whoever reads work calls it first, and the cron does. */
export async function expireClaims(env: AppEnv, at = now()): Promise<void> {
	const { results } = await env.DB.prepare(`${SELECT_WORK} WHERE work.status = 'claimed' AND work.expires_at <= ? ORDER BY work.expires_at LIMIT 50`).bind(at).all<WorkRow>();
	for (const w of results) {
		const problem = `The claim of ${w.agent} ran out without a result.`;
		await endAttempt(env, SYSTEM, w, { problem, summary: `${w.agent} claimed ${workName(w)} and didn't finish in time` }, at).catch((err) => {
			// Somebody else noticed at the same moment.
			if (!(err instanceof Conflict)) throw err;
		});
	}
}
