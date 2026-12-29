// Jobs as they are read: one with everything about it, and the lists of the Jobs tab.
import { decodeCursor, encodeCursor, normalize, parse } from "@coco/items";
import { jobActivity, type Activity } from "../activity";
import { isAssisted, whoWorks } from "../agents";
import { isOwner, type Caller } from "../caller";
import { getResearch, type Contact, type Research } from "../companies";
import { HttpError, type AppEnv } from "../lib";
import { jobItems, type Item } from "../today/read";
import { getAnswers, type Answer } from "./answers";
import { getCv, photoMissing, type Cv } from "./application";
import { INTERVIEWED, SELECT_JOB, selectJobBy, type JobRow } from "./facts";
import { formOf, type FormField } from "./form";
import { NO_PRIORITY, priorityOf } from "./known";
import { listNotes, type Note } from "./notes";
import { listPeople } from "./people";
import { readPosting } from "./posting";
import type { Status } from "./status";
import { AHEAD, OPEN, WRITES_FROM } from "../work/lifecycle";

export interface JobSummary {
	id: string;
	title: string;
	company: string;
	location: string;
	salary: string;
	status: Status;
	statusReason: string;
	verdict: JobRow["verdict"];
	verdictLine: string;
	/** 1 to 5, 5 first; null while no agent gave it one. */
	priority: number | null;
	postedOn: string | null;
	createdAt: number;
	needsDetails: boolean;
	url: string | null;
	submittedAt: number | null;
	/** Its application got as far as an interview, whatever came of it. */
	interviewed: boolean;
}

export const toSummary = (r: JobRow): JobSummary => ({
	id: r.id,
	title: r.title,
	company: r.company,
	location: r.location,
	salary: r.salary,
	status: r.status,
	statusReason: r.status_reason,
	verdict: r.verdict,
	verdictLine: r.verdict_line,
	priority: r.priority,
	postedOn: r.posted_on,
	createdAt: r.created_at,
	needsDetails: !!r.needs_details,
	url: r.url,
	submittedAt: r.submitted_at,
	interviewed: !!r.interviewed,
});

/** `own`: kept by the owner, who may change it (people.ts). */
export type JobContact = Contact & { own: boolean };

export interface Job extends JobSummary {
	source: string;
	language: string;
	visa: string;
	deadline: string | null;
	posting: string;
	/** What the application form asks for; null when nobody saw it. */
	form: FormField[] | null;
	reasons: string[];
	foundBy: string;
	run: { id: string; purpose: string } | null;
	notes: Note[];
	research: Research | null;
	/** The owner's own first, then those research found at the company. */
	contacts: JobContact[];
	cv: Cv | null;
	answers: Answer[];
	followUpAt: number | null;
	nextStep: string;
	items?: Item[];
	activity?: Activity[];
}

export async function nextStep(env: AppEnv, r: JobRow): Promise<string> {
	if (["found", "shortlisted", "preparing"].includes(r.status) && !(await isAssisted(env))) return "Apply, then press “I applied”.";
	const work = await env.DB.prepare(`SELECT status FROM jobs_work WHERE ${OPEN} AND job_id = ? UNION ALL SELECT status FROM jobs_work WHERE ${OPEN} AND company_id = ?`).bind(r.id, r.status === "shortlisted" ? r.company_id : null).first<string>("status");
	if (work === "failed") {
		const asks = await env.DB.prepare("SELECT 1 FROM jobs_items CROSS JOIN jobs_work ON jobs_work.id = jobs_items.ref_id WHERE jobs_items.type = 'failed' AND jobs_items.state = 'open' AND (jobs_work.job_id = ? OR jobs_work.company_id = ?)").bind(r.id, r.company_id).first();
		return `This failed 3 times. ${asks ? "Start it again in Today." : "Skip the job and bring it back to start again."}`;
	}
	const coco = (await whoWorks(env)) === "coco";
	switch (r.status) {
		case "found":
			return work === "claimed" ? "It is being judged." : `${coco ? "Coco" : "An agent"} judges it next.`;
		case "shortlisted":
			return work === "claimed" ? "The company is being researched." : `${coco ? "Coco" : "An agent"} researches the company next.`;
		case "preparing": {
			if (work === "claimed") return "Its application is being written.";
			if (work) {
				if (r.begun) return coco ? "Coco writes its application anew next. It takes a few minutes." : "Your assistant writes its application anew when it works next.";
				if ((r.priority ?? NO_PRIORITY) < WRITES_FROM) return `Its application is written once you have fewer than ${AHEAD} to go through. Raise its priority to High to have it sooner.`;
				return `${coco ? "Coco writes its application soon." : "Your assistant writes its application when it works next."} The best jobs come first.`;
			}
			const open = await env.DB.prepare("SELECT 1 FROM jobs_items WHERE job_id = ? AND state = 'open' AND type IN ('rewrite', 'answer')").bind(r.id).first();
			if (open) return "Write what Today asks for this job.";
			const problem = await env.DB.prepare("SELECT pdf_problem FROM jobs_cvs WHERE job_id = ?").bind(r.id).first<string>("pdf_problem");
			return problem ? `Its CV can't be made. ${problem}.` : "Its application isn't finished yet.";
		}
		case "ready":
			return `${(await photoMissing(env, r.id)) ? "Its CV should have your photo: add one in Profile, Basics. Then submit it" : "Submit it"}, then mark it submitted.`;
		case "submitted":
			return "Wait for an answer; Today reminds you to follow up.";
		case "interview":
			return "Prepare for the interview.";
		case "offer":
			return "Decide on the offer.";
		case "skipped":
		case "rejected":
		case "closed":
			return "Nothing is left to do.";
	}
}

/** Everything about a job. Its Today items and history are the owner's. */
export async function getJob(env: AppEnv, caller: Caller, r: JobRow): Promise<Job> {
	const summary = toSummary(r);
	const [posting, notes, people, about, cv, answers, step, run, items, activity] = await Promise.all([
		readPosting(env, r.posting_hash),
		listNotes(env, r.id),
		listPeople(env, r.id),
		getResearch(env, r.company_id),
		getCv(env, caller, r),
		getAnswers(env, caller, r.id),
		nextStep(env, r),
		env.DB.prepare("SELECT id, purpose FROM jobs_runs WHERE id = ?").bind(r.run_id).first<{ id: string; purpose: string }>(),
		isOwner(caller) ? jobItems(env, caller, r.id) : undefined,
		isOwner(caller) ? jobActivity(env, caller, r.id, 30) : undefined,
	]);
	return {
		...summary,
		source: r.source,
		language: r.language,
		visa: r.visa,
		deadline: r.deadline,
		posting,
		form: formOf(r.form),
		reasons: JSON.parse(r.reasons),
		foundBy: r.found_by,
		run,
		notes,
		research: about.research,
		contacts: [...people.map((p) => ({ ...p, matching: "", own: true })), ...about.contacts.map((c) => ({ ...c, own: false }))],
		cv,
		answers,
		followUpAt: r.follow_up_at,
		nextStep: step,
		items,
		activity,
	};
}

const PRIORITY = priorityOf();
/** What runs in the order in which it matters to the owner: an offer first, what only waits for an answer last. */
const NEAR: Partial<Record<Status, number>> = { offer: 5, interview: 4, ready: 3, preparing: 2 };
const NEARNESS = `CASE jobs_jobs.status ${Object.entries(NEAR).map(([status, n]) => `WHEN '${status}' THEN ${n}`).join(" ")} ELSE 1 END`;

/**
 * The parts of the list. With an assistant they are `running` (an application is written or was sent, and nothing came to an
 * end), `collected` (nobody wrote one yet), skipped and closed; without one `active` takes the place of what wasn't sent and `submitted`
 * of what was. A job that is `preparing` runs once there is an application for it (`begun`). Newest first, or by `level` before that.
 * Each has an index of its name with these very words (docs/jobs/DATA.md).
 */
export const FILTERS = {
	running: { is: "(jobs_jobs.status IN ('ready', 'submitted', 'interview', 'offer') OR jobs_jobs.status = 'preparing' AND jobs_jobs.begun = 1)", level: NEARNESS },
	collected: { is: "(jobs_jobs.status IN ('found', 'shortlisted') OR jobs_jobs.status = 'preparing' AND jobs_jobs.begun = 0)", level: PRIORITY },
	active: { is: "jobs_jobs.status IN ('found', 'shortlisted', 'preparing', 'ready')", level: PRIORITY },
	submitted: { is: "jobs_jobs.status IN ('submitted', 'interview', 'offer')", level: null },
	skipped: { is: "jobs_jobs.status IN ('skipped')", level: null },
	closed: { is: "jobs_jobs.status IN ('rejected', 'closed')", level: null },
	all: { is: "1", level: null },
} as const satisfies Record<string, { is: string; level: string | null }>;
type Filter = keyof typeof FILTERS;
const PARTS = Object.keys(FILTERS) as Filter[];
type Counts = Record<Filter, number>;

/** SQL: how many of these rows, each `n` jobs, are in every part. */
const COUNTS = PARTS.map((part) => `COALESCE(SUM(CASE WHEN ${FILTERS[part].is} THEN n END), 0) AS "${part}"`).join(", ");

const PAGE = 50;

/** The ids of the jobs in which every word of `q` is found (title, company, location), however it is spelled: JSON, or null when nothing is looked for. This one reads all jobs. */
async function matching(env: AppEnv, q: string): Promise<string | null> {
	const { terms } = parse(q);
	if (!terms.length) return null;
	const { results } = await env.DB.prepare("SELECT jobs_jobs.id, jobs_jobs.title || char(10) || COALESCE(jobs_companies.name, '') || char(10) || jobs_jobs.location || char(10) || COALESCE(jobs_jobs.url, '') || char(10) || COALESCE((SELECT name || '@' || mail_domain FROM jobs_names, jobs_settings WHERE job_id = jobs_jobs.id), '') AS words FROM jobs_jobs LEFT JOIN jobs_companies ON jobs_companies.id = jobs_jobs.company_id WHERE jobs_jobs.deleted_at IS NULL").all<{
		id: string;
		words: string;
	}>();
	return JSON.stringify(results.filter((r) => terms.every((term) => normalize(r.words).includes(term))).map((r) => r.id));
}

/** One part, newest first (what wasn't sent: the highest priority first; what runs: the nearest to an end first), and how many there are in each tab (of what `q` finds). */
export async function listJobs(env: AppEnv, query: { filter?: string; q?: string; cursor?: string }): Promise<{ jobs: JobSummary[]; next: string | null; counts: Counts }> {
	const filter = (query.filter ?? "active") as Filter;
	if (!Object.hasOwn(FILTERS, filter)) throw new HttpError(400, `filter must be one of: ${PARTS.join(", ")}`);
	if (query.q && query.q.length > 200) throw new HttpError(400, "q is too long: at most 200 characters");
	const after = query.cursor ? decodeCursor(query.cursor, ["number", "number", "string"]) : null;
	const { is, level } = FILTERS[filter];
	const place = [...(level ? [level] : []), "jobs_jobs.created_at", "jobs_jobs.id"];
	const from = after && (level ? after : after.slice(1));
	const ids = await matching(env, query.q ?? "");
	const found = ids === null ? "" : " AND jobs_jobs.id IN (SELECT value FROM json_each(?))";
	const given = ids === null ? [] : [ids];
	const [counts, page] = await Promise.all([
		env.DB.prepare(ids === null ? `SELECT ${COUNTS} FROM jobs_job_counts AS jobs_jobs` : `SELECT ${COUNTS} FROM (SELECT status, begun, 1 AS n FROM jobs_jobs WHERE deleted_at IS NULL${found}) AS jobs_jobs`).bind(...given).first<Counts>(),
		env.DB.prepare(`${ids === null ? selectJobBy(`jobs_${filter}`) : SELECT_JOB} WHERE ${is}${found}${from ? ` AND (${place.join(", ")}) < (${from.map(() => "?").join(", ")})` : ""} ORDER BY ${place.map((p) => `${p} DESC`).join(", ")} LIMIT ${PAGE + 1}`)
			.bind(...given, ...(from ?? []))
			.all<JobRow>(),
	]);
	const jobs = page.results.slice(0, PAGE);
	const last = jobs.at(-1);
	return {
		jobs: jobs.map(toSummary),
		next: page.results.length > PAGE && last ? encodeCursor([level === NEARNESS ? (NEAR[last.status] ?? 1) : level ? (last.priority ?? NO_PRIORITY) : 0, last.created_at, last.id]) : null,
		counts: counts!,
	};
}

/** The other jobs of the same company, newest first. */
export async function jobsBeside(env: AppEnv, job: JobRow): Promise<JobSummary[]> {
	return (await env.DB.prepare(`${SELECT_JOB} WHERE jobs_jobs.company_id = ? AND jobs_jobs.id <> ? ORDER BY jobs_jobs.created_at DESC, jobs_jobs.id DESC LIMIT ${PAGE}`).bind(job.company_id, job.id).all<JobRow>()).results.map(toSummary);
}

/** What came of the applications that were sent. */
export interface TrackRecord {
	sent: number;
	/** No answer yet. */
	waiting: number;
	/** Got as far as an interview, whatever came of it. */
	interviewed: number;
	offers: number;
	rejected: number;
}

export async function trackRecord(env: AppEnv): Promise<TrackRecord> {
	return (await env.DB.prepare(
		`SELECT COUNT(*) AS sent, COALESCE(SUM(status = 'submitted'), 0) AS waiting, COALESCE(SUM(interviewed), 0) AS interviewed, COALESCE(SUM(status = 'offer'), 0) AS offers, COALESCE(SUM(status = 'rejected'), 0) AS rejected
		 FROM (SELECT status, ${INTERVIEWED} AS interviewed FROM jobs_jobs WHERE submitted_at IS NOT NULL AND deleted_at IS NULL)`,
	).first<TrackRecord>())!;
}
