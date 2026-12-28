// What the database keeps beside a job, a piece of work and an application (docs/jobs/DATA.md), worked out from everything.
import { env } from "cloudflare:test";
import { FILE_FRESH } from "../src/cv/file";
import { unfinished } from "../src/jobs/application";

/** Rows in which something kept isn't what it should be; each query answers none. */
const WRONG: Record<string, string> = {
	begun: "SELECT id, begun FROM jobs WHERE begun <> EXISTS (SELECT 1 FROM cvs WHERE cvs.job_id = jobs.id)",
	asks: "SELECT id, asks FROM jobs WHERE asks <> (SELECT COUNT(*) FROM items WHERE items.job_id = jobs.id AND state = 'open' AND type IN ('rewrite', 'answer', 'submit'))",
	interviewed: "SELECT id, interviewed FROM jobs WHERE interviewed <> EXISTS (SELECT 1 FROM activity a WHERE a.target_type = 'job' AND a.job_id = jobs.id AND a.undone_at IS NULL AND a.after ->> '$.status' IN ('interview', 'offer'))",
	counts: "SELECT * FROM job_counts c WHERE n <> (SELECT COUNT(*) FROM jobs WHERE deleted_at IS NULL AND jobs.status = c.status AND jobs.begun = c.begun)",
	"work of a job": `SELECT work.id, work.priority, work.fresh, work.begun FROM work JOIN jobs ON jobs.id = work.job_id WHERE work.status IN ('waiting', 'claimed', 'failed')
		AND (work.priority, work.fresh, work.begun) IS NOT (COALESCE(jobs.priority, 3), COALESCE(unixepoch(jobs.posted_on) * 1000, jobs.created_at), jobs.begun)`,
	research: `SELECT work.id, work.priority, work.fresh FROM work WHERE company_id IS NOT NULL AND status IN ('waiting', 'claimed', 'failed') AND EXISTS (SELECT 1 FROM jobs WHERE company_id = work.company_id AND status = 'shortlisted')
		AND (priority, fresh) IS NOT (SELECT MAX(COALESCE(priority, 3)), MAX(COALESCE(unixepoch(posted_on) * 1000, created_at)) FROM jobs WHERE company_id = work.company_id AND status = 'shortlisted')`,
	settled: `SELECT jobs.id, jobs.status, cvs.pdf_problem FROM cvs JOIN jobs ON jobs.id = cvs.job_id WHERE cvs.settled = cvs.touched AND jobs.status IN ('preparing', 'ready')
		AND CASE jobs.status WHEN 'ready' THEN ${unfinished("jobs.id")} OR NOT ${FILE_FRESH} OR cvs.pdf_key IS NULL ELSE NOT ${unfinished("jobs.id")} AND cvs.pdf_problem = '' END`,
};

/** What is kept and isn't so, by what it is: {} when all is well. */
export async function keptWrong(): Promise<Record<string, unknown[]>> {
	const names = Object.keys(WRONG);
	const found = await env.DB.batch(names.map((name) => env.DB.prepare(WRONG[name])));
	return Object.fromEntries(names.map((name, i) => [name, found[i].results]).filter(([, rows]) => rows.length));
}
