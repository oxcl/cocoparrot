import type { AppEnv } from "../lib";
import type { JobRow } from "../jobs/facts";
import { ESSENTIAL } from "../jobs/known";
import { listNotes } from "../jobs/notes";
import { readPosting } from "../jobs/posting";

/** What the owner's bare link or text doesn't say yet. */
export function missingIn(job: JobRow): string[] {
	const has = { company: job.company_id, title: job.title, posting: job.posting_hash };
	return ESSENTIAL.filter((name) => !has[name]);
}

/** A job as work is given out with it: what is known about it, the posting and the notes. */
export async function jobForWork(env: AppEnv, job: JobRow) {
	const [posting, notes] = await Promise.all([readPosting(env, job.posting_hash), listNotes(env, job.id)]);
	return {
		id: job.id,
		url: job.url,
		title: job.title,
		company: job.company,
		location: job.location,
		source: job.source,
		salary: job.salary,
		language: job.language,
		visa: job.visa,
		postedOn: job.posted_on,
		deadline: job.deadline,
		verdict: job.verdict,
		reasons: JSON.parse(job.reasons) as string[],
		missing: missingIn(job),
		posting,
		notes,
	};
}
