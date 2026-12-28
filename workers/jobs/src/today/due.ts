// What is due by the job itself: a deadline that comes near, and an offer to answer. Nobody opens or closes these: they
// are worked out whenever they are read, and gone when the job isn't as they say any more. Their id names the job.
import { isAssisted } from "../agents";
import type { Owner } from "../caller";
import { SELECT_JOB, jobRow, type JobRow } from "../jobs/facts";
import { SENT, setStatus, type Status } from "../jobs/status";
import { HttpError, now, type AppEnv } from "../lib";
import type { Item } from "./read";

export type DueType = "deadline" | "offer";

const DAY = 86_400_000;
/** So many days before a deadline it is on Today. */
const AHEAD = 3;
/** With an assistant a job that isn't ready is the assistant's to work on, and one that is has its deadline with Submit. */
const NOT_SENT: readonly Status[] = ["found", "shortlisted", "preparing"];

/** How each is answered: the job is closed, with this reason. */
export const ANSWERS: Record<DueType, Record<string, string>> = {
	deadline: { dismiss: "You didn't apply" },
	offer: { accept: "You accepted the offer", decline: "You declined the offer" },
};

const dayOf = (at: number) => new Date(at).toISOString().slice(0, 10);

/** The apps say it by the day it is where the person is. */
function whenDue(deadline: string, at: number): string {
	const left = Math.round((Date.parse(deadline) - Date.parse(dayOf(at))) / DAY);
	if (left < 0) return "The deadline has passed";
	return left === 0 ? "Apply today" : left === 1 ? "Apply by tomorrow" : `Apply in the next ${left} days`;
}

const typeOf = (job: JobRow, assisted: boolean, at: number): DueType | null =>
	job.status === "offer" ? "offer" : !assisted && NOT_SENT.includes(job.status) && job.deadline && job.deadline <= dayOf(at + AHEAD * DAY) ? "deadline" : null;

/** Offers first, then the nearest deadline; of one job with `jobId`. */
export async function dueItems(env: AppEnv, jobId: string | null = null): Promise<Item[]> {
	const at = now();
	const assisted = await isAssisted(env);
	const { results } = await env.DB.prepare(
		`${SELECT_JOB} WHERE (?1 IS NULL OR jobs_jobs.id = ?1) AND jobs_jobs.id IN (SELECT id FROM jobs_jobs INDEXED BY jobs_offered WHERE status = 'offer' UNION ALL SELECT id FROM jobs_jobs INDEXED BY jobs_deadline WHERE deadline <= ?3 AND status IN (SELECT value FROM json_each(?2)))
		 ORDER BY jobs_jobs.status = 'offer' DESC, jobs_jobs.deadline, jobs_jobs.created_at, jobs_jobs.id`,
	)
		.bind(jobId, JSON.stringify(assisted ? [] : NOT_SENT), dayOf(at + AHEAD * DAY))
		.all<JobRow>();
	return results.map((job): Item => {
		const type = typeOf(job, assisted, at)!;
		return {
			id: `${type}:${job.id}`,
			type,
			section: "todo",
			job: { id: job.id, title: job.title, company: job.company, url: job.url },
			title: type === "offer" ? "Answer the offer" : whenDue(job.deadline!, at),
			why: "",
			createdAt: job.created_at,
			data: type === "offer" ? {} : { url: job.url, deadline: job.deadline },
		};
	});
}

/** A job with a day to be reminded of. */
export interface DueJob {
	id: string;
	title: string;
	company: string;
	url: string | null;
	deadline: string | null;
	followUpAt: number | null;
}

/** All days to come that a phone may ring for: deadlines as they are on Today, and follow-ups. */
export async function reminders(env: AppEnv): Promise<DueJob[]> {
	const { results } = await env.DB.prepare(
		`${SELECT_JOB} WHERE jobs_jobs.id IN (SELECT id FROM jobs_jobs INDEXED BY jobs_deadline WHERE deadline >= ?2 AND status IN (SELECT value FROM json_each(?1)) UNION ALL SELECT id FROM jobs_jobs INDEXED BY jobs_follow_up WHERE follow_up_at IS NOT NULL AND status IN (SELECT value FROM json_each(?3))) ORDER BY jobs_jobs.created_at, jobs_jobs.id`,
	)
		.bind(JSON.stringify((await isAssisted(env)) ? [] : NOT_SENT), dayOf(now() - DAY), JSON.stringify(SENT))
		.all<JobRow>();
	return results.map((j) => ({ id: j.id, title: j.title, company: j.company, url: j.url, deadline: SENT.includes(j.status) ? null : j.deadline, followUpAt: j.follow_up_at }));
}

/** Which of these an item id is, or null for an item that is kept. */
export function dueOf(itemId: string): { type: DueType; jobId: string } | null {
	const [type, jobId] = itemId.split(":");
	return jobId && Object.hasOwn(ANSWERS, type) ? { type: type as DueType, jobId } : null;
}

/** Closes the job with the reason the answer gives. The same answer again changes nothing. */
export async function answerDue(env: AppEnv, owner: Owner, { type, jobId }: { type: DueType; jobId: string }, action: string): Promise<void> {
	const reason = ANSWERS[type][action];
	if (!reason) throw new HttpError(400, `This isn't something to ${action}: it is ${type === "offer" ? "an offer" : "a deadline"}`);
	const job = await jobRow(env, jobId);
	if (job.status === "closed" && job.status_reason === reason) return;
	if (typeOf(job, await isAssisted(env), now()) !== type) throw new HttpError(409, "This isn't needed any more");
	await setStatus(env, owner, [jobId], "closed", reason, null);
}
