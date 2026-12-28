// The one way a job's status changes, whoever asks: the owner, an agent, a verdict, finished research, an undo. The
// change, everything it starts and ends (docs/jobs/API.md "Statuses and what they start") and its history are one batch.
import { commitChange, record, type Entered } from "../activity";
import type { Actor, Caller, Owner } from "../caller";
import { again, Conflict, must } from "../db";
import { closeFollowUps, closeStale, openItems } from "../items";
import { HttpError, now, type AppEnv } from "../lib";
import type { Fields, Restored } from "../target";
import { cancelWork, RESEARCH_DAYS, researchedSince, startWork } from "../work/lifecycle";
import { makeFile } from "../cv/file";
import { freezeFiles, gapsOf, readyGuard, restoreFiles } from "./application";
import { SELECT_JOB, type JobRow } from "./facts";
import { jobName } from "./known";
import { syncMessages } from "./messages";

export const STATUSES = ["found", "skipped", "shortlisted", "preparing", "ready", "submitted", "interview", "offer", "rejected", "closed"] as const;
export type Status = (typeof STATUSES)[number];

/** Before the application is sent. Going back to one of these says it wasn't. */
export const BEFORE_SENDING: readonly Status[] = ["found", "shortlisted", "preparing", "ready"];
/** What an agent may still report about an application that was sent. */
const NEWS: readonly Status[] = ["interview", "offer", "rejected", "closed"];

/** Those an answer is waited for, or talked about: with a day to follow up, if the owner wants one. */
export const SENT: readonly Status[] = ["submitted", "interview", "offer"];

/** After submitting, until the owner is reminded to follow up, unless they choose a day. */
export const FOLLOW_UP_MS = 7 * 86_400_000;

const SAID: Record<Status, (name: string) => string> = {
	found: (n) => `Brought back ${n}`,
	skipped: (n) => `Skipped ${n}`,
	shortlisted: (n) => `Shortlisted ${n}`,
	preparing: (n) => `Preparing an application for ${n}`,
	ready: (n) => `${n} is ready to submit`,
	submitted: (n) => `Submitted ${n}`,
	interview: (n) => `Interview for ${n}`,
	offer: (n) => `Offer for ${n}`,
	rejected: (n) => `Rejected for ${n}`,
	closed: (n) => `Closed ${n}`,
};

/** One job's change, checked and ready to be written. */
export interface Move {
	id: string;
	from: { status: Status; reason: string; submittedAt: number | null; followUpAt: number | null };
	to: { status: Status; reason: string; submittedAt: number | null; followUpAt: number | null };
	/** What was asked for, which is what history says. */
	asked: Status;
	/** The same as `asked`, but shortlisted for a judged job that was to be found again. `to.status` may be a step further (researched already). */
	goal: Status;
	companyId: string | null;
	name: string;
	/** Back in preparation because something in its application opened again: that is the owner's to do, not a new round of Write. */
	reopened?: boolean;
	/** Undo: it was sent before, with the file it had then. */
	sentBefore: boolean;
}

export interface Asked {
	reason?: string;
	/** Undo: when it was submitted the first time. */
	submittedAt?: number | null;
	/** When it was submitted, if that wasn't just now. */
	sentAt?: number;
	/** When to follow up on it; null: never. */
	followUpAt?: number | null;
}

/** Whether the company's research can still be used. */
export const isResearched = (researchedAt: number | null, at: number): boolean => researchedAt !== null && researchedAt > at - RESEARCH_DAYS * 86_400_000;

/** Checks the change of each job, and what it comes to. Jobs that are there already are left out. */
export async function plan(env: AppEnv, actor: Actor, jobs: readonly JobRow[], asked: Status, { reason = "", submittedAt, sentAt, followUpAt }: Asked, at: number): Promise<Move[]> {
	const agent = actor.kind === "agent";
	if (agent && asked === "submitted") throw new HttpError(403, "Only the owner can mark a job submitted");
	if (agent && asked === "skipped" && !reason) throw new HttpError(400, "reason is missing: say why the job is skipped");
	const moves: Move[] = [];
	for (const job of jobs) {
		const name = jobName(job);
		if (agent && (job.submitted_at !== null || job.status === "submitted") && !NEWS.includes(asked)) {
			throw new HttpError(403, `The application for ${name} was sent, so only the owner can set the job to ${asked}. You can set it to ${NEWS.join(", ")}`);
		}
		// Found is where jobs wait for a verdict. One that has it goes on: whoever brings it back wants it.
		const goal = asked === "found" && job.verdict && !job.needs_details ? "shortlisted" : asked;
		const status = goal === "shortlisted" && isResearched(job.researched_at, at) ? "preparing" : goal;
		if (status === job.status && reason === job.status_reason) continue;
		if (status !== job.status) {
			if (job.needs_details && ["shortlisted", "preparing", "ready"].includes(status)) {
				throw new HttpError(409, `${name}: its company, title or posting isn't known yet. Add what is missing to the job first, or let an agent judge it`);
			}
			if (status === "ready") {
				const gaps = await gapsOf(env, job.id);
				if (gaps.length) throw new HttpError(409, `${name} can't be ready yet: ${gaps.join("; ")}`);
				// The file of a job that was sent is frozen until it is ready again (application.ts readyGuard).
				const problem = job.submitted_at === null ? await makeFile(env, job.id) : "";
				if (problem) throw new HttpError(409, `${name} can't be ready yet: the PDF of its CV can't be made. ${problem}`);
			}
		}
		const sentBefore = job.submitted_at === null && !!submittedAt;
		// What is sent now is the CV as it is now.
		if (status === "submitted" && job.submitted_at === null && !sentBefore && !(await gapsOf(env, job.id)).length) await makeFile(env, job.id);
		const before = submittedAt ?? sentAt ?? job.submitted_at;
		const waits = async () => ((await env.DB.prepare("SELECT 1 FROM jobs_items WHERE job_id = ? AND type = 'followup' AND state = 'open'").bind(job.id).first()) ? at : null);
		const sent = status === "submitted" ? (before ?? at) : BEFORE_SENDING.includes(status) ? null : before;
		moves.push({
			id: job.id,
			from: { status: job.status, reason: job.status_reason, submittedAt: job.submitted_at, followUpAt: job.follow_up_at ?? (SENT.includes(job.status) ? await waits() : null) },
			to: { status, reason, submittedAt: sent, followUpAt: status !== "submitted" ? null : status === job.status ? job.follow_up_at : followUpAt !== undefined ? followUpAt : sent! + FOLLOW_UP_MS },
			asked,
			goal,
			companyId: job.company_id,
			name,
			sentBefore,
		});
	}
	return moves;
}

const id = (path: string) => `m.value ->> '$.${path}'`;

/** What writes the moves and all that follows from them. Rolled back as a whole when a job isn't any more what the plan was made for. */
export function apply(env: AppEnv, actor: Actor, moves: readonly Move[], at: number): D1PreparedStatement[] {
	const json = JSON.stringify(moves);
	// A new reason for the same status starts nothing.
	const changed = moves.filter((m) => m.from.status !== m.to.status);
	const idsOf = (some: readonly Move[]) => JSON.stringify(some.map((m) => m.id));
	const ids = idsOf(changed);
	const sent = changed.filter((m) => m.to.submittedAt !== null && m.from.submittedAt === null);
	const inStatus = (status: Status) => `FROM jobs_jobs WHERE jobs_jobs.id IN (SELECT value FROM json_each(?)) AND jobs_jobs.status = '${status}'`;
	const aboutJob = (status: Status) => ({ sql: `SELECT jobs_jobs.id AS about, jobs_jobs.id AS job_id, jobs_jobs.id AS ref_id, '{}' AS data ${inStatus(status)}`, binds: [ids] });
	// The item names the job itself; its text is what was said about it.
	const news = (status: "interview" | "rejected") =>
		openItems(
			env,
			status,
			"update",
			{ sql: `SELECT ${id("id")} AS about, ${id("id")} AS job_id, ${id("id")} AS ref_id, json_object('text', ${id("text")}) AS data FROM json_each(?) m`, binds: [JSON.stringify(changed.filter((m) => m.to.status === status).map((m) => ({ id: m.id, text: m.to.reason })))] },
			at,
			true,
		);
	return [
		env.DB.prepare(
			`UPDATE jobs_jobs SET status = ${id("to.status")}, status_reason = ${id("to.reason")}, submitted_at = ${id("to.submittedAt")}, follow_up_at = ${id("to.followUpAt")}, updated_at = ?
			 FROM json_each(?) m WHERE jobs_jobs.id = ${id("id")} AND jobs_jobs.status = ${id("from.status")} AND jobs_jobs.status_reason = ${id("from.reason")}`,
		).bind(at, json),
		must(env, "changes() = ?", moves.length),
		// Research may have come in, or run out, since the plan decided on it.
		must(
			env,
			`NOT EXISTS (SELECT 1 FROM json_each(?) m JOIN jobs_jobs ON jobs_jobs.id = ${id("id")} LEFT JOIN jobs_companies ON jobs_companies.id = jobs_jobs.company_id
			 WHERE ${id("goal")} = 'shortlisted' AND ${researchedSince(at)} <> (${id("to.status")} = 'preparing'))`,
			json,
		),
		...(changed.some((m) => m.to.status === "ready") ? [readyGuard(env, ids, idsOf(changed.filter((m) => m.from.submittedAt !== null)))] : []),
		...(sent.some((m) => !m.sentBefore) ? freezeFiles(env, idsOf(sent.filter((m) => !m.sentBefore))) : []),
		...(sent.some((m) => m.sentBefore) ? [restoreFiles(env, idsOf(sent.filter((m) => m.sentBefore)))] : []),
		// The file that was sent is known by that moment.
		env.DB.prepare(
			`UPDATE jobs_cvs SET sent = json_set(sent, '$.at', ${id("to.submittedAt")}) FROM json_each(?) m
			 WHERE jobs_cvs.job_id = ${id("id")} AND jobs_cvs.sent ->> '$.at' = ${id("from.submittedAt")} AND ${id("to.submittedAt")} IS NOT NULL`,
		).bind(json),
		...cancelWork(env, ids, at),
		closeStale(env, ids, at),
		closeFollowUps(env, ids, at),
		...startWork(env, idsOf(changed.filter((m) => !m.reopened)), at),
		openItems(env, "submit", "todo", aboutJob("ready"), at, true),
		openItems(env, "prepare", "todo", aboutJob("interview"), at, true),
		// Whom the owner has written to already isn't asked for again.
		openItems(
			env,
			"message",
			"todo",
			{ sql: `SELECT jobs_jobs.id || ':' || jobs_contacts.id AS about, jobs_jobs.id AS job_id, jobs_contacts.id AS ref_id, '{}' AS data FROM jobs_contacts JOIN jobs_jobs ON jobs_jobs.company_id = jobs_contacts.company_id WHERE jobs_contacts.current = 1 AND jobs_jobs.id IN (SELECT value FROM json_each(?)) AND jobs_jobs.status = 'submitted'`, binds: [ids] },
			at,
		),
		...syncMessages(env, "SELECT value FROM json_each(?)", [ids], at),
		...(actor.kind === "agent" ? [news("interview"), news("rejected")] : []),
	];
}

const summaryOf = (m: Move): string => `${SAID[m.asked](m.name)}${m.to.reason ? `: ${m.to.reason}` : ""}`;

/**
 * The changed fields, as history keeps them. Without `before` a change isn't undone: what is submitted is changed
 * instead, and what follows from the state of the application (ready, or preparing again) is nobody's to take back.
 */
function fieldsOf(m: Move, actor: Actor): { before?: Fields; after: Fields } {
	const both: [Fields, Fields] = [
		{ status: m.from.status, statusReason: m.from.reason },
		{ status: m.to.status, statusReason: m.to.reason },
	];
	if (m.from.submittedAt !== m.to.submittedAt) {
		both[0].submittedAt = m.from.submittedAt;
		both[1].submittedAt = m.to.submittedAt;
	}
	if (m.from.followUpAt !== m.to.followUpAt) {
		both[0].followUpAt = m.from.followUpAt;
		both[1].followUpAt = m.to.followUpAt;
	}
	return m.to.status === "submitted" || actor.kind === "system" ? { after: both[1] } : { before: both[0], after: both[1] };
}

/** The history of the moves. `summary` replaces the plain sentence. */
export const recordMoves = (env: AppEnv, actor: Actor, moves: readonly Move[], runId: string | null, at: number, summary: (m: Move) => string = summaryOf): D1PreparedStatement =>
	record(
		env,
		actor,
		moves.map((m): Entered => ({ action: "job.status", kind: m.to.status === "skipped" ? "skipped" : "other", targetType: "job", targetId: m.id, jobId: m.id, runId, summary: summary(m), ...fieldsOf(m, actor) })),
		at,
	);

/** These jobs, all of them. */
export async function rowsOf(env: AppEnv, ids: readonly string[]): Promise<JobRow[]> {
	const { results } = await env.DB.prepare(`${SELECT_JOB} WHERE jobs_jobs.id IN (SELECT value FROM json_each(?)) ORDER BY jobs_jobs.created_at, jobs_jobs.id`).bind(JSON.stringify(ids)).all<JobRow>();
	const missing = ids.find((x) => !results.some((r) => r.id === x));
	if (missing) throw new HttpError(404, `No such job: ${missing}`);
	return results;
}

/** Sets the status of all these jobs, or of none. Answers how many really changed. */
export async function setStatus(env: AppEnv, caller: Caller, ids: readonly string[], to: Status, reason: string, runId: string | null, sent: Pick<Asked, "sentAt" | "followUpAt"> = {}): Promise<number> {
	const read = await rowsOf(env, ids);
	return again(async () => {
		const jobs = await rowsOf(env, ids);
		const other = jobs.find((j) => read.some((r) => r.id === j.id && r.status !== j.status));
		if (other) throw new HttpError(409, `${jobName(other)} was set to ${other.status} at the same moment. Read it again before changing it`);
		const at = now();
		const moves = await plan(env, caller, jobs, to, { reason, ...sent }, at);
		if (moves.length) await commitChange(env, caller, [...apply(env, caller, moves, at), recordMoves(env, caller, moves, runId, at)]);
		return moves.length;
	});
}

/** Undoing a change of status is a change of status: it goes through the same rules and starts the same things. */
export async function restoreStatus(env: AppEnv, owner: Owner, jobId: string, from: Fields, to: Fields, at: number): Promise<Restored | null> {
	if (!("status" in to)) return null;
	const [job] = await rowsOf(env, [jobId]);
	if (job.status !== from.status || job.status_reason !== from.statusReason) throw new Conflict();
	const [move] = await plan(env, owner, [job], to.status as Status, { reason: String(to.statusReason), submittedAt: to.submittedAt as number | null | undefined, followUpAt: to.followUpAt as number | null | undefined }, at);
	if (!move) {
		throw new HttpError(409, `This can't be undone: ${to.status === "found" ? "a judged job goes on by itself. Skip it if you don't want it" : "the company has been researched, so the job stays in preparation"}`);
	}
	return { statements: apply(env, owner, [move], at), ...fieldsOf(move, owner) };
}
