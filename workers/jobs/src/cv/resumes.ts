// The owner's resumes: selections from the profile that are kept. The general one is always there: it is sent where no
// other fits, a CV for a job starts from it, and it is the main page of the website. docs/jobs/API.md "Resumes".
import type { Agent, Caller } from "../caller";
import { add, edit, once, remove } from "../change";
import { insert } from "../db";
import { disposition, HttpError, now, type AppEnv } from "../lib";
import { getBasics, type Basics } from "../profile/basics";
import { listBullets } from "../profile/bullets";
import { listEntries } from "../profile/entries";
import { requestedId, usedId } from "../profile/ids";
import { deleted, json, plain, type Fields, type Target } from "../target";
import { list, object, requiredText, text, uuid } from "../validation";
import { cvContent } from "./content";
import { emailOf, nameFor, PREFIX, website } from "./names";
import { renderCv } from "./pdf";
import { onlyOnce, readCoursework, readHeadline, readIntroId, readSections, readSkillGroups, SECTIONS, type ChosenEntry, type Selection, type Source } from "./selection";

export interface Resume extends Selection {
	id: string;
	general: boolean;
	/** What the owner calls it. */
	name: string;
	/** Its page on the website: "/" for the general one, "" for none. */
	path: string;
	/** What its address and a second path of its page are made of, like "jh-desk"; null for the general one. */
	alias: string | null;
	/** The address it shows. */
	email: string;
	updatedAt: number;
}

export const RESUME_FIELDS = ["name", "path", "headline", "introId", "sections", "entries", "skillGroups"] as const;

/** A path is one page. */
async function freePath(env: AppEnv, id: string, path: string): Promise<void> {
	const other = path && (await env.DB.prepare("SELECT name FROM jobs_resumes WHERE path = ? AND id <> ? AND deleted_at IS NULL").bind(path, id).first<{ name: string }>());
	if (other) throw new HttpError(409, `The resume ${other.name} is the page ${path} already`);
}

export const resumeTarget: Target = {
	type: "resume",
	table: "jobs_resumes",
	fields: { name: plain("name"), path: plain("path"), headline: plain("headline"), introId: plain("intro_id"), sections: json("sections"), entries: json("entries"), skillGroups: json("skill_groups"), deleted },
	stamped: true,
	mayRestore: async (env, id, to) => {
		const row = await env.DB.prepare("SELECT path FROM jobs_resumes WHERE id = ?").bind(id).first<{ path: string }>();
		if (!to.deleted) await freePath(env, id, String(to.path ?? row?.path ?? ""));
	},
};

type Row = Record<string, string> & { general: number; intro_id: string | null; alias: string | null; updated_at: number };
const SELECT = `SELECT jobs_resumes.*, (SELECT name FROM jobs_names WHERE resume_id = jobs_resumes.id) AS alias, ${emailOf("jobs_names.resume_id = jobs_resumes.id")} AS email FROM jobs_resumes`;
const toResume = (r: Row): Resume => ({
	id: r.id,
	general: !!r.general,
	name: r.name,
	path: r.path,
	alias: r.alias,
	email: r.email,
	headline: r.headline,
	introId: r.intro_id,
	sections: JSON.parse(r.sections),
	entries: JSON.parse(r.entries),
	skillGroups: JSON.parse(r.skill_groups),
	updatedAt: r.updated_at,
});

/** The general one first. */
export const listResumes = async (env: AppEnv): Promise<Resume[]> =>
	(await env.DB.prepare(`${SELECT} WHERE deleted_at IS NULL ORDER BY general DESC, created_at, id`).all<Row>()).results.map(toResume);

export const generalResume = async (env: AppEnv): Promise<Resume> => (await listResumes(env))[0];

async function find(env: AppEnv, id: string): Promise<Resume | null> {
	const row = await env.DB.prepare(`${SELECT} WHERE id = ? AND deleted_at IS NULL`).bind(id).first<Row>();
	return row && toResume(row);
}

export async function getResume(env: AppEnv, id: string): Promise<Resume> {
	const r = await find(env, id);
	if (!r) throw new HttpError(404, "No such resume");
	return r;
}

/** Everything of the profile that may be shown to others, read without what is the owner's alone. */
const PUBLIC: Agent = { kind: "agent", id: "", name: "", rights: new Set() };
export async function publicSource(env: AppEnv): Promise<Source> {
	const [basics, entries, bullets] = await Promise.all([getBasics(env), listEntries(env, PUBLIC), listBullets(env)]);
	return { basics, entries, bullets };
}

// ---------- Changing ----------

function readPath(v: unknown): string {
	const path = text(v, "path", 100);
	if (path && !/^\/[a-z0-9]+(-[a-z0-9]+)*$/.test(path)) throw new HttpError(400, "path must be like /backend: a slash, then small letters, digits and hyphens");
	if (path.startsWith(`/${PREFIX}`)) throw new HttpError(400, `path: /${PREFIX}… are the pages of applications. Choose another`);
	return path;
}

/** What was there and is gone by now (`before` still names it) is dropped without a word, so that the rest can be saved. */
function readEntries(v: unknown, { entries, bullets }: Source, before: readonly ChosenEntry[]): ChosenEntry[] {
	const unique = onlyOnce();
	return list(v, "entries", 60, (item, what) => {
		const e = object(item, what, ["id", "title", "bullets", "coursework"]);
		const id = unique(uuid(e.id, `${what}.id`), `${what}.id`);
		const [entry, old] = [entries.find((x) => x.id === id), before.find((x) => x.id === id)];
		if (!entry && !old) throw new HttpError(400, `${what}.id: there is no entry ${id}`);
		if (entry && !entry.onCv && !old) throw new HttpError(400, `${what}.id: the entry ${id} is kept off CVs. Leave it out`);
		const [title, coursework] = [text(e.title, `${what}.title`, 200), entry && readCoursework(e.coursework, `${what}.coursework`, entry)];
		const lines = list(e.bullets ?? [], `${what}.bullets`, 30, (b, where) => {
			const bullet = bullets.find((x) => x.id === b && x.entryId === id);
			if (!bullet && !old?.bullets.includes(b as string)) throw new HttpError(400, `${where} isn't the id of a bullet of this entry`);
			if (bullet?.author === "ai") throw new HttpError(400, `${where}: the owner hasn't rewritten this bullet. A resume has only bullets with author owner`);
			return bullet ? unique(bullet.id, where) : "";
		}).filter(Boolean);
		return entry ? { id, ...(title && { title }), bullets: lines, ...(coursework && { coursework }) } : null;
	}).filter((e) => e !== null);
}

/** Only the fields that were sent. */
function read(body: Fields, source: Source, before?: Resume): Partial<Resume> {
	const basics: Basics = source.basics;
	const readers: { [F in (typeof RESUME_FIELDS)[number]]: (v: unknown) => Resume[F] } = {
		name: (v) => requiredText(v, "name", 100).replace(/\s+/g, " "),
		path: readPath,
		headline: (v) => readHeadline(v, "headline"),
		introId: (v) => readIntroId(v, "introId", basics),
		sections: (v) => readSections(v, "sections"),
		entries: (v) => readEntries(v, source, before?.entries ?? []),
		skillGroups: (v) => readSkillGroups(v, "skillGroups", basics, before?.skillGroups),
	};
	return Object.fromEntries(RESUME_FIELDS.filter((f) => body[f] !== undefined).map((f) => [f, readers[f](body[f])]));
}

export async function addResume(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<{ value: Resume; created: boolean }> {
	const id = requestedId(caller, body.id);
	const fields = { path: "", headline: "", introId: null, sections: [...SECTIONS], entries: [], skillGroups: [], ...read({ name: body.name ?? null, ...body }, await publicSource(env)) } as Omit<Resume, "id" | "general" | "alias" | "email" | "updatedAt">;
	return once(
		() => usedId(env, "jobs_resumes", id, () => find(env, id)),
		async () => {
			await freePath(env, id, fields.path);
			const at = now();
			const { introId, sections, entries, skillGroups, ...texts } = fields;
			const row = { id, ...texts, intro_id: introId, sections: JSON.stringify(sections), entries: JSON.stringify(entries), skill_groups: JSON.stringify(skillGroups), created_at: at, updated_at: at };
			await add(env, caller, resumeTarget, id, insert(env, "jobs_resumes", row), { ...fields }, { summary: `Added the resume ${fields.name}`, runId });
			await nameFor(env, "resume_id", id);
			return getResume(env, id);
		},
	);
}

export async function updateResume(env: AppEnv, caller: Caller, id: string, body: Fields, runId: string | null): Promise<Resume> {
	const from = await getResume(env, id);
	if (from.general && body.path !== undefined && body.path !== "/") throw new HttpError(409, "The general resume is always the main page of the website. Leave path out");
	const { path, ...rest } = body;
	const to = read(from.general ? rest : body, await publicSource(env), from);
	if (to.path) await freePath(env, id, to.path);
	await edit(env, caller, resumeTarget, id, { ...from }, to, { summary: `Changed the resume ${from.name}`, runId });
	return getResume(env, id);
}

export async function deleteResume(env: AppEnv, caller: Caller, id: string, runId: string | null): Promise<void> {
	const { id: _, general, alias: __, email: ___, updatedAt: ____, ...fields } = await getResume(env, id);
	if (general) throw new HttpError(409, "The general resume can't be deleted: it is the one that is always there");
	await remove(env, caller, resumeTarget, id, fields, { summary: `Deleted the resume ${fields.name}`, runId });
}

/** The resume as a file, made now: so it is what the profile says now. `save`: to be saved, not looked at. */
export async function resumeFile(env: AppEnv, id: string, save = false): Promise<Response> {
	const [resume, source, site] = await Promise.all([getResume(env, id), publicSource(env), website(env)]);
	const content = cvContent(resume, source, { email: resume.email, website: site(resume.path) }, resume.updatedAt);
	const drawn = await renderCv(content);
	if ("problem" in drawn) throw new HttpError(409, `There is no PDF of this resume: ${drawn.problem}`);
	return new Response(drawn.file, { headers: { "Content-Type": "application/pdf", "Content-Length": String(drawn.file.byteLength), "Content-Disposition": disposition(save ? "attachment" : "inline", `${[`CV ${content.name}`.trim(), ...(resume.general ? [] : [resume.name])].join(", ")}.pdf`) } });
}
