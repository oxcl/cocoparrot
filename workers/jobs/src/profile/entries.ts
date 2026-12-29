// Entries: the jobs, volunteering, projects, education and writing the profile is made of, with what is in them.
import { isOwner, type Caller } from "../caller";
import { add, edit, once, remove } from "../change";
import { Conflict, insert } from "../db";
import { syncRewrites } from "../items";
import { HttpError, now, type AppEnv } from "../lib";
import { deleted, member, plain, type Fields, type Target } from "../target";
import { oneOf, yesNo } from "../validation";
import { OWNER_ONLY_DATA, OWNER_WRITTEN_DATA } from "../visible";
import { listBullets, type Bullet } from "./bullets";
import { listDocuments, type Document } from "./documents";
import { ALL_DATA_FIELDS, dataFields, ENTRY_TYPES, entryTitle, readData, type EntryType } from "./entry-data";
import { requestedId, usedId } from "./ids";
import { listMaterial, type Material } from "./material";

export interface Entry {
	id: string;
	type: EntryType;
	/** Whether it may be on a CV. The owner decides that. */
	onCv: boolean;
	data: Fields;
	createdAt: number;
	updatedAt: number;
}

export interface EntryDetails extends Entry {
	material: Material[];
	bullets: Bullet[];
	documents: Document[];
}

export const entryTarget: Target = {
	type: "entry",
	table: "jobs_entries",
	fields: { onCv: plain("on_cv"), ...Object.fromEntries(ALL_DATA_FIELDS.map((name) => [name, member("data", name)])), deleted },
	stamped: true,
	// What isn't on CVs needs no rewriting.
	effects: (env, id, changed, at) => ("onCv" in changed || "deleted" in changed ? [syncRewrites(env, "jobs_bullets", "jobs_bullets.entry_id = ?", [id], at)] : []),
};

interface EntryRow {
	id: string;
	type: EntryType;
	on_cv: number;
	data: string;
	created_at: number;
	updated_at: number;
}
const COLUMNS = "id, type, on_cv, data, created_at, updated_at";

function toEntry(caller: Caller, r: EntryRow): Entry {
	const data: Fields = JSON.parse(r.data);
	if (!isOwner(caller)) for (const name of OWNER_ONLY_DATA) delete data[name];
	// No end is an answer ("until now"), not a gap.
	if (dataFields(r.type).includes("end")) data.end ??= null;
	return { id: r.id, type: r.type, onCv: !!r.on_cv, data, createdAt: r.created_at, updatedAt: r.updated_at };
}

export async function listEntries(env: AppEnv, caller: Caller): Promise<Entry[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_entries WHERE deleted_at IS NULL ORDER BY created_at, id`).all<EntryRow>();
	return results.map((r) => toEntry(caller, r));
}

const rowOf = (env: AppEnv, id: string) =>
	env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_entries WHERE id = ? AND deleted_at IS NULL`).bind(id).first<EntryRow>();

export async function getEntry(env: AppEnv, caller: Caller, id: string): Promise<Entry> {
	const row = await rowOf(env, id);
	if (!row) throw new HttpError(404, "No such entry");
	return toEntry(caller, row);
}

export async function withDetails(env: AppEnv, caller: Caller, entry: Entry): Promise<EntryDetails> {
	const [material, bullets, documents] = await Promise.all([listMaterial(env, entry.id), listBullets(env, entry.id), listDocuments(env, entry.id)]);
	return { ...entry, material, bullets, documents };
}

const KEPT_FROM_AGENTS: readonly string[] = [...OWNER_ONLY_DATA, ...OWNER_WRITTEN_DATA];

/** An agent's data without the fields that are the owner's; naming one is an error, unless it repeats what it may read in `now`. */
function readDataFrom(caller: Caller, type: EntryType, raw: unknown, now: Fields = {}): Fields {
	const data = readData(type, raw);
	const hidden = isOwner(caller) ? undefined : KEPT_FROM_AGENTS.find((name) => name in data && (data[name] !== now[name] || (OWNER_ONLY_DATA as readonly string[]).includes(name)));
	if (hidden) throw new HttpError(403, `Only the owner can set ${hidden}. Leave it out${hidden in now ? ", and it stays as it is" : ""}`);
	return data;
}

export async function addEntry(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<{ value: EntryDetails; created: boolean }> {
	const id = requestedId(caller, body.id);
	const type = oneOf(body.type, "type", ENTRY_TYPES);
	const onCv = yesNo(body.onCv, "onCv");
	const data = readDataFrom(caller, type, body.data);
	const find = async () => {
		const row = await rowOf(env, id);
		return row && withDetails(env, caller, toEntry(caller, row));
	};
	return once(
		() => usedId(env, "jobs_entries", id, find),
		async () => {
			const at = now();
			const row = insert(env, "jobs_entries", { id, type, on_cv: Number(onCv), data: JSON.stringify(data), created_at: at, updated_at: at });
			await add(env, caller, entryTarget, id, row, { onCv, ...data }, { summary: `Added ${entryTitle(type, data)} to the profile`, runId });
			return withDetails(env, caller, await getEntry(env, caller, id));
		},
	);
}

export async function updateEntry(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<EntryDetails> {
	const entry = await getEntry(env, caller, id);
	const to: Fields = {};
	if (body.onCv !== undefined) {
		if (!isOwner(caller)) throw new HttpError(403, "Only the owner decides what may be on a CV. Leave onCv out");
		to.onCv = yesNo(body.onCv, "onCv");
	}
	if (body.data !== undefined) {
		const data = readDataFrom(caller, entry.type, body.data, entry.data);
		// Every field of the type, so that one left out is cleared; except those that are only the owner's, which stay.
		for (const name of dataFields(entry.type)) if (isOwner(caller) || !KEPT_FROM_AGENTS.includes(name)) to[name] = data[name];
	}
	const about = { summary: `Changed ${entryTitle(entry.type, entry.data)}`, runId };
	await edit(env, caller, entryTarget, id, { onCv: entry.onCv, ...entry.data }, to, about);
	return withDetails(env, caller, await getEntry(env, caller, id));
}

/** SQL: the entry holds nothing that only the owner may delete. */
const NOTHING_OF_THE_OWNERS = `
	NOT EXISTS (SELECT 1 FROM jobs_material m WHERE m.entry_id = jobs_entries.id AND m.deleted_at IS NULL)
	AND NOT EXISTS (SELECT 1 FROM jobs_documents d WHERE d.entry_id = jobs_entries.id AND d.deleted_at IS NULL)
	AND NOT EXISTS (SELECT 1 FROM jobs_bullets b WHERE b.entry_id = jobs_entries.id AND b.deleted_at IS NULL AND b.author = 'owner')`;

/** Only the entry is marked; what is in it goes and comes back with it. */
export async function deleteEntry(env: AppEnv, caller: Caller, id: string, runId: string | null): Promise<void> {
	const { type, onCv, data } = await getEntry(env, caller, id);
	const guard = isOwner(caller) ? undefined : NOTHING_OF_THE_OWNERS;
	await remove(env, caller, entryTarget, id, { onCv, ...data }, { summary: `Deleted ${entryTitle(type, data)} from the profile`, runId }, guard).catch((err) => {
		if (isOwner(caller) || !(err instanceof Conflict)) throw err;
		throw new HttpError(403, "This entry holds material, documents or bullets of the owner, so only the owner can delete it");
	});
}
