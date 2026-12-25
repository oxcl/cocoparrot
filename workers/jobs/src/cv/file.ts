// The file of a job's CV, in R2. It is named by what is on it, so the same CV is one file and a file never changes: a
// CV that was sent keeps the one it had. While it isn't sent, the file follows the profile (jobs/settle.ts).
import { sha256Hex } from "@coco/worker-kit";
import type { AppEnv } from "../lib";
import { readPhoto } from "../profile/photo";
import { cvContent } from "./content";
import { emailOf, nameFor, website } from "./names";
import { LAYOUT, renderCv } from "./pdf";
import { publicSource } from "./resumes";
import { selectionOf, SELECTION_COLUMNS, type SelectionRow } from "./stored";

/** Whose changes show on a CV, by `activity.target_type`. Every change writes an activity, so the newest one says how old a file may be. */
const PRINTED = "('basics', 'language', 'entry', 'bullet', 'settings')";
const NEWEST = `(SELECT COALESCE(MAX(id), 0) FROM activity WHERE target_type IN ${PRINTED})`;

/** SQL: nothing on this row of `cvs` changed since its file (or the reason why there is none) was made. */
export const FILE_FRESH = `(COALESCE(cvs.pdf_as_of, -1) >= ${NEWEST})`;

/** Makes the file of a CV that isn't sent, unless there is one that is up to date. Answers what keeps it from being made, or "". */
export async function makeFile(env: AppEnv, jobId: string): Promise<string> {
	const cv = await env.DB.prepare(`SELECT ${SELECTION_COLUMNS}, pdf_key, pdf_problem, updated_at, ${NEWEST} AS newest, ${FILE_FRESH} AS fresh FROM cvs WHERE job_id = ?`)
		.bind(jobId)
		.first<SelectionRow & { pdf_key: string | null; pdf_problem: string; updated_at: number; newest: number; fresh: number }>();
	if (!cv) return "There is no CV";
	if (cv.fresh) return cv.pdf_problem;

	// Read after `newest`: what changes meanwhile makes the file old again, never wrong.
	const [source, name, site] = await Promise.all([publicSource(env), nameFor(env, "job_id", jobId), website(env)]);
	const email = (await env.DB.prepare(`SELECT ${emailOf("names.job_id = ?")} AS email`).bind(jobId).first<string>("email"))!;
	const content = cvContent(selectionOf(cv), source, { email, website: site(`/${name}`) }, cv.updated_at);
	const key = `cvs/${await sha256Hex(JSON.stringify([LAYOUT, content]))}.pdf`;
	const save = async (set: Record<string, unknown>) => {
		await env.DB.prepare(
			`UPDATE cvs SET ${Object.keys(set).map((name) => `${name} = ?`).join(", ")}, pdf_as_of = ?
			 WHERE job_id = ? AND updated_at = ? AND entries = ? AND (SELECT submitted_at FROM jobs WHERE id = cvs.job_id) IS NULL`,
		)
			.bind(...Object.values(set), cv.newest, jobId, cv.updated_at, cv.entries)
			.run();
	};
	if (key === cv.pdf_key) {
		await save({ pdf_problem: "" });
		return "";
	}
	const drawn = await renderCv(content, content.photo ? await readPhoto(env, content.photo) : undefined);
	if ("problem" in drawn) {
		await save({ pdf_key: null, pdf_hash: null, pdf_size: null, pdf_problem: drawn.problem });
		return drawn.problem;
	}
	await env.FILES.put(key, drawn.file, { httpMetadata: { contentType: "application/pdf" } });
	await save({ pdf_key: key, pdf_hash: await sha256Hex(drawn.file), pdf_size: drawn.file.byteLength, pdf_problem: "" });
	return "";
}
