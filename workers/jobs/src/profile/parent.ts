import { HttpError, type AppEnv } from "../lib";
import type { Fields } from "../target";

/**
 * For undoing a change of something that belongs to an entry: refuses when the entry it would (still) be in is deleted,
 * because it would come back where nobody finds it.
 */
export const parentIsThere =
	(table: "jobs_material" | "jobs_bullets" | "jobs_documents") =>
	async (env: AppEnv, id: string, to: Fields): Promise<void> => {
		if (to.deleted === true) return;
		const entryId = "entryId" in to ? to.entryId : (await env.DB.prepare(`SELECT entry_id FROM ${table} WHERE id = ?`).bind(id).first<string | null>("entry_id"));
		if (entryId && !(await env.DB.prepare("SELECT 1 FROM jobs_entries WHERE id = ? AND deleted_at IS NULL").bind(entryId).first())) {
			throw new HttpError(409, "The entry this belongs to is deleted. Bring the entry back first");
		}
	};
