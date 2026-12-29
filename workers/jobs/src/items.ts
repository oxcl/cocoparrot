// The things on Today: what is there to do, and updates. Everything that opens or closes one goes through here; how they
// are read is in today/. An item says what it is about in its `key`, so nothing is asked twice.
import { NEW_ID } from "./db";
import type { Status } from "./jobs/status";
import type { AppEnv } from "./lib";

/** Which statuses of its job an open item makes sense in: when the job leaves them the item is cancelled. The other types don't hang on a status. */
const STAGES = {
	rewrite: ["preparing", "ready"],
	answer: ["preparing", "ready"],
	submit: ["ready"],
	message: ["submitted"],
	followup: ["submitted", "interview", "offer"],
	prepare: ["interview"],
	interview: ["interview"],
	rejected: ["rejected"],
} as const satisfies Record<string, readonly Status[]>;

export type ItemType = keyof typeof STAGES | "reply" | "confirmed" | "quiet" | "failed";
/** What only means something while an assistant works here: it waits, unseen, until there is one again. */
export const OF_ASSISTANTS: readonly ItemType[] = ["rewrite", "answer", "quiet", "failed"];
export type Section = "todo" | "update";

const list = (values: readonly string[]) => `(${values.map((v) => `'${v}'`).join(", ")})`;

/** Rows to make items of: a SELECT answering `about` (what it is about; with the type its key), `job_id`, `ref_id` and `data` (JSON). */
export interface ItemRows {
	sql: string;
	binds?: unknown[];
}

/**
 * Opens an item for every row. One that was cancelled opens again. One the owner is done with stays done, unless `again`:
 * then what it is about has happened anew.
 */
export function openItems(env: AppEnv, type: ItemType, section: Section, rows: ItemRows, at: number, again = false): D1PreparedStatement {
	return env.DB.prepare(
		`INSERT INTO jobs_items (id, key, type, section, job_id, ref_id, data, state, created_at)
		 SELECT ${NEW_ID}, ? || ':' || r.about, ?, ?, r.job_id, r.ref_id, r.data, 'open', ? FROM (${rows.sql}) AS r WHERE 1
		 ON CONFLICT (key) DO UPDATE SET state = 'open', closed_at = NULL, done_with = NULL, created_at = excluded.created_at, data = excluded.data
		 WHERE jobs_items.state = 'cancelled'${again ? " OR jobs_items.state = 'done'" : ""}`,
	).bind(type, type, section, at, ...(rows.binds ?? []));
}

/** Closes the open items of these jobs (JSON list of ids) that don't fit the status the jobs have now. Submitting is what Submit asked for. */
export function closeStale(env: AppEnv, jobIds: string, at: number): D1PreparedStatement {
	const fits = Object.entries(STAGES).map(([type, statuses]) => `(jobs_items.type = '${type}' AND j.status IN ${list(statuses)})`);
	return env.DB.prepare(
		`UPDATE jobs_items SET state = CASE WHEN type = 'submit' AND (SELECT status FROM jobs_jobs WHERE id = jobs_items.job_id) = 'submitted' THEN 'done' ELSE 'cancelled' END, closed_at = ?
		 WHERE state = 'open' AND type IN ${list(Object.keys(STAGES))} AND job_id IN (SELECT value FROM json_each(?))
		   AND NOT EXISTS (SELECT 1 FROM jobs_jobs j WHERE j.id = jobs_items.job_id AND (${fits.join(" OR ")}))`,
	).bind(at, jobIds);
}

/** Takes the reminders to follow up on these jobs (JSON list of ids) off Today: their day changed, or an answer came. */
export const closeFollowUps = (env: AppEnv, jobIds: string, at: number): D1PreparedStatement =>
	env.DB.prepare("UPDATE jobs_items SET state = 'cancelled', closed_at = ? WHERE state = 'open' AND type = 'followup' AND job_id IN (SELECT value FROM json_each(?))").bind(at, jobIds);

/** Takes back the "failed" updates about work that isn't failed any more: it was started again, or nobody needs it now. */
export const closeFailed = (env: AppEnv, at: number): D1PreparedStatement =>
	env.DB.prepare("UPDATE jobs_items SET state = 'cancelled', closed_at = ? WHERE state = 'open' AND type = 'failed' AND NOT EXISTS (SELECT 1 FROM jobs_work WHERE jobs_work.id = jobs_items.ref_id AND jobs_work.status = 'failed')").bind(at);

/** SQL: what a Rewrite item should be, by what it is about. Gone when the text isn't used, done when it is the owner's. */
const REWRITE = {
	jobs_bullets: `CASE WHEN jobs_bullets.deleted_at IS NOT NULL
		OR NOT EXISTS (SELECT 1 FROM jobs_entries e WHERE e.id = jobs_bullets.entry_id AND e.deleted_at IS NULL AND e.on_cv = 1)
		OR NOT EXISTS (SELECT 1 FROM jobs_cvs, json_each(jobs_cvs.entries) s, json_each(s.value, '$.bullets') b WHERE jobs_cvs.job_id = jobs_items.job_id AND b.value = jobs_bullets.id) THEN 'cancelled'
		WHEN jobs_bullets.author = 'owner' THEN 'done' ELSE 'open' END`,
	jobs_answers: "CASE WHEN jobs_answers.deleted_at IS NOT NULL THEN 'cancelled' WHEN jobs_answers.author = 'owner' THEN 'done' ELSE 'open' END",
};

/**
 * Rewrite items follow the texts they are about (`which` is SQL about the text and its item): closed once a text is the
 * owner's, gone with it, open again when an undo makes it a draft again, as long as its job hasn't been sent.
 */
export function syncRewrites(env: AppEnv, table: keyof typeof REWRITE, which: string, binds: unknown[], at: number): D1PreparedStatement {
	return env.DB.prepare(
		`UPDATE jobs_items SET state = r.state, closed_at = CASE r.state WHEN 'open' THEN NULL ELSE ? END, done_with = CASE r.state WHEN 'open' THEN NULL ELSE done_with END
		 FROM (SELECT jobs_items.id AS item, ${REWRITE[table]} AS state FROM jobs_items JOIN ${table} ON ${table}.id = jobs_items.ref_id WHERE jobs_items.type = 'rewrite' AND ${which}) AS r
		 WHERE jobs_items.id = r.item AND jobs_items.state <> r.state AND (r.state <> 'open' OR EXISTS (SELECT 1 FROM jobs_jobs WHERE jobs_jobs.id = jobs_items.job_id AND jobs_jobs.status IN ${list(STAGES.rewrite)}))`,
	).bind(at, ...binds);
}

/** A question the owner answered is asked again when the material the answer became is gone, and settled again when it is back. */
export function syncAnswered(env: AppEnv, materialId: string, there: boolean, at: number): D1PreparedStatement {
	return env.DB.prepare(
		`UPDATE jobs_items SET state = ?1, closed_at = ?2, done_with = NULL
		 WHERE type = 'answer' AND ref_id = ?3 AND state = ?4 AND EXISTS (SELECT 1 FROM jobs_jobs WHERE jobs_jobs.id = jobs_items.job_id AND jobs_jobs.status IN ${list(STAGES.answer)})`,
	).bind(...(there ? ["done", at, materialId, "open"] : ["open", null, materialId, "done"]));
}
