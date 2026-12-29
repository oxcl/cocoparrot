// Material: what is known about an entry (or about the owner in general), piece by piece. Agents only ever add to it.
import { sha256Hex } from "@coco/worker-kit";
import { agentId, isOwner, type Agent, type Caller, type Owner } from "../caller";
import { add, adding, edit, once, remove } from "../change";
import { insert } from "../db";
import { syncAnswered } from "../items";
import { HttpError, newId, now, type AppEnv } from "../lib";
import { deleted, plain, type Fields, type Target } from "../target";
import { object, oneOf, requiredText, text, url, uuid } from "../validation";
import { startNextRound } from "../work/lifecycle";
import { entryExists, partExists } from "../visible";
import { getEntry } from "./entries";
import { entryTitle } from "./entry-data";
import { whereItBelongs } from "./filing";
import { requestedId, usedId } from "./ids";
import { parentIsThere } from "./parent";

const TEXT_MAX = 50_000;

export interface Source {
	repository?: string;
	commit?: string;
	link?: string;
}

export interface Material {
	id: string;
	/** null: general, about the owner. */
	entryId: string | null;
	text: string;
	addedBy: string;
	source: Source | null;
	createdAt: number;
	updatedAt: number;
}

export const materialTarget: Target = {
	type: "material",
	table: "jobs_material",
	fields: { text: plain("text"), entryId: plain("entry_id"), deleted },
	stamped: true,
	mayRestore: parentIsThere("jobs_material"),
	// It may be what a question of an application was answered with.
	effects: (env, id, changed, at) =>
		"deleted" in changed
			? [syncAnswered(env, id, !changed.deleted, at), ...(changed.deleted ? [] : [startNextRound(env, "SELECT job_id FROM jobs_items WHERE type = 'answer' AND ref_id = ?", [id], at)])]
			: [],
};

interface MaterialRow {
	id: string;
	entry_id: string | null;
	text: string;
	added_by: string;
	source: string | null;
	created_at: number;
	updated_at: number;
}
const COLUMNS = "id, entry_id, text, added_by, source, created_at, updated_at";

const toMaterial = (r: MaterialRow): Material => ({
	id: r.id,
	entryId: r.entry_id,
	text: r.text,
	addedBy: r.added_by,
	source: r.source ? JSON.parse(r.source) : null,
	createdAt: r.created_at,
	updatedAt: r.updated_at,
});

/** All the caller may see; of one entry, or the general material (null). */
export async function listMaterial(env: AppEnv, entryId?: string | null): Promise<Material[]> {
	const { results } = await env.DB.prepare(
		`SELECT ${COLUMNS} FROM jobs_material WHERE ${partExists("jobs_material")}${entryId === undefined ? "" : " AND entry_id IS ?"} ORDER BY created_at, id`,
	)
		.bind(...(entryId === undefined ? [] : [entryId]))
		.all<MaterialRow>();
	return results.map(toMaterial);
}

/** Those of these ids that the caller may see. */
export async function materialOf(env: AppEnv, ids: readonly string[]): Promise<Material[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_material WHERE id IN (SELECT value FROM json_each(?)) AND ${partExists("jobs_material")} ORDER BY created_at, id`)
		.bind(JSON.stringify(ids))
		.all<MaterialRow>();
	return results.map(toMaterial);
}

async function find(env: AppEnv, id: string): Promise<Material | null> {
	const row = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_material WHERE id = ? AND ${partExists("jobs_material")}`).bind(id).first<MaterialRow>();
	return row && toMaterial(row);
}

async function getMaterial(env: AppEnv, id: string): Promise<Material> {
	const m = await find(env, id);
	if (!m) throw new HttpError(404, "No such material");
	return m;
}

function readSource(v: unknown): Source | null {
	if (v === undefined || v === null) return null;
	const s = object(v, "source", ["repository", "commit", "link"]);
	const out: Source = {};
	if (text(s.repository, "source.repository", 300)) out.repository = text(s.repository, "source.repository", 300);
	if (text(s.commit, "source.commit", 100)) out.commit = text(s.commit, "source.commit", 100);
	if (s.link !== undefined && s.link !== null) out.link = url(s.link, "source.link");
	return Object.keys(out).length ? out : null;
}

/** `null` or the id of an entry the caller knows. It has to be said: general material is a decision, not a default. */
async function readEntryId(env: AppEnv, caller: Caller, v: unknown): Promise<{ entryId: string | null; where: string }> {
	if (v === undefined) throw new HttpError(400, "entryId is missing: the id of an entry, or null for general material");
	if (v === null) return { entryId: null, where: "the general material" };
	const { id, type, data } = await getEntry(env, caller, uuid(v, "entryId"));
	return { entryId: id, where: entryTitle(type, data) };
}

export async function addMaterial(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<{ value: Material; created: boolean }> {
	const id = requestedId(caller, body.id);
	const owner = isOwner(caller);
	const words = requiredText(body.text, "text", TEXT_MAX);
	if (owner && body.source) throw new HttpError(400, "source is only for agents");
	const source = readSource(body.source);
	const { entryId, where } = await readEntryId(env, caller, body.entryId);
	// An agent repeats itself: known by what it sent the first time, whatever the owner did with it since.
	const hash = await sha256Hex(JSON.stringify([entryId, words]));

	const as = (made: { id: string; at: number; source: Source | null }): Material => ({
		id: made.id,
		entryId,
		text: words,
		addedBy: caller.name,
		source: made.source,
		createdAt: made.at,
		updatedAt: made.at,
	});
	/** The first answer again, from the request and not from the row, which may say more by now than the agent may know. */
	const repeated = async (): Promise<Material | null> => {
		const row = await env.DB.prepare("SELECT id, created_at, source FROM jobs_material WHERE agent_id = ? AND hash = ?")
			.bind(agentId(caller), hash)
			.first<{ id: string; created_at: number; source: string | null }>();
		return row && as({ id: row.id, at: row.created_at, source: row.source ? JSON.parse(row.source) : null });
	};
	return once(owner ? () => usedId(env, "jobs_material", id, () => find(env, id)) : repeated, async () => {
		const at = now();
		const row = insert(
			env,
			"jobs_material",
			{
				id,
				entry_id: entryId,
				text: words,
				added_by: caller.name,
				agent_id: agentId(caller),
				source: source && JSON.stringify(source),
				hash,
				created_at: at,
				updated_at: at,
			},
			entryId === null ? "1" : entryExists(),
			...(entryId === null ? [] : [entryId]),
		);
		await add(env, caller, materialTarget, id, row, { text: words, entryId }, { summary: `Added material to ${where}`, runId });
		return as({ id, at, source });
	});
}

/** What makes the owner's answer to a question material, for a batch that does more. The question stays with it: "about 300" alone says nothing. */
export async function answering(env: AppEnv, owner: Owner, asked: { question: string; reason: string; entryId?: string }, body: Fields, jobId: string | null, at: number): Promise<{ id: string; statements: D1PreparedStatement[] }> {
	const id = newId();
	const answer = requiredText(body.text, "text", TEXT_MAX);
	const words = `${asked.question}\n\n${answer}`;
	const { entryId, where } = await readEntryId(env, owner, await whereItBelongs(env, owner, asked, answer));
	const row = insert(
		env,
		"jobs_material",
		{ id, entry_id: entryId, text: words, added_by: owner.name, hash: await sha256Hex(JSON.stringify([entryId, words])), created_at: at, updated_at: at },
		entryId === null ? "1" : entryExists(),
		...(entryId === null ? [] : [entryId]),
	);
	return { id, statements: adding(env, owner, materialTarget, id, row, { text: words, entryId }, { summary: `Answered, kept with ${where}: ${asked.question}`, jobId }, at) };
}

/** What keeps a fact that an agent was told, for a batch that does more; nothing when it is kept already. */
export async function keeping(env: AppEnv, agent: Agent, entryId: string | null, words: string, jobId: string, at: number): Promise<D1PreparedStatement[]> {
	const { where } = await readEntryId(env, agent, entryId);
	const hash = await sha256Hex(JSON.stringify([entryId, words]));
	if (await env.DB.prepare("SELECT 1 FROM jobs_material WHERE agent_id = ? AND hash = ?").bind(agent.id, hash).first()) return [];
	const id = newId();
	const row = insert(env, "jobs_material", { id, entry_id: entryId, text: words, added_by: agent.name, agent_id: agent.id, hash, created_at: at, updated_at: at }, entryId === null ? "1" : entryExists(), ...(entryId === null ? [] : [entryId]));
	return adding(env, agent, materialTarget, id, row, { text: words, entryId }, { summary: `Added material to ${where}`, jobId }, at);
}

export async function updateMaterial(env: AppEnv, caller: Caller, id: string, body: Fields): Promise<Material> {
	const { entryId, text: old } = await getMaterial(env, id);
	const to: Fields = {};
	if (body.text !== undefined) to.text = requiredText(body.text, "text", TEXT_MAX);
	let summary = "Changed material";
	if (body.entryId !== undefined) {
		const target = await readEntryId(env, caller, body.entryId);
		to.entryId = target.entryId;
		if (target.entryId !== entryId) summary = `Moved material to ${target.where}`;
	}
	await edit(env, caller, materialTarget, id, { text: old, entryId }, to, { summary });
	return getMaterial(env, id);
}

export async function deleteMaterial(env: AppEnv, caller: Caller, id: string): Promise<void> {
	const { text: words, entryId } = await getMaterial(env, id);
	await remove(env, caller, materialTarget, id, { text: words, entryId }, { summary: "Deleted material" });
}
