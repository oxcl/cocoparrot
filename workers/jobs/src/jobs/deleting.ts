// Deleting jobs. A deleted job is closed, so that all that was going on for it ends as it does for any closed one, and
// then nobody reads it any more (facts.ts SELECT_JOB). Undo brings it back as it was.
import { commitChange, record } from "../activity";
import type { Owner } from "../caller";
import { again, Conflict, must, mustChange } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import type { Fields, Restored } from "../target";
import { SELECT_ANY_JOB, SELECT_JOB, urlKey, type JobRow } from "./facts";
import { jobName } from "./known";
import { apply, plan, rowsOf, type Status } from "./status";

/** What deletes them, and what history keeps of each. */
async function deleting(env: AppEnv, owner: Owner, jobs: readonly JobRow[], at: number): Promise<{ statements: D1PreparedStatement[]; fields: Map<string, { before: Fields; after: Fields }> }> {
	const moves = (await Promise.all(jobs.map((job) => plan(env, owner, [job], "closed", { reason: job.status_reason }, at)))).flat();
	const ids = JSON.stringify(jobs.map((job) => job.id));
	return {
		statements: [
			...(moves.length ? apply(env, owner, moves, at) : []),
			env.DB.prepare("UPDATE jobs_items SET state = 'cancelled', closed_at = ? WHERE state = 'open' AND job_id IN (SELECT value FROM json_each(?))").bind(at, ids),
			// Nobody answers what was said about it.
			env.DB.prepare("UPDATE jobs_notes SET heard_at = ? WHERE agent_id IS NULL AND heard_at IS NULL AND job_id IN (SELECT value FROM json_each(?))").bind(at, ids),
			env.DB.prepare("UPDATE jobs_jobs SET deleted_at = ?, url_key = NULL, updated_at = ? WHERE deleted_at IS NULL AND id IN (SELECT value FROM json_each(?))").bind(at, at, ids),
			must(env, "changes() = ?", jobs.length),
		],
		fields: new Map(
			jobs.map((job) => {
				const followUpAt = moves.find((m) => m.id === job.id)?.from.followUpAt ?? null;
				const kept = { statusReason: job.status_reason };
				return [job.id, { before: { ...kept, status: job.status, followUpAt, deleted: false }, after: { ...kept, status: "closed", followUpAt: null, deleted: true } }];
			}),
		),
	};
}

/** Deletes all these jobs, or none. */
export async function deleteJobs(env: AppEnv, owner: Owner, ids: readonly string[]): Promise<void> {
	await again(async () => {
		const at = now();
		const jobs = await rowsOf(env, ids);
		const { statements, fields } = await deleting(env, owner, jobs, at);
		await commitChange(env, owner, [
			...statements,
			record(
				env,
				owner,
				jobs.map((job) => ({ action: "job.delete", targetType: "job", targetId: job.id, jobId: job.id, summary: `Deleted ${jobName(job)}`, ...fields.get(job.id) })),
				at,
			),
		]);
	});
}

/** Undo of deleting a job, and its redo. */
export async function restoreDeleted(env: AppEnv, owner: Owner, id: string, from: Fields, to: Fields, at: number): Promise<Restored> {
	if (to.deleted) {
		const [job] = await rowsOf(env, [id]);
		const { statements, fields } = await deleting(env, owner, [job], at);
		return { statements, ...fields.get(id)! };
	}
	const job = await env.DB.prepare(`${SELECT_ANY_JOB} WHERE jobs_jobs.id = ? AND jobs_jobs.deleted_at IS NOT NULL`).bind(id).first<JobRow>();
	if (!job) throw new Conflict();
	const key = job.url && urlKey(job.url);
	const other = key && (await env.DB.prepare(`${SELECT_JOB} WHERE jobs_jobs.url_key = ?`).bind(key).first<JobRow>());
	if (other) throw new HttpError(409, `${jobName(other)} was added again since, with the same address. Delete that one first`);
	const moves = await plan(env, owner, [job], to.status as Status, { reason: String(to.statusReason), followUpAt: to.followUpAt as number | null }, at);
	return {
		statements: [env.DB.prepare("UPDATE jobs_jobs SET deleted_at = NULL, url_key = ?, updated_at = ? WHERE id = ? AND deleted_at IS NOT NULL").bind(key, at, id), mustChange(env), ...(moves.length ? apply(env, owner, moves, at) : [])],
		before: from,
		after: to,
	};
}
