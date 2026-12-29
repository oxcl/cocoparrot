// Name, contact, links, visa and the owner's intros: one row. The languages next to them are rows of their own.
import type { Caller } from "../caller";
import { isOwner } from "../caller";
import { edit } from "../change";
import { HttpError, newId, type AppEnv } from "../lib";
import { json, plain, type Fields, type Target } from "../target";
import { links, list, object, requiredText, text, uuid, type Link } from "../validation";
import { copyToAnswers, emailToAnswers } from "../jobs/answers";
import { listLanguages, type Language } from "./languages";

export interface Intro {
	id: string;
	label: string;
	text: string;
}

export interface Skill {
	id: string;
	name: string;
	/** The name of its picture at simpleicons.org, for the website. */
	icon?: string;
}
export interface SkillGroup {
	id: string;
	name: string;
	items: Skill[];
}

export interface Basics {
	name: string;
	email: string;
	phone: string;
	location: string;
	links: Link[];
	visa: string;
	earliestStart: string;
	intros: Intro[];
	/** What the owner can do, in the owner's order. */
	skillGroups: SkillGroup[];
	/** What the file of the photo for CVs is named by; "" while there is none (photo.ts). */
	photo: string;
	languages: Language[];
}

export const basicsTarget: Target = {
	type: "basics",
	table: "jobs_basics",
	fields: {
		name: plain("name"),
		email: plain("email"),
		phone: plain("phone"),
		location: plain("location"),
		links: json("links"),
		visa: plain("visa"),
		earliestStart: plain("earliest_start"),
		intros: json("intros"),
		skillGroups: json("skill_groups"),
		photo: plain("photo"),
	},
	stamped: false,
	effects: (env, _, changed) => [...copyToAnswers(env, changed), ...("email" in changed ? [emailToAnswers(env)] : [])],
};

function intros(v: unknown): Intro[] {
	const out = list(v, "intros", 20, (item, what) => {
		const i = object(item, what, ["id", "label", "text"]);
		return { id: i.id === undefined ? newId() : uuid(i.id, `${what}.id`), label: text(i.label, `${what}.label`, 100), text: requiredText(i.text, `${what}.text`, 3000) };
	});
	distinct(out, "intros");
	return out;
}

function distinct(items: readonly { id: string }[], what: string): void {
	if (new Set(items.map((i) => i.id)).size !== items.length) throw new HttpError(400, `Two ${what} have the same id`);
}

function icon(v: unknown, what: string): string {
	const s = text(v, what, 60);
	if (s && !/^[a-z0-9_]+$/.test(s)) throw new HttpError(400, `${what} must be a name from simpleicons.org in small letters, like nextdotjs`);
	return s;
}

function skillGroups(v: unknown): SkillGroup[] {
	const idOf = (id: unknown, what: string) => (id === undefined ? newId() : uuid(id, `${what}.id`));
	const out = list(v, "skillGroups", 30, (item, what) => {
		const g = object(item, what, ["id", "name", "items"]);
		const items = list(g.items, `${what}.items`, 60, (s, where) => {
			const skill = object(s, where, ["id", "name", "icon"]);
			const picture = icon(skill.icon, `${where}.icon`);
			return { id: idOf(skill.id, where), name: requiredText(skill.name, `${where}.name`, 80), ...(picture && { icon: picture }) };
		});
		return { id: idOf(g.id, what), name: requiredText(g.name, `${what}.name`, 80), items };
	});
	distinct(out, "groups of skills");
	distinct(out.flatMap((g) => g.items), "skills");
	return out;
}

function email(v: unknown): string {
	const s = text(v, "email", 200);
	if (s && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(s)) throw new HttpError(400, "email isn't an email address");
	return s;
}

const READ: Record<string, (v: unknown) => unknown> = {
	name: (v) => text(v, "name", 200),
	email,
	phone: (v) => text(v, "phone", 60),
	location: (v) => text(v, "location", 200),
	links: (v) => links(v, "links"),
	visa: (v) => text(v, "visa", 1000),
	earliestStart: (v) => text(v, "earliestStart", 200),
	intros,
	skillGroups,
};
export const BASICS_FIELDS = Object.keys(READ);

export async function getBasics(env: AppEnv): Promise<Basics> {
	const [row, languages] = await Promise.all([env.DB.prepare("SELECT * FROM jobs_basics WHERE id = 1").first<Record<string, string>>(), listLanguages(env)]);
	const r = row!;
	return {
		name: r.name,
		email: r.email,
		phone: r.phone,
		location: r.location,
		links: JSON.parse(r.links),
		visa: r.visa,
		earliestStart: r.earliest_start,
		intros: JSON.parse(r.intros),
		skillGroups: JSON.parse(r.skill_groups),
		photo: r.photo,
		languages,
	};
}

export async function updateBasics(env: AppEnv, caller: Caller, body: Fields, runId: string | null): Promise<Basics> {
	if (!isOwner(caller) && "intros" in body) throw new HttpError(403, "Only the owner writes intros. Leave intros out");
	const to = Object.fromEntries(Object.entries(body).map(([name, value]) => [name, READ[name](value)]));
	const from = { ...(await getBasics(env)) };
	await edit(env, caller, basicsTarget, "1", from, to, { summary: "Changed the basics", runId });
	return getBasics(env);
}
