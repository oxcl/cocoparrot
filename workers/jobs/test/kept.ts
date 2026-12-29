// What the database keeps beside a job, a piece of work and an application (docs/jobs/DATA.md), worked out from everything.
import { env } from "cloudflare:test";
import { FILE_FRESH } from "../src/cv/file";
import { unfinished } from "../src/jobs/application";

/** Rows in which something kept isn't what it should be; each query answers none. */
const WRONG: Record<string, string> = {
	begun: "SELECT id, begun FROM jobs_jobs WHERE begun <> EXISTS (SELECT 1 FROM jobs_cvs WHERE jobs_cvs.job_id = jobs_jobs.id)",
	asks: "SELECT id, asks FROM jobs_jobs WHERE asks <> (SELECT COUNT(*) FROM jobs_items WHERE jobs_items.job_id = jobs_jobs.id AND state = 'open' AND type IN ('rewrite', 'answer', 'submit'))",
	interviewed: "SELECT id, interviewed FROM jobs_jobs WHERE interviewed <> EXISTS (SELECT 1 FROM jobs_activity a WHERE a.target_type = 'job' AND a.job_id = jobs_jobs.id AND a.undone_at IS NULL AND a.after ->> '$.status' IN ('interview', 'offer'))",
	counts: "SELECT * FROM jobs_job_counts c WHERE n <> (SELECT COUNT(*) FROM jobs_jobs WHERE deleted_at IS NULL AND jobs_jobs.status = c.status AND jobs_jobs.begun = c.begun)",
	"work of a job": `SELECT jobs_work.id, jobs_work.priority, jobs_work.fresh, jobs_work.begun FROM jobs_work JOIN jobs_jobs ON jobs_jobs.id = jobs_work.job_id WHERE jobs_work.status IN ('waiting', 'claimed', 'failed')
		AND (jobs_work.priority, jobs_work.fresh, jobs_work.begun) IS NOT (COALESCE(jobs_jobs.priority, 3), COALESCE(unixepoch(jobs_jobs.posted_on) * 1000, jobs_jobs.created_at), jobs_jobs.begun)`,
	research: `SELECT jobs_work.id, jobs_work.priority, jobs_work.fresh FROM jobs_work WHERE company_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed') AND EXISTS (SELECT 1 FROM jobs_jobs WHERE company_id = jobs_work.company_id AND status = 'shortlisted')
		AND (priority, fresh) IS NOT (SELECT MAX(COALESCE(priority, 3)), MAX(COALESCE(unixepoch(posted_on) * 1000, created_at)) FROM jobs_jobs WHERE company_id = jobs_work.company_id AND status = 'shortlisted')`,
	settled: `SELECT jobs_jobs.id, jobs_jobs.status, jobs_cvs.pdf_problem FROM jobs_cvs JOIN jobs_jobs ON jobs_jobs.id = jobs_cvs.job_id WHERE jobs_cvs.settled = jobs_cvs.touched AND jobs_jobs.status IN ('preparing', 'ready')
		AND CASE jobs_jobs.status WHEN 'ready' THEN ${unfinished("jobs_jobs.id")} OR NOT ${FILE_FRESH} OR jobs_cvs.pdf_key IS NULL ELSE NOT ${unfinished("jobs_jobs.id")} AND jobs_cvs.pdf_problem = '' END`,
};

/** What is kept and isn't so, by what it is: {} when all is well. */
export async function keptWrong(): Promise<Record<string, unknown[]>> {
	const names = Object.keys(WRONG);
	const found = await env.DB.batch(names.map((name) => env.DB.prepare(WRONG[name])));
	return Object.fromEntries(names.map((name, i) => [name, found[i].results]).filter(([, rows]) => rows.length));
}
