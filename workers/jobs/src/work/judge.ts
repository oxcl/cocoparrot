// Judge: does this job fit the owner and the search, seen beside every other job and what came of it? The verdict
// decides where the job goes, the priority what comes first.
import { editing } from "../change";
import { ensureCompany } from "../companies";
import { mustChange } from "../db";
import { checkFacts, factsOf, FACTS, jobRow, jobTarget, readFacts, storeFacts, type Fact, type JobRow } from "../jobs/facts";
import { jobName, PRIORITIES, readPriority } from "../jobs/known";
import { apply, plan, recordMoves, type Status } from "../jobs/status";
import { jobsBeside, trackRecord } from "../jobs/view";
import { HttpError, type AppEnv } from "../lib";
import { getProfile } from "../profile/overview";
import { activeSearch } from "../search";
import type { Fields } from "../target";
import { list, object, oneLine, oneOf, requiredText } from "../validation";
import type { Kind } from "./kind";
import { jobForWork, missingIn } from "./payload";

/** Where a verdict sends the job. The verdict counts: nobody is asked to approve it. */
const GOES = { apply: "shortlisted", skip: "skipped" } as const satisfies Record<string, Status>;
type Verdict = keyof typeof GOES;
const VERDICTS = Object.keys(GOES) as Verdict[];

const DETAILS = FACTS.filter((name) => name !== "url" && name !== "form");

/** The facts it adds: only what isn't known yet, so nothing the owner or another agent wrote is lost. */
function readDetails(job: JobRow, v: unknown, verdict: string): Fields {
	const details = v === undefined || v === null ? {} : readFacts(object(v, "details", DETAILS));
	const known = factsOf(job);
	for (const name of Object.keys(details)) {
		const has = known[name as Fact];
		if (has && has !== "unknown") throw new HttpError(400, `details.${name}: the job has its ${name} already. Leave it out; if it is wrong, say so in a note`);
	}
	const missing = missingIn(job).filter((name) => !details[name]);
	if (missing.length && verdict !== "skip") {
		throw new HttpError(400, `details is missing ${missing.join(", ")}: the owner added this job as a bare link or text. Find them out and send them in details, or skip the job if you can't`);
	}
	return details;
}

export const judge: Kind = {
	about:
		"Decide whether a job fits the owner and the search, and how much it is worth the owner's time next to the other jobs. The agents that add jobs know nothing of each other or of what was there before; you see all of it: every job, what was decided about it, and what came of the applications.",
	gives: "in each piece job (with posting, notes, and `missing`: what isn't known about it yet) and `companyJobs` (the other jobs of this company, as `GET /jobs` answers them); for all of them search, profile and `record` (of all applications: sent, waiting for an answer, interviewed, offers, rejected)",
	fields: {
		verdict: `${VERDICTS.join(", ")}. apply: its company is researched next. skip: it is put away, with your line as the reason`,
		line: "the verdict in one line, which the owner reads first (up to 300 characters)",
		priority: `a whole number from ${PRIORITIES[0]} (last) to ${PRIORITIES.at(-1)} (first), needed unless the verdict is skip: what is done first`,
		reasons: "list of texts, at least one: what speaks for and against it, with what the posting says and what earlier jobs show",
		details: `optional object with facts that aren't known yet: ${DETAILS.join(", ")}. When \`missing\` isn't empty it must have those, unless the verdict is skip`,
	},
	example: {
		verdict: "apply",
		line: "Backend role in Berlin that asks for what the shipped projects show",
		priority: 4,
		reasons: ["The posting asks for TypeScript and SQL; two projects use both", "The salary is above the minimum", "No earlier application to this company, and nothing like it was skipped"],
		details: { salary: "60,000 to 70,000 euros a year" },
	},
	rules: [
		"Read the posting whole. `search` has the owner's searches: a job fits when it fits one of them whole, with everything that one asks for (an empty list or null asks for nothing), and nothing it has is under `avoid`. Then check it against the profile. Name in the reasons which search it fits.",
		"Then look at what came before: `companyJobs`, and jobs like it with `GET /jobs?filter=all&q=`. `GET /jobs/:id` has everything about one. The same job under another address, a company that said no lately, what the owner skipped and why, and the kinds of jobs that led to interviews all count. Name in the reasons what you went by.",
		"A few answers prove little. Don't read a success rate out of a handful of applications, and don't count those that still wait as failed.",
		"Set the priority against the jobs in `GET /jobs?filter=active`, so that the order is right: how well it fits, the chances, and how soon it has to be sent. If everything is a 5, nothing is. When this job shows that another one stands too high or too low, move that one with `PUT /jobs/:id/priority`.",
		"Say what the posting says. What it doesn't say is unknown, not a reason.",
		"The decision is yours: the owner isn't asked. When you are in doubt, the verdict is apply with a low priority, and the line says what the doubt is.",
	],

	async shared(env, agent) {
		const [search, profile, record] = await Promise.all([activeSearch(env), getProfile(env, agent), trackRecord(env)]);
		return { search, profile, record };
	},

	async payload(env, _agent, work) {
		const row = await jobRow(env, work.job_id!);
		const [job, companyJobs] = await Promise.all([jobForWork(env, row), jobsBeside(env, row)]);
		return { job, companyJobs };
	},

	async complete(env: AppEnv, agent, work, body, runId, at) {
		const verdict = oneOf(body.verdict, "verdict", VERDICTS);
		const line = oneLine(body.line, "line", 300);
		const priority = verdict === "skip" ? null : readPriority(body.priority);
		const reasons = list(body.reasons, "reasons", 20, (r, what) => requiredText(r, what, 1000));
		if (!reasons.length) throw new HttpError(400, "reasons is empty: give at least one");
		const read = await jobRow(env, work.job_id!);
		const from = factsOf(read);
		const details = await storeFacts(env, readDetails(read, body.details, verdict));
		await checkFacts(env, read.id, details);

		// The job as it will be, which is what its next step depends on.
		const company = details.company ? await ensureCompany(env, String(details.company)) : null;
		const job: JobRow = {
			...read,
			title: String(details.title ?? read.title),
			posting_hash: (details.posting as string | undefined) ?? read.posting_hash,
			...(company && { company: company.name, company_id: company.id, researched_at: company.researched_at }),
		};
		job.needs_details = missingIn(job).length ? 1 : 0;
		const name = jobName(job);
		const moves = await plan(env, agent, [job], GOES[verdict], { reason: verdict === "skip" ? line : "" }, at);
		const summary = `Judged ${name}: ${verdict}. ${line}`;
		return {
			result: { job: { id: job.id, verdict, status: moves[0].to.status } },
			statements: [
				...editing(env, agent, jobTarget, job.id, from, details, { summary: `Filled in what was missing about ${name}`, jobId: job.id, runId }, at),
				env.DB.prepare("UPDATE jobs_jobs SET verdict = ?, verdict_line = ?, reasons = ?, priority = ?, updated_at = ? WHERE id = ? AND status = 'found'").bind(verdict, line, JSON.stringify(reasons), priority, at, job.id),
				mustChange(env),
				...apply(env, agent, moves, at),
				recordMoves(env, agent, moves, runId, at, () => summary),
			],
		};
	},
};
