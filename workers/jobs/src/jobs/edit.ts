import { isOwner, type Caller } from "../caller";
import { edit } from "../change";
import { HttpError, now, type AppEnv } from "../lib";
import type { Fields } from "../target";
import { checkFacts, factsOf, jobRow, jobTarget, readFacts, storeFacts, type JobRow } from "./facts";
import { SENT, type Status } from "./status";
import { moment } from "../validation";
import { jobName, readPriority } from "./known";
import { getJob, FILTERS, type Job } from "./view";


/** When the owner says that it was sent, and when to follow up on it. Whether it was sent at all is its status. */
function readDays(caller: Caller, job: JobRow, body: Fields): Fields {
	const sent = Object.fromEntries(Object.entries(body).filter(([, v]) => v !== undefined));
	if (Object.keys(sent).length && !isOwner(caller)) throw new HttpError(400, "Only the owner says when the application was sent and when to follow up on it");
	if ("submittedAt" in sent) sent.submittedAt = readSentAt(sent.submittedAt);
	if (sent.submittedAt && [...FILTERS.active, ...FILTERS.skipped].includes(job.status as never)) throw new HttpError(409, `${jobName(job)} wasn't sent yet. Mark it submitted first`);
	if ("followUpAt" in sent && sent.followUpAt !== null) {
		sent.followUpAt = moment(sent.followUpAt, "followUpAt");
		if (!SENT.includes(job.status)) throw new HttpError(409, `${jobName(job)} is ${job.status}: there is nothing to follow up on`);
	}
	return sent;
}

/** When it was sent: not later than now, wherever the owner's day has begun already. */
export function readSentAt(v: unknown): number {
	const at = moment(v, "submittedAt");
	if (at > now() + 86_400_000) throw new HttpError(400, "submittedAt is in the future");
	return at;
}

/** Changes the facts of a job. Its status has a way of its own (status.ts). */
export async function updateJob(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<Job> {
	const row = await jobRow(env, id);
	const { submittedAt, followUpAt, ...facts } = body;
	const from: Fields = { ...factsOf(row), submittedAt: row.submitted_at, followUpAt: row.follow_up_at };
	const sent = { ...(await storeFacts(env, readFacts(facts))), ...readDays(caller, row, { submittedAt, followUpAt }) };
	const to = Object.fromEntries(Object.entries(sent).filter(([name, value]) => value !== from[name]));
	if (Object.keys(to).length) {
		await checkFacts(env, id, to);
		await edit(env, caller, jobTarget, id, from, to, { summary: `Changed ${jobName(row)}`, jobId: id, runId });
	}
	return getJob(env, caller, await jobRow(env, id));
}

/** Moves a job up or down among those an application can still be sent for. */
export async function setPriority(env: AppEnv, caller: Caller, id: string, v: unknown, runId: string | null): Promise<{ id: string; priority: number }> {
	const row = await jobRow(env, id);
	const priority = readPriority(v);
	if (!(FILTERS.active as readonly Status[]).includes(row.status)) throw new HttpError(409, `${jobName(row)} is ${row.status}, so its priority makes no difference any more`);
	await edit(env, caller, jobTarget, id, { priority: row.priority }, { priority }, { summary: `Priority of ${jobName(row)}: ${row.priority ?? "none"} to ${priority}`, verb: "priority", jobId: id, runId });
	return { id, priority };
}
