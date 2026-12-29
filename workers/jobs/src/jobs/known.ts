// How much is known about a job. One the owner added as a bare link or text has no company, title or posting yet.
// And how much it is worth next to the others.
import { HttpError } from "../lib";

/** What a job needs before anything can be prepared for it. */
export const ESSENTIAL = ["company", "title", "posting"] as const;

/** SQL: one of them is missing in this row of `jobs`. */
export const NEEDS_DETAILS = "(jobs_jobs.company_id IS NULL OR jobs_jobs.title = '' OR jobs_jobs.posting_hash IS NULL)";

/** What history and errors call a job, whatever is known about it. */
export const jobName = (job: { title: string | null; company: string | null; url: string | null }): string =>
	[job.title, job.company].filter(Boolean).join(", ") || (job.url ? `a job at ${new URL(job.url).host}` : "a pasted job");

/** From what comes last to what comes first. Judge sets it. */
export const PRIORITIES = [1, 2, 3, 4, 5] as const;
/** What a job counts as while nobody gave it one. */
export const NO_PRIORITY = 3;
/** SQL: the priority by which this row of `jobs` is ordered. */
export const priorityOf = (jobs = "jobs_jobs"): string => `COALESCE(${jobs}.priority, ${NO_PRIORITY})`;

export function readPriority(v: unknown): number {
	if (!(PRIORITIES as readonly unknown[]).includes(v)) throw new HttpError(400, `priority must be a whole number from ${PRIORITIES[0]} (last) to ${PRIORITIES.at(-1)} (first)`);
	return v as number;
}
