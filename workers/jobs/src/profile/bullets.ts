// Bullets: the lines a CV is made of. What an agent writes is author `ai`; the owner's rewrite makes it `owner`, and
// from then on no agent touches it.
import { isOwner, type Caller, type Owner } from "../caller";
import { add, edit, editing, once, remove, removing, type About } from "../change";
import { insert, rowsFor } from "../db";
import { syncRewrites } from "../items";
import { HttpError, now, type AppEnv } from "../lib";
import { deleted, json, plain, type Fields, type Target } from "../target";
import { list, requiredText, text, texts, uuid } from "../validation";
import { entryExists, partExists } from "../visible";
import { getEntry } from "./entries";
import { entryTitle } from "./entry-data";
import { requestedId, usedId } from "./ids";
import { parentIsThere } from "./parent";
import { proofread } from "./proofread";

export interface Bullet {
	id: string;
	entryId: string;
	text: string;
	author: "ai" | "owner";
	/** The agent's text the owner rewrote. */
	draft: string | null;
	/** Material ids. */
	sources: string[];
	skills: string[];
	angle: string;
	createdAt: number;
	updatedAt: number;
}

export const bulletTarget: Target = {
	type: "bullet",
	table: "jobs_bullets",
	fields: { text: plain("text"), author: plain("author"), draft: plain("draft"), sources: json("sources"), skills: json("skills"), angle: plain("angle"), deleted },
	stamped: true,
	mayRestore: parentIsThere("jobs_bullets"),
	effects: (env, id, changed, at) => ("author" in changed || "deleted" in changed ? [syncRewrites(env, "jobs_bullets", "jobs_bullets.id = ?", [id], at)] : []),
};

interface BulletRow {
	id: string;
	entry_id: string;
	text: string;
	author: Bullet["author"];
	draft: string | null;
	sources: string;
	skills: string;
	angle: string;
	created_at: number;
	updated_at: number;
}
/** Of the sources only those that are still there. */
const COLUMNS = `id, entry_id, text, author, draft, skills, angle, created_at, updated_at,
	 (SELECT json_group_array(s.value) FROM json_each(jobs_bullets.sources) s WHERE EXISTS (SELECT 1 FROM jobs_material WHERE jobs_material.id = s.value AND ${partExists("jobs_material")})) AS sources`;

const toBullet = (r: BulletRow): Bullet => ({
	id: r.id,
	entryId: r.entry_id,
	text: r.text,
	author: r.author,
	draft: r.draft,
	sources: JSON.parse(r.sources),
	skills: JSON.parse(r.skills),
	angle: r.angle,
	createdAt: r.created_at,
	updatedAt: r.updated_at,
});

/** What history says it held. */
const fieldsOf = ({ text: words, author, draft, skills, angle }: Bullet): Fields => ({ text: words, author, draft, skills, angle });

/** All of them, or those of one entry. */
export async function listBullets(env: AppEnv, entryId?: string): Promise<Bullet[]> {
	const { results } = await env.DB.prepare(
		`SELECT ${COLUMNS} FROM jobs_bullets WHERE ${partExists("jobs_bullets")}${entryId === undefined ? "" : " AND entry_id = ?"} ORDER BY created_at, id`,
	)
		.bind(...(entryId === undefined ? [] : [entryId]))
		.all<BulletRow>();
	return results.map(toBullet);
}

async function find(env: AppEnv, id: string): Promise<Bullet | null> {
	const row = await env.DB.prepare(`SELECT ${COLUMNS} FROM jobs_bullets WHERE id = ? AND ${partExists("jobs_bullets")}`).bind(id).first<BulletRow>();
	return row && toBullet(row);
}

/** Those of these ids that are there. */
export const bulletsOf = async (env: AppEnv, ids: readonly string[]): Promise<Bullet[]> =>
	(await rowsFor<BulletRow>(env, `SELECT ${COLUMNS} FROM jobs_bullets WHERE id IN (SELECT value FROM json_each(?)) AND ${partExists("jobs_bullets")}`, ids)).map(toBullet);

export async function getBullet(env: AppEnv, id: string): Promise<Bullet> {
	const b = await find(env, id);
	if (!b) throw new HttpError(404, "No such bullet");
	return b;
}

/** The bullet, if this caller may change it: an agent only what is still an agent's text. */
async function getMine(env: AppEnv, caller: Caller, id: string): Promise<Bullet> {
	const b = await getBullet(env, id);
	if (!isOwner(caller) && b.author === "owner") throw new HttpError(403, "The owner wrote this bullet, so only the owner can change or delete it");
	return b;
}
const mineGuard = (caller: Caller) => (isOwner(caller) ? undefined : `${partExists("jobs_bullets")} AND author = 'ai'`);

const BULLET_MAX = 2000;
const readText = (v: unknown) => requiredText(v, "text", BULLET_MAX);
/** The text of an agent's draft, which `what` names in the error. */
export const readDraft = (v: unknown, what: string) => requiredText(v, what, BULLET_MAX);
export const readSkills = (v: unknown) => (v === undefined ? [] : texts(v, "skills", 40, 80));
export const readAngle = (v: unknown) => text(v, "angle", 300);

/** Another line break or space doesn't make a draft the owner's own words. */
export const sameWords = (a: string, b: string): boolean => a.split(/\s+/).join(" ").trim() === b.split(/\s+/).join(" ").trim();

/** Material that a text about this entry may rest on: the entry's own, or general. */
export async function readSources(env: AppEnv, caller: Caller, entryId: string, v: unknown, what = "sources"): Promise<string[]> {
	const ids = [...new Set(v === undefined ? [] : list(v, what, 50, uuid))];
	if (!ids.length) {
		if (isOwner(caller)) return [];
		throw new HttpError(400, `${what} is missing: name the material this bullet is based on`);
	}
	const { results } = await env.DB.prepare(
		`SELECT id FROM jobs_material WHERE id IN (SELECT value FROM json_each(?)) AND (entry_id IS NULL OR entry_id = ?) AND ${partExists("jobs_material")}`,
	)
		.bind(JSON.stringify(ids), entryId)
		.all<{ id: string }>();
	const missing = ids.find((id) => !results.some((m) => m.id === id));
	if (missing) throw new HttpError(400, `${what}: there is no material ${missing} in this entry or in the general material`);
	return ids;
}

export async function addBullet(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<{ value: Bullet; created: boolean }> {
	const id = requestedId(caller, body.id);
	const entry = await getEntry(env, caller, uuid(body.entryId, "entryId"));
	const words = readText(body.text);
	const fields = {
		text: isOwner(caller) ? await proofread(env, words, { about: entryTitle(entry.type, entry.data) }) : words,
		author: isOwner(caller) ? "owner" : "ai",
		sources: await readSources(env, caller, entry.id, body.sources),
		skills: readSkills(body.skills),
		angle: readAngle(body.angle),
	};
	return once(
		() => usedId(env, "jobs_bullets", id, () => find(env, id)),
		async () => {
			const at = now();
			const row = insert(
				env,
				"jobs_bullets",
				{ id, entry_id: entry.id, ...fields, sources: JSON.stringify(fields.sources), skills: JSON.stringify(fields.skills), created_at: at, updated_at: at },
				entryExists(),
				entry.id,
			);
			await add(env, caller, bulletTarget, id, row, fields, { summary: `Added a bullet to ${entryTitle(entry.type, entry.data)}`, runId });
			return getBullet(env, id);
		},
	);
}

/** The name of what a bullet is about. */
export async function bulletAbout(env: AppEnv, caller: Caller, b: Bullet): Promise<string> {
	const { type, data } = await getEntry(env, caller, b.entryId);
	return entryTitle(type, data);
}

export async function updateBullet(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<Bullet> {
	const b = await getMine(env, caller, id);
	const to: Fields = {};
	if (body.text !== undefined) {
		const words = readText(body.text);
		to.text = isOwner(caller) && !sameWords(b.text, words) ? await proofread(env, words, { about: await bulletAbout(env, caller, b), instead: b.text }, b.text) : words;
	}
	if (body.skills !== undefined) to.skills = readSkills(body.skills);
	if (body.angle !== undefined) to.angle = readAngle(body.angle);
	const rewrite = isOwner(caller) && b.author === "ai" && to.text !== undefined && !sameWords(b.text, String(to.text));
	if (rewrite) Object.assign(to, { author: "owner", draft: b.text });
	await edit(env, caller, bulletTarget, id, fieldsOf(b), to, rewrite ? { ...REWROTE, runId } : { summary: "Changed a bullet", runId }, mineGuard(caller));
	return getBullet(env, id);
}

const REWROTE = { summary: "Rewrote a drafted bullet", verb: "rewrite" } satisfies About;

/** What makes an agent's draft the owner's, for a batch that does more. */
export function rewriting(env: AppEnv, owner: Owner, b: Bullet, words: unknown, jobId: string | null, at: number): D1PreparedStatement[] {
	const to = readText(words);
	if (sameWords(b.text, to)) throw new HttpError(400, "This is the draft as it was. Say it in your own words");
	return editing(env, owner, bulletTarget, b.id, fieldsOf(b), { text: to, author: "owner", draft: b.text }, { ...REWROTE, jobId }, at);
}

/** What deletes a draft the owner doesn't want, for a batch that does more. */
export const dropping = (env: AppEnv, owner: Owner, b: Bullet, jobId: string | null, at: number): D1PreparedStatement[] =>
	removing(env, owner, bulletTarget, b.id, fieldsOf(b), { summary: "Dropped a drafted bullet", jobId }, at);

export async function deleteBullet(env: AppEnv, caller: Caller, id: string, runId: string | null): Promise<void> {
	await remove(env, caller, bulletTarget, id, fieldsOf(await getMine(env, caller, id)), { summary: "Deleted a bullet", runId }, mineGuard(caller));
}
