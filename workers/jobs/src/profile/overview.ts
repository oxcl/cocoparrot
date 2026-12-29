import { isOwner, type Caller } from "../caller";
import type { AppEnv } from "../lib";
import { getBasics, type Basics } from "./basics";
import { listBullets, type Bullet } from "./bullets";
import { listEntries, type Entry } from "./entries";
import { listMaterial, type Material } from "./material";

export type Profile =
	| { basics: Basics; entries: (Entry & { counts: { material: number; bullets: number; documents: number } })[]; general: Material[] }
	| { basics: Basics; entries: (Entry & { material: Material[]; bullets: Bullet[] })[]; general: Material[] };

async function counts(env: AppEnv): Promise<(id: string) => { material: number; bullets: number; documents: number }> {
	const per = async (table: string) => {
		const { results } = await env.DB.prepare(`SELECT entry_id, COUNT(*) AS n FROM ${table} WHERE deleted_at IS NULL AND entry_id IS NOT NULL GROUP BY entry_id`).all<{ entry_id: string; n: number }>();
		return new Map(results.map((r) => [r.entry_id, r.n]));
	};
	const [material, bullets, documents] = await Promise.all([per("jobs_material"), per("jobs_bullets"), per("jobs_documents")]);
	return (id) => ({ material: material.get(id) ?? 0, bullets: bullets.get(id) ?? 0, documents: documents.get(id) ?? 0 });
}

/** The whole profile: for the owner with what each entry holds counted, for agents with all of it. */
export async function getProfile(env: AppEnv, caller: Caller): Promise<Profile> {
	const entries = await listEntries(env, caller);
	if (isOwner(caller)) {
		const [basics, general, count] = await Promise.all([getBasics(env), listMaterial(env, null), counts(env)]);
		return { basics, entries: entries.map((e) => ({ ...e, counts: count(e.id) })), general };
	}
	const [basics, material, bullets] = await Promise.all([getBasics(env), listMaterial(env), listBullets(env)]);
	return {
		basics,
		entries: entries.map((e) => ({ ...e, material: material.filter((m) => m.entryId === e.id), bullets: bullets.filter((b) => b.entryId === e.id) })),
		general: material.filter((m) => m.entryId === null),
	};
}
