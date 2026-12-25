import type { Caller } from "../caller";
import { edit } from "../change";
import { HttpError, type AppEnv } from "../lib";
import type { Fields } from "../target";
import { checkFacts, factsOf, jobRow, jobTarget, readFacts, storeFacts, type Fact } from "./facts";
import type { Status } from "./status";
import { jobName, readPriority } from "./known";
import { getJob, FILTERS, type Job } from "./view";


/** Changes the facts of a job. Its status has a way of its own (status.ts). */
export async function updateJob(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<Job> {
	const row = await jobRow(env, id);
	const from = factsOf(row);
	const sent = await storeFacts(env, readFacts(body));
	const to = Object.fromEntries(Object.entries(sent).filter(([name, value]) => value !== from[name as Fact]));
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
