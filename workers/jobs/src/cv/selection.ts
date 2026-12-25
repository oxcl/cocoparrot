// What a resume or the CV of a job is made of: a selection from the profile. `chosen` is the only place that decides what
// of it may be shown: entries with `onCv`, bullets and an intro in the owner's words. docs/jobs/API.md "Resumes".
import { HttpError } from "../lib";
import type { Basics, Skill, SkillGroup } from "../profile/basics";
import type { Bullet } from "../profile/bullets";
import type { Entry } from "../profile/entries";
import type { EntryType } from "../profile/entry-data";
import type { Fields } from "../target";
import { list, object, oneOf, text, uuid } from "../validation";

export const SECTIONS = ["intro", "experience", "projects", "volunteering", "education", "writing", "skills", "languages"] as const;
export type Section = (typeof SECTIONS)[number];
export const SECTION_OF: Record<EntryType, Section> = { job: "experience", project: "projects", volunteer: "volunteering", education: "education", writing: "writing" };

export interface ChosenEntry {
	id: string;
	/** Another title than the entry has. */
	title?: string;
	/** Ids, in order. */
	bullets: string[];
	/** Of an education, by name. Left out: all there is. */
	coursework?: string[];
}
export interface ChosenSkills {
	/** The group's. */
	id: string;
	/** Another name than the group has. */
	name?: string;
	/** Ids, in order. */
	items: string[];
}
export interface Selection {
	/** What the owner calls themselves on it: "Backend Developer". */
	headline: string;
	introId: string | null;
	/** Their order. Languages are shown only when named here; what else is chosen is shown in any case. */
	sections: Section[];
	entries: ChosenEntry[];
	skillGroups: ChosenSkills[];
	/** Only on the CV of an application: with the owner's photo. */
	photo?: boolean;
}

export interface Source {
	basics: Basics;
	entries: readonly Entry[];
	bullets: readonly Bullet[];
}

/** A selection with the things themselves in place of their ids. What is gone by now is left out. */
export interface Chosen {
	headline: string;
	intro: string;
	/** Only those with something in them. */
	sections: Section[];
	entries: (Pick<Entry, "id" | "type" | "data"> & { bullets: Bullet[] })[];
	skillGroups: SkillGroup[];
}

export function chosen(s: Selection, { basics, entries, bullets }: Source): Chosen {
	const intro = basics.intros.find((i) => i.id === s.introId)?.text ?? "";
	const shown = s.entries.flatMap(({ id, title, bullets: ids, coursework }) => {
		const e = entries.find((x) => x.id === id && x.onCv);
		if (!e) return [];
		const data: Fields = { ...e.data, ...(title && (e.type === "education" ? { degree: title, field: undefined } : { title })) };
		if (coursework && Array.isArray(data.coursework)) data.coursework = data.coursework.filter((c: string) => coursework.includes(c));
		return [{ id, type: e.type, data, bullets: ids.flatMap((b) => bullets.find((x) => x.id === b && x.entryId === id && x.author === "owner") ?? []) }];
	});
	const skillGroups = skillsOf(s.skillGroups, basics.skillGroups);
	const filled = new Set<Section>([...(intro ? ["intro" as const] : []), ...shown.map((e) => SECTION_OF[e.type]), ...(skillGroups.length ? ["skills" as const] : [])]);
	const forgotten = [...filled].filter((name) => !s.sections.includes(name));
	const order = [...forgotten.filter((n) => n === "intro"), ...s.sections, ...forgotten.filter((n) => n !== "intro")];
	return { headline: s.headline, intro, sections: order.filter((name) => filled.has(name) || (name === "languages" && basics.languages.length > 0)), entries: shown, skillGroups };
}

export const skillsOf = (picked: readonly ChosenSkills[], all: readonly SkillGroup[]): SkillGroup[] =>
	picked.flatMap(({ id, name, items }) => {
		const group = all.find((g) => g.id === id);
		const skills = items.flatMap((i): Skill[] => group?.items.filter((x) => x.id === i) ?? []);
		return group && skills.length ? [{ id, name: name || group.name, items: skills }] : [];
	});

// ---------- Reading what was sent ----------

export const readHeadline = (v: unknown, what: string): string => text(v, what, 120).replace(/\s+/g, " ");

export function readIntroId(v: unknown, what: string, { intros }: Basics): string | null {
	if (v === undefined || v === null) return null;
	const id = uuid(v, what);
	if (!intros.some((i) => i.id === id)) throw new HttpError(400, `${what} isn't one of basics.intros`);
	return id;
}

export const readSections = (v: unknown, what: string): Section[] => [...new Set(list(v, what, SECTIONS.length, (s, w) => oneOf(s, w, SECTIONS)))];

/** Refuses a second use of an id. */
export function onlyOnce(): (id: string, what: string) => string {
	const used = new Set<string>();
	return (id, what) => {
		if (used.has(id)) throw new HttpError(400, `${what} is on it already. Name each only once`);
		used.add(id);
		return id;
	};
}

export function readCoursework(v: unknown, what: string, entry: Entry): string[] | undefined {
	if (v === undefined || v === null) return undefined;
	const has = (entry.data.coursework ?? []) as string[];
	return list(v, what, 60, (c, w) => {
		if (!has.includes(c as string)) throw new HttpError(400, `${w} isn't in the coursework of this entry`);
		return c as string;
	});
}

/** `before`: what it named so far. What of that is gone by now is dropped without a word, so that the rest can be saved. */
export function readSkillGroups(v: unknown, what: string, { skillGroups }: Basics, before: readonly ChosenSkills[] = []): ChosenSkills[] {
	const once = onlyOnce();
	return list(v, what, 30, (item, w) => {
		const g = object(item, w, ["id", "name", "items"]);
		const id = once(uuid(g.id, `${w}.id`), `${w}.id`);
		const group = skillGroups.find((x) => x.id === id);
		const old = before.find((x) => x.id === id);
		if (!group && !old) throw new HttpError(400, `${w}.id: there is no group of skills ${id}`);
		const name = text(g.name, `${w}.name`, 80);
		const items = list(g.items, `${w}.items`, 60, (s, where) => {
			if (!group?.items.some((x) => x.id === s) && !old?.items.includes(s as string)) throw new HttpError(400, `${where} isn't the id of a skill of this group`);
			return once(s as string, where);
		}).filter((s) => group?.items.some((x) => x.id === s));
		return { id, ...(name && { name }), items };
	}).filter((g) => g.items.length);
}
