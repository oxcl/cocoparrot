// People and their dates: validation and storage. Every query is scoped by `user_id` (the Coco Auth user id).
import { HttpError } from "@coco/worker-kit";
import { CALENDARS, isCalendar, validMonthDay, type Calendar } from "@coco/calendar";
import { now, type AppEnv } from "./lib";
import { tellCalendar } from "./reminders";

export const KINDS = ["birthday", "anniversary", "death", "other"] as const;
export type EventKind = (typeof KINDS)[number];

export interface PersonEvent {
	id: string;
	kind: EventKind;
	/** Only for "other" ("Passport renewal"); empty for the rest. */
	label: string;
	/** The calendar month, day and year are in; the event comes round on the same month and day of it every year. */
	calendar: Calendar;
	month: number;
	day: number;
	/** The year it began (birth year, wedding year, year of death) in `calendar`, if known. */
	year: number | null;
}

export interface Person {
	id: string;
	name: string;
	starred: boolean;
	/** Android's lookup key of the linked phone contact. */
	contactKey: string | null;
	notes: string;
	/** What the user plans to give them. */
	presents: string[];
	events: PersonEvent[];
	createdAt: number;
	updatedAt: number;
}

/** Age or years at the occurrence of `e` in `year` (of its calendar), if known. Someone who passed away has no age any more. */
export function yearsAt(p: Pick<Person, "events">, e: Omit<PersonEvent, "id">, year: number): number | null {
	if (!e.year || year <= e.year) return null;
	return e.kind === "birthday" && p.events.some((other) => other.kind === "death") ? null : year - e.year;
}

export const MAX_EVENTS = 20;
export const MAX_PRESENTS = 20;
export const MAX_PRESENT = 200;

/** The planned presents to name with a date: presents are for birthdays and anniversaries. */
export const presentsFor = (p: Pick<Person, "presents">, e: Pick<PersonEvent, "kind">): string[] => (e.kind === "birthday" || e.kind === "anniversary" ? p.presents : []);

export interface PersonInput {
	name: string;
	starred: boolean;
	contactKey: string | null;
	notes: string;
	presents: string[];
	events: Omit<PersonEvent, "id">[];
}

const bad = (message: string): never => {
	throw new HttpError(400, message);
};

const isObject = (v: unknown): v is Record<string, unknown> => !!v && typeof v === "object" && !Array.isArray(v);

export function parsePresents(raw: unknown): string[] {
	if (!Array.isArray(raw) || raw.length > MAX_PRESENTS) return bad(`presents must list at most ${MAX_PRESENTS} texts`);
	return raw.map((v) => {
		const text = typeof v === "string" ? v.replace(/\s+/g, " ").trim() : "";
		return text && text.length <= MAX_PRESENT ? text : bad(`A present needs a text of 1–${MAX_PRESENT} characters`);
	});
}

/** A person as sent by a client (create, replace, import). Anything unexpected is a 400 saying what. */
export function parsePerson(raw: unknown): PersonInput {
	if (!isObject(raw)) return bad("Expected a person object");
	const name = typeof raw.name === "string" ? raw.name.trim() : "";
	if (!name || name.length > 100) bad("name must be 1–100 characters");
	if (raw.starred !== undefined && typeof raw.starred !== "boolean") bad("starred must be true or false");
	const contactKey = raw.contactKey ?? null;
	if (contactKey !== null && (typeof contactKey !== "string" || !contactKey || contactKey.length > 512)) bad("contactKey must be a non-empty string, or null");
	const notes = raw.notes ?? "";
	if (typeof notes !== "string" || notes.length > 2000) return bad("notes must be text of at most 2000 characters");
	const presents = parsePresents(raw.presents ?? []);
	if (!Array.isArray(raw.events) || raw.events.length < 1 || raw.events.length > MAX_EVENTS) bad(`events must list 1–${MAX_EVENTS} dates`);
	const seen = new Set<string>();
	const events = (raw.events as unknown[]).map((e) => {
		if (!isObject(e)) return bad("Every event must be an object");
		const kind = e.kind as EventKind;
		if (!KINDS.includes(kind)) bad(`kind must be one of ${KINDS.join(", ")}`);
		const label: string = kind === "other" ? (typeof e.label === "string" ? e.label.trim() : "") : "";
		if (kind === "other" && (!label || label.length > 60)) bad('An event of kind "other" needs a label of 1–60 characters');
		const calendar = e.calendar ?? "gregorian";
		if (!isCalendar(calendar)) bad(`calendar must be one of ${CALENDARS.join(", ")}`);
		if (!validMonthDay(calendar as Calendar, e.month as number, e.day as number)) bad("month and day must be a real date (29 February and 30 Esfand are fine)");
		const year = e.year ?? null;
		const maxYear = calendar === "jalali" ? 3000 : 9999;
		if (year !== null && !(Number.isInteger(year) && (year as number) >= 1 && (year as number) <= maxYear)) bad(`year must be a whole number from 1 to ${maxYear}, or null`);
		const key = `${kind}|${label}|${calendar}|${e.month}-${e.day}`;
		if (seen.has(key)) bad("The same date is listed twice");
		seen.add(key);
		return { kind, label, calendar: calendar as Calendar, month: e.month as number, day: e.day as number, year: year as number | null };
	});
	return { name, starred: raw.starred === true, contactKey: contactKey as string | null, notes, presents, events };
}

type PersonRow = {
	id: string;
	name: string;
	starred: number;
	contact_key: string | null;
	notes: string;
	presents: string;
	created_at: number;
	updated_at: number;
};
type EventRow = { id: string; person_id: string; kind: EventKind; label: string; calendar: Calendar; month: number; day: number; year: number | null };

const toPerson = (r: PersonRow, events: PersonEvent[]): Person => ({
	id: r.id,
	name: r.name,
	starred: !!r.starred,
	contactKey: r.contact_key,
	notes: r.notes,
	presents: JSON.parse(r.presents) as string[],
	events,
	createdAt: r.created_at,
	updatedAt: r.updated_at,
});

const toEvent = (e: EventRow): PersonEvent => ({ id: e.id, kind: e.kind, label: e.label, calendar: e.calendar, month: e.month, day: e.day, year: e.year });

/** Everyone of a user, by name, each with their dates. */
export async function listPeople(env: AppEnv, userId: number): Promise<Person[]> {
	const [people, events] = await env.DB.batch([
		env.DB.prepare("SELECT id, name, starred, contact_key, notes, presents, created_at, updated_at FROM people WHERE user_id = ? ORDER BY name COLLATE NOCASE, id").bind(userId),
		env.DB.prepare("SELECT id, person_id, kind, label, calendar, month, day, year FROM events WHERE user_id = ? ORDER BY calendar, month, day, kind, label").bind(userId),
	]);
	const byPerson = new Map<string, PersonEvent[]>();
	for (const e of events.results as EventRow[]) byPerson.set(e.person_id, [...(byPerson.get(e.person_id) ?? []), toEvent(e)]);
	return (people.results as PersonRow[]).map((p) => toPerson(p, byPerson.get(p.id) ?? []));
}

export async function getPerson(env: AppEnv, userId: number, id: string): Promise<Person> {
	const row = await env.DB.prepare("SELECT id, name, starred, contact_key, notes, presents, created_at, updated_at FROM people WHERE id = ? AND user_id = ?")
		.bind(id, userId)
		.first<PersonRow>();
	if (!row) throw new HttpError(404, "No such person");
	const { results } = await env.DB.prepare("SELECT id, person_id, kind, label, calendar, month, day, year FROM events WHERE person_id = ? ORDER BY calendar, month, day, kind, label").bind(id).all<EventRow>();
	return toPerson(row, results.map(toEvent));
}

const insertEvents = (env: AppEnv, userId: number, personId: string, events: PersonInput["events"]) =>
	events.map((e) =>
		env.DB.prepare("INSERT INTO events (id, person_id, user_id, kind, label, calendar, month, day, year) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)").bind(
			crypto.randomUUID(),
			personId,
			userId,
			e.kind,
			e.label,
			e.calendar,
			e.month,
			e.day,
			e.year,
		),
	);

const insertPerson = (env: AppEnv, userId: number, id: string, p: PersonInput, t: number) =>
	env.DB.prepare(
		"INSERT INTO people (id, user_id, name, starred, contact_key, notes, presents, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
	).bind(id, userId, p.name, p.starred ? 1 : 0, p.contactKey, p.notes, JSON.stringify(p.presents), t, t);

/** The unique index on (user, contact) says one phone contact is one person. */
const contactTaken = (err: unknown) => {
	if (String(err).includes("UNIQUE") && String(err).includes("contact_key")) throw new HttpError(409, "That contact is already added");
	throw err;
};

export async function createPerson(env: AppEnv, userId: number, input: PersonInput): Promise<Person> {
	const id = crypto.randomUUID();
	try {
		await env.DB.batch([insertPerson(env, userId, id, input, now()), ...insertEvents(env, userId, id, input.events)]);
	} catch (err) {
		contactTaken(err);
	}
	tellCalendar(env, userId);
	return getPerson(env, userId, id);
}

/** Replaces everything about a person, their dates included. */
export async function replacePerson(env: AppEnv, userId: number, id: string, input: PersonInput): Promise<Person> {
	await getPerson(env, userId, id); // 404 before anything is touched
	try {
		await env.DB.batch([
			env.DB.prepare("UPDATE people SET name = ?, starred = ?, contact_key = ?, notes = ?, presents = ?, updated_at = ? WHERE id = ? AND user_id = ?").bind(
				input.name,
				input.starred ? 1 : 0,
				input.contactKey,
				input.notes,
				JSON.stringify(input.presents),
				now(),
				id,
				userId,
			),
			env.DB.prepare("DELETE FROM events WHERE person_id = ?").bind(id),
			...insertEvents(env, userId, id, input.events),
		]);
	} catch (err) {
		contactTaken(err);
	}
	tellCalendar(env, userId);
	return getPerson(env, userId, id);
}

/** The star alone, without touching anything else about them. Says how many of these people there are. */
export async function setStarred(env: AppEnv, userId: number, ids: string[], starred: boolean): Promise<number> {
	const { meta } = await env.DB.prepare("UPDATE people SET starred = ?, updated_at = ? WHERE user_id = ? AND id IN (SELECT value FROM json_each(?))")
		.bind(starred ? 1 : 0, now(), userId, JSON.stringify(ids))
		.run();
	tellCalendar(env, userId);
	return meta.changes;
}

/** The planned presents alone, without touching anything else about them. */
export async function setPresents(env: AppEnv, userId: number, id: string, presents: string[]): Promise<void> {
	await env.DB.prepare("UPDATE people SET presents = ?, updated_at = ? WHERE id = ? AND user_id = ?").bind(JSON.stringify(parsePresents(presents)), now(), id, userId).run();
	tellCalendar(env, userId);
}

/** Deletes them with their dates and says how many there were. */
export async function deletePeople(env: AppEnv, userId: number, ids: string[]): Promise<number> {
	const list = JSON.stringify(ids);
	const [, gone] = await env.DB.batch([
		env.DB.prepare("DELETE FROM events WHERE user_id = ? AND person_id IN (SELECT value FROM json_each(?))").bind(userId, list),
		env.DB.prepare("DELETE FROM people WHERE user_id = ? AND id IN (SELECT value FROM json_each(?))").bind(userId, list),
	]);
	if (gone.meta.changes) tellCalendar(env, userId);
	return gone.meta.changes;
}

export const MAX_IMPORT = 100;

/** Adds many people at once (the phone's contacts with a birthday). Contacts that are already added are left alone. */
export async function importPeople(env: AppEnv, userId: number, raw: unknown): Promise<{ created: number; skipped: number }> {
	if (!Array.isArray(raw) || raw.length > MAX_IMPORT) bad(`Expected a list of at most ${MAX_IMPORT} people`);
	const inputs = (raw as unknown[]).map(parsePerson);
	const { results } = await env.DB.prepare("SELECT contact_key FROM people WHERE user_id = ? AND contact_key IS NOT NULL").bind(userId).all<{ contact_key: string }>();
	const have = new Set(results.map((r) => r.contact_key));
	const t = now();
	const statements: D1PreparedStatement[] = [];
	let created = 0;
	for (const p of inputs) {
		if (p.contactKey && have.has(p.contactKey)) continue;
		if (p.contactKey) have.add(p.contactKey);
		const id = crypto.randomUUID();
		statements.push(insertPerson(env, userId, id, p, t), ...insertEvents(env, userId, id, p.events));
		created++;
	}
	if (statements.length) {
		try {
			await env.DB.batch(statements);
		} catch (err) {
			contactTaken(err);
		}
		tellCalendar(env, userId);
	}
	return { created, skipped: inputs.length - created };
}
