// The facts about a job: what they may hold, how they are stored, edited and undone.
import { companyKey, ensureCompany } from "../companies";
import { must, mustChange } from "../db";
import { closeFollowUps } from "../items";
import { HttpError, now, type AppEnv } from "../lib";
import { plain, type Field, type Fields, type Target } from "../target";
import { date, requiredText, text, url } from "../validation";
import { restoreDeleted } from "./deleting";
import { formOf, questionsIn, readForm } from "./form";
import { ESSENTIAL, jobName, NEEDS_DETAILS } from "./known";
import { storePosting } from "./posting";
import { restoreStatus, type Status } from "./status";
import { rewriteApplications } from "../work/lifecycle";

const isUnknown = (v: unknown) => typeof v === "string" && v.trim().toLowerCase() === "unknown";

const essential = (max: number) => (v: unknown, what: string) => {
	if (isUnknown(v)) throw new HttpError(400, `${what} can't be "unknown": without it there is no job to judge`);
	return requiredText(v, what, max);
};
const upTo = (max: number) => (v: unknown, what: string) => text(v, what, max);
const day = (v: unknown, what: string) => (v === null || isUnknown(v) ? null : date(v, what));

const READ = {
	title: essential(300),
	company: essential(200),
	location: upTo(300),
	salary: upTo(500),
	language: upTo(200),
	visa: upTo(1000),
	deadline: day,
	postedOn: day,
	url: (v: unknown, what: string) => (v === null ? null : url(v, what)),
	posting: essential(100_000),
	form: readForm,
};
export type Fact = keyof typeof READ;
export const FACTS = Object.keys(READ) as Fact[];

/** The facts that were sent, checked. */
export function readFacts(body: Fields): Fields {
	return Object.fromEntries(FACTS.filter((name) => body[name] !== undefined).map((name) => [name, READ[name](body[name], name)]));
}

/** Parameters that say where a visitor came from, not which page it is. */
const TRACKING = /^(utm_.*|gclid|fbclid)$/i;

/** What makes two addresses the same job. (URL lowercases the host.) */
export function urlKey(address: string): string {
	const u = new URL(address);
	for (const name of [...new Set(u.searchParams.keys())]) if (TRACKING.test(name)) u.searchParams.delete(name);
	u.pathname = u.pathname.replace(/\/+$/, "");
	return `${u.protocol}//${u.host}${u.pathname.replace(/\/+$/, "")}${u.search}${u.hash}`;
}

export interface JobRow {
	id: string;
	url: string | null;
	company_id: string | null;
	/** "" while it isn't known. */
	company: string;
	researched_at: number | null;
	title: string;
	location: string;
	source: string;
	posting_hash: string | null;
	/** form.ts */
	form: string | null;
	posted_on: string | null;
	salary: string;
	language: string;
	visa: string;
	deadline: string | null;
	needs_details: number;
	status: Status;
	status_reason: string;
	verdict: "apply" | "skip" | null;
	verdict_line: string;
	reasons: string;
	/** 1 to 5, 5 first. */
	priority: number | null;
	found_by: string;
	run_id: string | null;
	created_at: number;
	submitted_at: number | null;
	follow_up_at: number | null;
	/** There is an application for it. */
	begun: number;
	/** Whether its application got as far as an interview, whatever came of it. */
	interviewed: number;
}

/** SQL: this job is, or was before its status went on, in interviews. A step that was undone doesn't count (`jobs.interviewed`, docs/jobs/DATA.md). */
export const INTERVIEWED = "(jobs_jobs.submitted_at IS NOT NULL AND (jobs_jobs.status IN ('interview', 'offer') OR jobs_jobs.interviewed = 1))";

const select = (jobs: string) => `
	SELECT jobs_jobs.id, jobs_jobs.url, jobs_jobs.company_id, COALESCE(jobs_companies.name, '') AS company, jobs_companies.researched_at, jobs_jobs.title, jobs_jobs.location, jobs_jobs.source, jobs_jobs.posting_hash, jobs_jobs.form, jobs_jobs.posted_on,
	       jobs_jobs.salary, jobs_jobs.language, jobs_jobs.visa, jobs_jobs.deadline, ${NEEDS_DETAILS} AS needs_details, jobs_jobs.status, jobs_jobs.status_reason, jobs_jobs.verdict, jobs_jobs.verdict_line, jobs_jobs.reasons, jobs_jobs.priority,
	       jobs_jobs.found_by, jobs_jobs.run_id, jobs_jobs.created_at, jobs_jobs.submitted_at, jobs_jobs.follow_up_at, jobs_jobs.begun, ${INTERVIEWED} AS interviewed
	FROM ${jobs} LEFT JOIN jobs_companies ON jobs_companies.id = jobs_jobs.company_id`;

/** Every reader of jobs starts from this: deleted ones aren't there. */
export const SELECT_JOB = select("(SELECT * FROM jobs_jobs WHERE deleted_at IS NULL) AS jobs_jobs");
/** The same by this index of `jobs_jobs`, which SQLite would pass over for one that finds the rows but not their order. */
export const selectJobBy = (index: string): string => select(`(SELECT * FROM jobs_jobs INDEXED BY ${index} WHERE deleted_at IS NULL) AS jobs_jobs`);
/** For bringing one back. */
export const SELECT_ANY_JOB = select("jobs_jobs");

export async function jobRow(env: AppEnv, id: string): Promise<JobRow> {
	const row = await env.DB.prepare(`${SELECT_JOB} WHERE jobs_jobs.id = ?`).bind(id).first<JobRow>();
	if (!row) throw new HttpError(404, "No such job");
	return row;
}

/** What a job holds now, by API name; the posting by its fingerprint. */
export const factsOf = (r: JobRow): Record<Fact, string | null> => ({
	title: r.title,
	company: r.company,
	location: r.location,
	salary: r.salary,
	language: r.language,
	visa: r.visa,
	deadline: r.deadline,
	postedOn: r.posted_on,
	url: r.url,
	posting: r.posting_hash,
	form: r.form,
});

/** The company of a job by its name; the row of the company is there before. */
const companyField: Field = {
	column: "company_id",
	holds: (v) => ({ sql: "company_id IS (SELECT id FROM jobs_companies WHERE name_key = ?)", binds: [companyKey(String(v ?? ""))] }),
	put: (_, v) => ({ sql: "(SELECT id FROM jobs_companies WHERE name_key = ?)", binds: [companyKey(String(v ?? ""))] }),
};

/** History keeps the posting by its fingerprint, not its text. */
export const jobTarget: Target = {
	type: "job",
	table: "jobs_jobs",
	fields: {
		title: plain("title"),
		company: companyField,
		location: plain("location"),
		salary: plain("salary"),
		language: plain("language"),
		visa: plain("visa"),
		deadline: plain("deadline"),
		postedOn: plain("posted_on"),
		url: plain("url"),
		posting: plain("posting_hash"),
		form: plain("form"),
		priority: plain("priority"),
		submittedAt: plain("submitted_at"),
		followUpAt: plain("follow_up_at"),
	},
	stamped: true,
	mayRestore: async (env, id, to) => ("deleted" in to ? undefined : checkFacts(env, id, to)),
	restore: (env, owner, id, from, to, at) => ("deleted" in to ? restoreDeleted : restoreStatus)(env, owner, id, from, to, at),
	effects: (env, id, changed) => [
		...("url" in changed ? [env.DB.prepare("UPDATE jobs_jobs SET url_key = ? WHERE id = ?").bind(changed.url ? urlKey(String(changed.url)) : null, id), mustChange(env)] : []),
		// The file that was sent is known by that moment (application.ts freezeFiles).
		...(changed.submittedAt ? [env.DB.prepare("UPDATE jobs_cvs SET sent = json_set(sent, '$.at', ?) WHERE job_id = ? AND sent IS NOT NULL").bind(changed.submittedAt, id)] : []),
		// An application that is there already doesn't answer it.
		...(questionsIn(formOf((changed.form ?? null) as string | null) ?? []).length ? rewriteApplications(env, JSON.stringify([id]), now()) : []),
		// Another day to follow up: what Today asks now is over.
		...("followUpAt" in changed ? [closeFollowUps(env, JSON.stringify([id]), now())] : []),
		...("company" in changed ? [must(env, "(SELECT status FROM jobs_jobs WHERE id = ?) <> 'shortlisted'", id)] : []),
	],
};

/** Refuses facts a job can't take now: another job's address, another company in the middle of its research, nothing where an application rests on it. */
export async function checkFacts(env: AppEnv, id: string, to: Fields): Promise<void> {
	if (to.url) {
		const other = await env.DB.prepare(`${SELECT_JOB} WHERE jobs_jobs.url_key = ? AND jobs_jobs.id <> ?`).bind(urlKey(String(to.url)), id).first<JobRow>();
		if (other) throw new HttpError(409, `Another job has this address already: ${jobName(other)} (${other.id})`);
	}
	const { status } = await jobRow(env, id);
	if ("company" in to && status === "shortlisted") throw new HttpError(409, "The company is being researched for this job. Skip the job, change its company, then bring it back");
	const emptied = ESSENTIAL.find((name) => name in to && !to[name]);
	if (emptied && !["found", "skipped"].includes(status)) throw new HttpError(409, `The job needs its ${emptied} where it is now. Set it back to found first`);
}

/** The facts as they are stored: the company made and by its known name, the posting put away and by its fingerprint. */
export async function storeFacts(env: AppEnv, facts: Fields): Promise<Fields> {
	const out = { ...facts };
	if (facts.company) out.company = (await ensureCompany(env, String(facts.company))).name;
	if (facts.posting) out.posting = await storePosting(env, String(facts.posting));
	return out;
}
