// Applications that aren't sent follow what they are made of. Whatever a change does to one, the database notes that it was
// touched (docs/jobs/DATA.md), so no way of changing something can forget it. After every change (router.ts) and every few
// minutes (cron.ts) this looks at those: a CV with nothing open gets its file and its job is ready; a ready job in which
// something opened again goes back.
import { commitChange } from "../activity";
import { SYSTEM } from "../caller";
import { FILE_FRESH, makeFile, UNFINISHED } from "../cv/file";
import { again } from "../db";
import { HttpError, NO_FILES, now, type AppEnv } from "../lib";
import { tell, tellNowAndThen } from "../push";
import { unfinished } from "./application";
import { jobRow } from "./facts";
import { jobName } from "./known";
import { apply, plan, recordMoves, type Status } from "./status";

interface Unsettled {
	id: string;
	status: Status;
	/** null: the job is neither being prepared nor ready. */
	open: number | null;
	touched: number;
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
	// What was touched meanwhile is looked at again. So is a CV whose file couldn't be made for a reason that isn't on it.
	await env.DB.prepare(`UPDATE jobs_cvs SET settled = ? WHERE job_id = ? AND (? OR ${FILE_FRESH})`).bind(job.touched, job.id, job.open).run();
	if (moved && to === "ready") await tellNowAndThen(env, "ready", `${jobName(await jobRow(env, job.id))} is ready to submit.`);
	if (problem && problem !== job.problem) await tell(env, "cv", `The CV for ${jobName(await jobRow(env, job.id))} can't be made. ${problem}.`);
}

/** `patient`: leaves out the CVs whose making was cut off, which would end this request too, and those that can't be made here. */
export async function settleApplications(env: AppEnv, patient = false): Promise<void> {
	const { results } = await env.DB.prepare(
		`SELECT jobs_cvs.job_id AS id, jobs_jobs.status, jobs_cvs.touched, jobs_cvs.pdf_problem AS problem, CASE WHEN jobs_jobs.status IN ('preparing', 'ready') THEN ${unfinished("jobs_jobs.id")} END AS open
		 FROM jobs_cvs CROSS JOIN jobs_jobs ON jobs_jobs.id = jobs_cvs.job_id WHERE jobs_cvs.settled < jobs_cvs.touched AND NOT (? AND jobs_cvs.pdf_problem IN (?, ?))`,
	).bind(patient ? 1 : 0, UNFINISHED, NO_FILES).all<Unsettled>();
	// There is nothing to settle about a job that is somewhere else. Should it come back, that touches it.
	if (results.some((job) => job.open === null)) {
		await env.DB.prepare("UPDATE jobs_cvs SET settled = touched WHERE settled < touched AND NOT EXISTS (SELECT 1 FROM jobs_jobs WHERE jobs_jobs.id = jobs_cvs.job_id AND jobs_jobs.status IN ('preparing', 'ready'))").run();
	}
	for (const job of results.filter((r) => r.open !== null)) {
		await settle(env, job).catch((err) => {
			// Something opened up in this very moment, which settles it another time.
			if (!(err instanceof HttpError)) console.error("application not settled", job.id, String(err));
		});
	}
}

/** The same after a change, whose answer doesn't depend on it: what fails here is caught up on by the cron. */
export const settleAfterChange = (env: AppEnv): Promise<void> => settleApplications(env, true).catch((err) => console.error("applications not settled", String(err)));
