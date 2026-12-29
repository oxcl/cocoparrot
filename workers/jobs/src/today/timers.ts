// What time alone puts on Today. Each finds what is due and marks it in the same batch, so it is said once.
import { commit } from "../db";
import { openItems } from "../items";
import { SENT } from "../jobs/status";
import { jobName } from "../jobs/known";
import type { AppEnv } from "../lib";
import { tell } from "../push";

const DAY = 86_400_000;

/** The day to follow up on an application: a week after submitting, or the one the owner chose. The timer is over then. */
export async function followUps(env: AppEnv, at: number): Promise<void> {
	const due = `jobs_jobs.deleted_at IS NULL AND jobs_jobs.status IN (${SENT.map((s) => `'${s}'`).join(", ")}) AND jobs_jobs.follow_up_at <= ?`;
	const [, { results }] = await commit(env, [
		openItems(env, "followup", "todo", { sql: `SELECT jobs_jobs.id AS about, jobs_jobs.id AS job_id, jobs_jobs.id AS ref_id, '{}' AS data FROM jobs_jobs WHERE ${due}`, binds: [at] }, at, true),
		env.DB.prepare(`UPDATE jobs_jobs SET follow_up_at = NULL WHERE ${due} RETURNING title, url, (SELECT name FROM jobs_companies WHERE id = jobs_jobs.company_id) AS company`).bind(at),
	]);
	const jobs = results as { title: string; url: string | null; company: string | null }[];
	if (jobs.length) await tell(env, "followup", jobs.length === 1 ? `Time to follow up on ${jobName(jobs[0])}` : `Time to follow up on ${jobs.length} applications`);
}

/** An agent that used to work on its own and stopped: it had runs on 3 days of the 14 before it was last seen, 2 days ago or more. */
const QUIET = { runDays: 3, within: 14 * DAY, after: 2 * DAY };

export async function quietAgents(env: AppEnv, at: number): Promise<void> {
	const quiet = `jobs_agents.revoked_at IS NULL AND jobs_agents.quiet_since IS NULL AND jobs_agents.last_seen_at <= ?
		AND (SELECT COUNT(DISTINCT date(opened_at / 1000, 'unixepoch')) FROM jobs_runs WHERE jobs_runs.agent_id = jobs_agents.id AND jobs_runs.opened_at BETWEEN jobs_agents.last_seen_at - ${QUIET.within} AND jobs_agents.last_seen_at) >= ${QUIET.runDays}`;
	const since = at - QUIET.after;
	const text = "jobs_agents.name || ' used to work regularly and hasn''t been seen since ' || date(jobs_agents.last_seen_at / 1000, 'unixepoch') || '. Look whether it still runs.'";
	const [, { results }] = await commit(env, [
		openItems(env, "quiet", "update", { sql: `SELECT jobs_agents.id AS about, NULL AS job_id, jobs_agents.id AS ref_id, json_object('text', ${text}) AS data FROM jobs_agents WHERE ${quiet}`, binds: [since] }, at, true),
		env.DB.prepare(`UPDATE jobs_agents SET quiet_since = ? WHERE ${quiet} RETURNING name`).bind(at, since),
	]);
	const names = (results as { name: string }[]).map((r) => r.name);
	if (names.length) await tell(env, "quiet", `${names.join(", ")} went quiet: not seen for two days.`);
}
