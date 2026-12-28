// The file of a job's CV, in R2. It is named by what is on it, so the same CV is one file and a file never changes: a
// CV that was sent keeps the one it had. While it isn't sent, the file follows the profile (jobs/settle.ts).
import { sha256Hex } from "@coco/worker-kit";
import { NO_FILES, type AppEnv } from "../lib";
import { readPhoto } from "../profile/photo";
import { cvContent, type CvContent } from "./content";
import { emailOf, nameFor, website } from "./names";
import { LAYOUT, renderCv } from "./pdf";
import { publicSource } from "./resumes";
import { selectionOf, SELECTION_COLUMNS, type SelectionRow } from "./stored";

/** Whose changes show on a CV, by `activity.target_type`. Every change writes an activity, so the newest one says how old a file may be. */
const PRINTED = "('basics', 'language', 'entry', 'bullet', 'settings')";
const NEWEST = `(SELECT COALESCE(MAX(id), 0) FROM jobs_activity WHERE target_type IN ${PRINTED})`;

/** SQL: nothing on this row of `cvs` changed since its file (or the reason why there is none) was made. */
export const FILE_FRESH = `(COALESCE(jobs_cvs.pdf_as_of, -1) >= ${NEWEST})`;

/** Stands there while a file is made. It stays when Cloudflare ends the worker in the middle, which nothing here can catch. */
export const UNFINISHED = "Making a PDF takes more computing time than Cloudflare's Free plan gives a server. It needs Workers Paid, which you turn on in your Cloudflare dashboard; then it is made within 10 minutes";

/** Makes the file of a CV that isn't sent, unless there is one that is up to date. Answers what keeps it from being made, or "". */
export async function makeFile(env: AppEnv, jobId: string): Promise<string> {
	const cv = await env.DB.prepare(`SELECT ${SELECTION_COLUMNS}, pdf_key, pdf_problem, updated_at, ${NEWEST} AS newest, ${FILE_FRESH} AS fresh FROM jobs_cvs WHERE job_id = ?`)
		.bind(jobId)
		.first<SelectionRow & { pdf_key: string | null; pdf_problem: string; updated_at: number; newest: number; fresh: number }>();
	if (!cv) return "There is no CV";
	if (cv.fresh) return cv.pdf_problem;
	// Without `pdf_as_of`: it is tried again, and works once the reason is gone.
	const say = (problem: string) => env.DB.prepare("UPDATE jobs_cvs SET pdf_problem = ? WHERE job_id = ? AND pdf_problem <> ?").bind(problem, jobId, problem).run();
	if (!env.FILES) {
		await say(NO_FILES);
		return NO_FILES;
	}

	// Read after `newest`: what changes meanwhile makes the file old again, never wrong.
	const [source, name, site] = await Promise.all([publicSource(env), nameFor(env, "job_id", jobId), website(env)]);
	const email = (await env.DB.prepare(`SELECT ${emailOf("jobs_names.job_id = ?")} AS email`).bind(jobId).first<string>("email"))!;
	const content = cvContent(selectionOf(cv), source, { email, website: site(`/${name}`) }, cv.updated_at);
	const key = `cvs/${await sha256Hex(JSON.stringify([LAYOUT, content]))}.pdf`;
	const save = async (set: Record<string, unknown>) => {
		await env.DB.prepare(
			`UPDATE jobs_cvs SET ${Object.keys(set).map((name) => `${name} = ?`).join(", ")}, pdf_as_of = ?
			 WHERE job_id = ? AND updated_at = ? AND entries = ? AND (SELECT submitted_at FROM jobs_jobs WHERE id = jobs_cvs.job_id) IS NULL`,
		)
			.bind(...Object.values(set), cv.newest, jobId, cv.updated_at, cv.entries)
			.run();
	};
	if (key === cv.pdf_key) {
		await save({ pdf_problem: "" });
		return "";
	}
	await say(UNFINISHED);
	try {
		return await draw(env, env.FILES, key, content, save);
	} catch (err) {
		await say("");
		throw err;
	}
}

async function draw(env: AppEnv, files: R2Bucket, key: string, content: CvContent, save: (set: Record<string, unknown>) => Promise<void>): Promise<string> {
	const drawn = await renderCv(content, content.photo ? await readPhoto(env, content.photo) : undefined);
	if ("problem" in drawn) {
		await save({ pdf_key: null, pdf_hash: null, pdf_size: null, pdf_problem: drawn.problem });
		return drawn.problem;
	}
	await files.put(key, drawn.file, { httpMetadata: { contentType: "application/pdf" } });
	await save({ pdf_key: key, pdf_hash: await sha256Hex(drawn.file), pdf_size: drawn.file.byteLength, pdf_problem: "" });
	return "";
}
