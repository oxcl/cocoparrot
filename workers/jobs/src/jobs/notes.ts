// Notes on a job, by the owner and the agents. Whoever works on the job reads them.
import { sha256Hex } from "@coco/worker-kit";
import { agentId, isOwner, type Caller } from "../caller";
import { add, edit, once, remove } from "../change";
import { insert } from "../db";
import { HttpError, now, type AppEnv } from "../lib";
import { requestedId, usedId } from "../profile/ids";
import { deleted, plain, type Fields, type Target } from "../target";
import { requiredText } from "../validation";
import { jobRow } from "./facts";
import { jobName } from "./known";

const TEXT_MAX = 10_000;

export interface Note {
	id: string;
	text: string;
	/** `owner` or the agent's name. */
	addedBy: string;
	createdAt: number;
	updatedAt: number;
}

export const noteTarget: Target = { type: "note", table: "notes", fields: { text: plain("text"), deleted }, stamped: true };

interface NoteRow {
	id: string;
	job_id: string;
	text: string;
	added_by: string;
	agent_id: string | null;
	created_at: number;
	updated_at: number;
}
const COLUMNS = "id, job_id, text, added_by, agent_id, created_at, updated_at";
const toNote = (r: NoteRow): Note => ({ id: r.id, text: r.text, addedBy: r.added_by, createdAt: r.created_at, updatedAt: r.updated_at });

export async function listNotes(env: AppEnv, jobId: string): Promise<Note[]> {
	return (await env.DB.prepare(`SELECT ${COLUMNS} FROM notes WHERE job_id = ? AND deleted_at IS NULL ORDER BY created_at, id`).bind(jobId).all<NoteRow>()).results.map(toNote);
}

const find = (env: AppEnv, id: string) => env.DB.prepare(`SELECT ${COLUMNS} FROM notes WHERE id = ? AND deleted_at IS NULL`).bind(id).first<NoteRow>();

/** The note, if this caller may change it: an agent only its own. */
async function getMine(env: AppEnv, caller: Caller, id: string): Promise<NoteRow> {
	const row = await find(env, id);
	if (!row) throw new HttpError(404, "No such note");
	if (!isOwner(caller) && row.agent_id !== caller.id) throw new HttpError(403, `This note is by ${row.added_by}. You can change only your own; add another note instead`);
	return row;
}

const readText = (v: unknown) => requiredText(v, "text", TEXT_MAX);

export async function addNote(env: AppEnv, caller: Caller, jobId: string, body: Fields, runId: string | null): Promise<{ value: Note; created: boolean }> {
	const id = requestedId(caller, body.id);
	const words = readText(body.text);
	const job = await jobRow(env, jobId);
	// An agent repeats itself: known by what it sent the first time, whatever became of the note since.
	const hash = await sha256Hex(words);
	const as = (noteId: string, at: number): Note => ({ id: noteId, text: words, addedBy: caller.name, createdAt: at, updatedAt: at });
	const repeated = async () => {
		const row = await env.DB.prepare("SELECT id, created_at FROM notes WHERE agent_id = ? AND job_id = ? AND hash = ?").bind(agentId(caller), jobId, hash).first<{ id: string; created_at: number }>();
		return row && as(row.id, row.created_at);
	};
	const retried = () =>
		usedId(env, "notes", id, async () => {
			const row = await find(env, id);
			return row && toNote(row);
		});
	return once(isOwner(caller) ? retried : repeated, async () => {
		const at = now();
		const row = insert(env, "notes", { id, job_id: jobId, text: words, added_by: caller.name, agent_id: agentId(caller), hash, created_at: at, updated_at: at });
		await add(env, caller, noteTarget, id, row, { text: words }, { summary: `Added a note to ${jobName(job)}`, jobId, runId });
		return as(id, at);
	});
}

export async function updateNote(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<Note> {
	const row = await getMine(env, caller, id);
	const job = await jobRow(env, row.job_id);
	await edit(env, caller, noteTarget, id, { text: row.text }, body.text === undefined ? {} : { text: readText(body.text) }, { summary: `Changed a note on ${jobName(job)}`, jobId: job.id, runId });
	return toNote((await find(env, id))!);
}

export async function deleteNote(env: AppEnv, caller: Caller, id: string, runId: string | null): Promise<void> {
	const row = await getMine(env, caller, id);
	const job = await jobRow(env, row.job_id);
	await remove(env, caller, noteTarget, id, { text: row.text }, { summary: `Deleted a note on ${jobName(job)}`, jobId: job.id, runId });
}
