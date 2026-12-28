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
import { SELECT_JOB, type JobRow } from "./facts";
import { formOf, type FormField } from "./form";
import { NO_PRIORITY, priorityOf } from "./known";
import { listNotes, type Note } from "./notes";
import { listPeople } from "./people";
import { readPosting } from "./posting";
import { STATUSES, type Status } from "./status";
import { AHEAD, WRITES_FROM } from "../work/lifecycle";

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
	const work = await env.DB.prepare("SELECT status FROM jobs_work WHERE status IN ('waiting', 'claimed', 'failed') AND (job_id = ? OR company_id = ?)").bind(r.id, r.status === "shortlisted" ? r.company_id : null).first<string>("status");
	if (work === "failed") {
		const asks = await env.DB.prepare("SELECT 1 FROM jobs_items JOIN jobs_work ON jobs_work.id = jobs_items.ref_id WHERE jobs_items.type = 'failed' AND jobs_items.state = 'open' AND (jobs_work.job_id = ? OR jobs_work.company_id = ?)").bind(r.id, r.company_id).first();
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
				if (await env.DB.prepare("SELECT 1 FROM jobs_cvs WHERE job_id = ?").bind(r.id).first()) return coco ? "Coco writes its application anew next. It takes a few minutes." : "Your assistant writes its application anew when it works next.";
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

/**
 * The parts of the list. With an assistant they are `running` (an application is written or was sent, and nothing came to an
 * end), `collected` (nobody wrote one yet), skipped and closed; without one `active` takes the place of what wasn't sent and `submitted`
 * of what was. A job that is `preparing` runs once there is a CV for it ({@link BEGUN}).
 */
export const FILTERS = {
	running: ["preparing", "ready", "submitted", "interview", "offer"],
	collected: ["found", "shortlisted", "preparing"],
	active: ["found", "shortlisted", "preparing", "ready"],
	submitted: ["submitted", "interview", "offer"],
	skipped: ["skipped"],
	closed: ["rejected", "closed"],
	all: STATUSES,
} as const satisfies Record<string, readonly Status[]>;
type Filter = keyof typeof FILTERS;

/** SQL: somebody began to write the application. */
const BEGUN = "EXISTS (SELECT 1 FROM jobs_cvs WHERE jobs_cvs.job_id = jobs_jobs.id)";
/** What of the jobs that are being prepared is in it: those begun, the others, or (null) both. */
const begunIn = (filter: Filter): 1 | 0 | null => (filter === "running" ? 1 : filter === "collected" ? 0 : null);

/** What runs in the order in which it matters to the owner: an offer first, what only waits for an answer last. */
const NEARNESS: Partial<Record<Status, number>> = { offer: 5, interview: 4, ready: 3, preparing: 2, submitted: 1 };
const nearness = `CASE jobs_jobs.status ${Object.entries(NEARNESS).map(([status, n]) => `WHEN '${status}' THEN ${n}`).join(" ")} END`;

const PAGE = 50;

/** The ids of the jobs in which every word of `q` is found (title, company, location), however it is spelled. */
async function matching(env: AppEnv, q: string): Promise<string[] | null> {
	const { terms } = parse(q);
	if (!terms.length) return null;
	const { results } = await env.DB.prepare("SELECT jobs_jobs.id, jobs_jobs.title || char(10) || COALESCE(jobs_companies.name, '') || char(10) || jobs_jobs.location || char(10) || COALESCE(jobs_jobs.url, '') || char(10) || COALESCE((SELECT name || '@' || mail_domain FROM jobs_names, jobs_settings WHERE job_id = jobs_jobs.id), '') AS words FROM jobs_jobs LEFT JOIN jobs_companies ON jobs_companies.id = jobs_jobs.company_id WHERE jobs_jobs.deleted_at IS NULL").all<{
		id: string;
		words: string;
	}>();
	return results.filter((r) => terms.every((term) => normalize(r.words).includes(term))).map((r) => r.id);
}

/** One part, newest first (what wasn't sent: the highest priority first; what runs: the nearest to an end first), and how many there are in each tab (of what `q` finds). */
export async function listJobs(env: AppEnv, query: { filter?: string; q?: string; cursor?: string }): Promise<{ jobs: JobSummary[]; next: string | null; counts: Record<Filter, number> }> {
	const filter = (query.filter ?? "active") as Filter;
	if (!Object.hasOwn(FILTERS, filter)) throw new HttpError(400, `filter must be one of: ${Object.keys(FILTERS).join(", ")}`);
	if (query.q && query.q.length > 200) throw new HttpError(400, "q is too long: at most 200 characters");
	const [level, at, after] = query.cursor ? decodeCursor(query.cursor, ["number", "number", "string"]) : [null, null, null];
	// Not a bare 0: SQL takes that for the number of a column.
	const order = filter === "running" ? nearness : filter === "active" || filter === "collected" ? priorityOf() : "(0 + 0)";
	const levelOf = (job: JobRow) => (filter === "running" ? NEARNESS[job.status]! : filter === "active" || filter === "collected" ? (job.priority ?? NO_PRIORITY) : 0);
	const ids = await matching(env, query.q ?? "");
	const found = "(?1 IS NULL OR jobs_jobs.id IN (SELECT value FROM json_each(?1)))";
	const list = ids && JSON.stringify(ids);
	const [per, page] = await Promise.all([
		env.DB.prepare(`SELECT status, ${BEGUN} AS begun, COUNT(*) AS n FROM jobs_jobs WHERE jobs_jobs.deleted_at IS NULL AND ${found} GROUP BY 1, 2`).bind(list).all<{ status: Status; begun: number; n: number }>(),
		env.DB.prepare(
			`${SELECT_JOB} WHERE ${found} AND jobs_jobs.status IN (SELECT value FROM json_each(?2)) AND (?6 IS NULL OR jobs_jobs.status <> 'preparing' OR ${BEGUN} = ?6) AND (?3 IS NULL OR (${order}, jobs_jobs.created_at, jobs_jobs.id) < (?3, ?4, ?5))
			 ORDER BY ${order} DESC, jobs_jobs.created_at DESC, jobs_jobs.id DESC LIMIT ${PAGE + 1}`,
		)
			.bind(list, JSON.stringify(FILTERS[filter]), level, at, after, begunIn(filter))
			.all<JobRow>(),
	]);
	const jobs = page.results.slice(0, PAGE);
	const last = jobs.at(-1);
	const count = (part: Filter) => {
		const [statuses, begun]: [readonly Status[], number | null] = [FILTERS[part], begunIn(part)];
		return per.results.filter((r) => statuses.includes(r.status) && (begun === null || r.status !== "preparing" || r.begun === begun)).reduce((sum, r) => sum + r.n, 0);
	};
	return {
		jobs: jobs.map(toSummary),
		next: page.results.length > PAGE && last ? encodeCursor([levelOf(last), last.created_at, last.id]) : null,
		counts: Object.fromEntries((Object.keys(FILTERS) as Filter[]).map((name) => [name, count(name)])) as Record<Filter, number>,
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
		 FROM (${SELECT_JOB} WHERE jobs_jobs.submitted_at IS NOT NULL)`,
	).first<TrackRecord>())!;
}
