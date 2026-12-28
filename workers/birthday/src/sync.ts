// A phone's copy and the server's, brought together (docs/birthday/API.md, "Sync"). The lists are short, so there is no
// cursor: the phone says what it changed and gets everything there is.
import { HttpError } from "@coco/worker-kit";
import { now, type AppEnv } from "./lib";
import { insertEvents, insertPerson, listPeople, parsePerson, type Person, type PersonInput, MAX_EVENTS, MAX_PRESENTS } from "./people";
import { tellCalendar } from "./reminders";
import { getSettings, updateSettings, type Settings } from "./settings";

export const MAX_CHANGES = 100;

interface Change {
	id: string;
	updatedAt: number;
	/** The phone had this person from here before. Is there none now, someone deleted them: they stay deleted. */
	known: boolean;
	/** Null: deleted on the phone, which says `deleted: true`. */
	person: PersonInput | null;
}

const ID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

function parseChanges(raw: unknown): Change[] {
	if (!Array.isArray(raw) || raw.length > MAX_CHANGES) throw new HttpError(400, `changes must list at most ${MAX_CHANGES} people`);
	const seen = new Set<string>();
	return raw.map((v) => {
		const c = (v ?? {}) as Record<string, unknown>;
		if (typeof c.id !== "string" || !ID.test(c.id) || seen.has(c.id)) throw new HttpError(400, "Every change needs an id of its own, a UUID");
		seen.add(c.id);
		if (!Number.isSafeInteger(c.updatedAt) || (c.updatedAt as number) <= 0) throw new HttpError(400, "updatedAt must be a time in milliseconds");
		if (typeof c.known !== "boolean") throw new HttpError(400, "known must be true or false");
		if (typeof c.deleted !== "boolean") throw new HttpError(400, "deleted must be true or false");
		// A phone whose clock is ahead doesn't win for good.
		return { id: c.id, updatedAt: Math.min(c.updatedAt as number, now()), known: c.known, person: c.deleted ? null : parsePerson(c.person) };
	});
}

const dateKey = (e: PersonInput["events"][number]) => `${e.kind}|${e.label}|${e.calendar}|${e.month}-${e.day}`;

/** The same human being, added on two phones: the same contact, or the same name with a date in common. */
export function same(a: PersonInput, b: PersonInput): boolean {
	if (a.contactKey && a.contactKey === b.contactKey) return true;
	const dates = new Set(a.events.map(dateKey));
	return a.name.toLowerCase() === b.name.toLowerCase() && b.events.some((e) => dates.has(dateKey(e)));
}

/** `kept` with what only `other` knows: nothing either of them says is lost. */
export function merge(kept: PersonInput, other: PersonInput): PersonInput {
	const dates = new Set(kept.events.map(dateKey));
	const notes = other.notes.trim() && !kept.notes.includes(other.notes.trim()) ? `${kept.notes}\n${other.notes.trim()}`.trim().slice(0, 2000) : kept.notes;
	return {
		name: kept.name,
		starred: kept.starred || other.starred,
		contactKey: kept.contactKey ?? other.contactKey,
		notes,
		presents: [...new Set([...kept.presents, ...other.presents])].slice(0, MAX_PRESENTS),
		events: [
			...kept.events.map((e) => ({ ...e, year: e.year ?? other.events.find((o) => dateKey(o) === dateKey(e))?.year ?? null })),
			...other.events.filter((e) => !dates.has(dateKey(e))),
		].slice(0, MAX_EVENTS),
	};
}

export async function sync(env: AppEnv, userId: number, raw: Record<string, unknown>): Promise<{ people: Person[]; settings: Settings }> {
	const changes = parseChanges(raw.changes);
	const people = new Map<string, PersonInput & { updatedAt: number }>((await listPeople(env, userId)).map((p) => [p.id, p]));
	/** What is written in the end: null for someone deleted. */
	const written = new Map<string, { person: PersonInput; at: number } | null>();
	const before = new Set(people.keys());
	const put = (id: string, person: PersonInput, at: number) => {
		// One phone contact is one person: whoever has it keeps it.
		const taken = person.contactKey && [...people].some(([other, p]) => other !== id && p.contactKey === person.contactKey);
		const next = taken ? { ...person, contactKey: null } : person;
		people.set(id, { ...next, updatedAt: at });
		written.set(id, { person: next, at });
	};
	for (const c of changes) {
		const here = people.get(c.id);
		if (here) {
			if (c.updatedAt < here.updatedAt) continue;
			if (c.person) put(c.id, c.person, c.updatedAt);
			else {
				people.delete(c.id);
				written.set(c.id, null);
			}
		} else if (c.person && !c.known) {
			const twin = [...people].find(([, p]) => same(p, c.person!));
			if (twin) put(twin[0], merge(twin[1], c.person), now());
			else put(c.id, c.person, c.updatedAt);
		}
	}
	if (written.size) {
		const statements: D1PreparedStatement[] = [];
		// All that changes goes first, so that a contact can move from one person to another.
		const gone = JSON.stringify([...written.keys()].filter((id) => before.has(id)));
		const created = await env.DB.prepare("SELECT id, created_at FROM birthday_people WHERE user_id = ? AND id IN (SELECT value FROM json_each(?))").bind(userId, gone).all<{ id: string; created_at: number }>();
		const createdAt = new Map(created.results.map((r) => [r.id, r.created_at]));
		statements.push(
			env.DB.prepare("DELETE FROM birthday_events WHERE user_id = ? AND person_id IN (SELECT value FROM json_each(?))").bind(userId, gone),
			env.DB.prepare("DELETE FROM birthday_people WHERE user_id = ? AND id IN (SELECT value FROM json_each(?))").bind(userId, gone),
		);
		for (const [id, w] of written) if (w) statements.push(insertPerson(env, userId, id, w.person, w.at, createdAt.get(id)), ...insertEvents(env, userId, id, w.person.events));
		await env.DB.batch(statements);
		tellCalendar(env, userId);
	}
	const settings = raw.settings === undefined ? await getSettings(env, userId) : await updateSettings(env, userId, raw.settings);
	return { people: await listPeople(env, userId), settings };
}
