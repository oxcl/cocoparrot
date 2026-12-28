// Messages to people at a company: an agent drafts them (work/message.ts), the owner says them in their own words and
// sends them. A message belongs to its item on Today and has its id. docs/jobs/API.md "Messages".
import type { Owner } from "../caller";
import { editing } from "../change";
import { NEW_ID, rowsFor } from "../db";
import type { AppEnv } from "../lib";
import { plain, type Target } from "../target";
import { OPEN } from "../work/lifecycle";

/** What the owner may write at most. A draft is much shorter (work/message.ts). */
export const MESSAGE_MAX = 5000;

export interface Message {
	draft: string;
	/** Ids of the material the draft uses. */
	sources: string[];
	/** Where to write to them; "" while nobody knows. */
	reach: string;
	/** The owner's words. */
	text: string;
}

/** The message of each of these items, by the item's id. */
export async function getMessages(env: AppEnv, itemIds: readonly string[]): Promise<Map<string, Message>> {
	const rows = await rowsFor<Omit<Message, "sources"> & { id: string; sources: string }>(env, "SELECT id, draft, sources, reach, text FROM jobs_messages WHERE id IN (SELECT value FROM json_each(?))", itemIds);
	const written = new Map(rows.map(({ id, sources, ...m }) => [id, { ...m, sources: JSON.parse(sources) }]));
	return new Map(itemIds.map((id) => [id, written.get(id) ?? { draft: "", sources: [], reach: "", text: "" }]));
}

/** SQL: this item asks for a message that nobody has written anything for. */
export const UNDRAFTED = "jobs_items.type = 'message' AND jobs_items.state = 'open' AND NOT EXISTS (SELECT 1 FROM jobs_messages WHERE jobs_messages.id = jobs_items.id AND (draft <> '' OR text <> ''))";

/** The work of drafting follows from what is still to be drafted for the jobs `which` (SQL answering ids): there is some, or none. */
export function syncMessages(env: AppEnv, which: string, binds: unknown[], at: number): D1PreparedStatement[] {
	return [
		env.DB.prepare(`UPDATE jobs_work SET status = 'cancelled', done_at = ? WHERE kind = 'message' AND ${OPEN} AND job_id IN (${which}) AND NOT EXISTS (SELECT 1 FROM jobs_items WHERE jobs_items.job_id = jobs_work.job_id AND ${UNDRAFTED})`).bind(at, ...binds),
		env.DB.prepare(`INSERT INTO jobs_work (id, kind, job_id, status, created_at) SELECT ${NEW_ID}, 'message', jobs_jobs.id, 'waiting', ? FROM jobs_jobs WHERE jobs_jobs.id IN (${which}) AND EXISTS (SELECT 1 FROM jobs_items WHERE jobs_items.job_id = jobs_jobs.id AND ${UNDRAFTED}) ON CONFLICT DO NOTHING`).bind(at, ...binds),
	];
}

export const messageTarget: Target = {
	type: "message",
	table: "jobs_messages",
	fields: { text: plain("text") },
	stamped: true,
	// Words that are taken back may leave nothing written.
	effects: (env, id, _, at) => syncMessages(env, "SELECT job_id FROM jobs_items WHERE id = ?", [id], at),
};

/** The owner's words for the message of an item. They may be said anew until it is sent. */
export async function wording(env: AppEnv, owner: Owner, item: { id: string; job_id: string | null }, name: string, words: string, at: number): Promise<D1PreparedStatement[]> {
	const { text } = (await getMessages(env, [item.id])).get(item.id)!;
	return [
		env.DB.prepare("INSERT INTO jobs_messages (id, updated_at) VALUES (?, ?) ON CONFLICT DO NOTHING").bind(item.id, at),
		...editing(env, owner, messageTarget, item.id, { text }, { text: words }, { summary: `Wrote the message to ${name}`, jobId: item.job_id }, at),
	];
}
