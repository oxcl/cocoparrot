// Applications that aren't sent follow what they are made of. After every change (router.ts) and every few minutes
// (cron.ts) this looks at what is, not at what happened: a CV with nothing open gets its file and its job is ready; a
// ready job in which something opened again goes back. So no way of changing something can forget it.
import { commitChange } from "../activity";
import { SYSTEM } from "../caller";
import { FILE_FRESH, makeFile, UNFINISHED } from "../cv/file";
import { again } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import { tell, tellNowAndThen } from "../push";
import { unfinished } from "./application";
import { jobRow } from "./facts";
import { jobName } from "./known";
import { apply, plan, recordMoves, type Status } from "./status";

interface Unsettled {
	id: string;
	status: Status;
	open: number;
	problem: string;
}

/** Moves the job, unless it moved by itself since it was looked at. */
const move = (env: AppEnv, { id, status }: Unsettled, to: "ready" | "preparing"): Promise<boolean> =>
	again(async () => {
		const job = await jobRow(env, id);
		if (job.status !== status) return false;
		const at = now();
		const moves = (await plan(env, SYSTEM, [job], to, {}, at)).map((m) => ({ ...m, reopened: to === "preparing" }));
		await commitChange(env, SYSTEM, [
			...apply(env, SYSTEM, moves, at),
			recordMoves(env, SYSTEM, moves, null, at, (m) => (m.reopened ? `${m.name} isn't ready any more: something in its application is open again` : `${m.name} is ready to submit`)),
		]);
		return true;
	});

async function settle(env: AppEnv, job: Unsettled): Promise<void> {
	const problem = job.open ? "" : await makeFile(env, job.id);
	const to = job.open || problem ? "preparing" : "ready";
	const moved = to !== job.status && (await move(env, job, to));
	const name = jobName(await jobRow(env, job.id));
	if (moved && to === "ready") await tellNowAndThen(env, "ready", `${name} is ready to submit.`);
	if (problem && problem !== job.problem) await tell(env, "cv", `The CV for ${name} can't be made. ${problem}.`);
}

/** `patient`: leaves out the CVs whose making was cut off, which would end this request too. */
export async function settleApplications(env: AppEnv, patient = false): Promise<void> {
	// CROSS JOIN: from the CVs to their jobs, as most jobs in preparing have none yet.
	const { results } = await env.DB.prepare(
		`SELECT id, status, open, problem FROM (
		   SELECT jobs_jobs.id, jobs_jobs.status, ${unfinished("jobs_jobs.id")} AS open, ${FILE_FRESH} AS fresh, jobs_cvs.pdf_key IS NOT NULL AS made, jobs_cvs.pdf_problem AS problem
		   FROM jobs_cvs CROSS JOIN jobs_jobs ON jobs_jobs.id = jobs_cvs.job_id WHERE jobs_jobs.status IN ('preparing', 'ready') AND NOT (? AND jobs_cvs.pdf_problem = ?))
		 WHERE CASE status WHEN 'ready' THEN open OR NOT fresh OR NOT made ELSE (made OR NOT fresh) AND NOT open END`,
	).bind(patient ? 1 : 0, UNFINISHED).all<Unsettled>();
	for (const job of results) {
		await settle(env, job).catch((err) => {
			// Something opened up in this very moment, which settles it another time.
			if (!(err instanceof HttpError)) console.error("application not settled", job.id, String(err));
		});
	}
}

/** The same after a change, whose answer doesn't depend on it: what fails here is caught up on by the cron. */
export const settleAfterChange = (env: AppEnv): Promise<void> => settleApplications(env, true).catch((err) => console.error("applications not settled", String(err)));
