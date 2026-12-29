// Contacts: validation, storage and what phones sync. Every query is scoped by `user_id` (the Coco Auth user id).
import { HttpError, now, type AppEnv } from "./lib";

/** A number or an address with what it is ("Mobile", "Work"). */
export interface Entry {
	value: string;
	label: string;
}

export interface ContactInput {
	name: string;
	company: string;
	notes: string;
	starred: boolean;
	phones: Entry[];
	emails: Entry[];
}

export interface Contact extends ContactInput {
	id: string;
	/** The number of its latest change, unique among the user's contacts and always growing. */
	rev: number;
	updatedAt: number;
}

/** A contact as the phones hear of it: a deleted one is only that. */
export type Change = Contact | { id: string; rev: number; deleted: true };

/** What the phone cuts its own contacts to (Card.kt), so nothing that comes from one is refused. */
export const MAX = { name: 200, company: 200, notes: 10_000, entries: 50, value: 200, label: 50 } as const;
/** Contacts in one page of changes, and in one upload. */
export const PAGE = 500;
export const MAX_UPLOAD = 100;

const bad = (message: string): never => {
	throw new HttpError(400, message);
};

const isObject = (v: unknown): v is Record<string, unknown> => !!v && typeof v === "object" && !Array.isArray(v);

function text(raw: Record<string, unknown>, field: string, max: number): string {
	const v = raw[field] ?? "";
	if (typeof v !== "string") return bad(`${field} must be text`);
	const s = v.trim();
	return s.length <= max ? s : bad(`${field} must be at most ${max} characters`);
}

function entries(raw: Record<string, unknown>, field: string): Entry[] {
	const list = raw[field] ?? [];
	if (!Array.isArray(list) || list.length > MAX.entries) return bad(`${field} must list at most ${MAX.entries}`);
	return list.map((e) => {
		if (!isObject(e)) return bad(`${field} must list objects with value and label`);
		const value = text(e, "value", MAX.value);
		return value ? { value, label: text(e, "label", MAX.label) } : bad(`Every one of ${field} needs a value`);
	});
}

/** A contact as sent by a client. Anything unexpected is a 400 saying what. */
export function parseContact(raw: unknown): ContactInput {
	if (!isObject(raw)) return bad("Expected a contact object");
	if (raw.starred !== undefined && typeof raw.starred !== "boolean") bad("starred must be true or false");
	const c = {
		name: text(raw, "name", MAX.name),
		company: text(raw, "company", MAX.company),
		notes: text(raw, "notes", MAX.notes),
		starred: raw.starred === true,
		phones: entries(raw, "phones"),
		emails: entries(raw, "emails"),
	};
	if (!titleOf(c)) bad("Give the contact a name, a number or an email address");
	return c;
}

/** What a contact is called where it has no name. */
export const titleOf = (c: ContactInput): string => c.name || c.company || c.phones[0]?.value || c.emails[0]?.value || "";

type Row = { id: string; name: string; company: string; notes: string; starred: number; phones: string; emails: string; deleted: number; rev: number; updated_at: number };
const COLUMNS = "id, name, company, notes, starred, phones, emails, deleted, rev, updated_at";

const toContact = (r: Row): Contact => ({
	id: r.id,
	name: r.name,
	company: r.company,
	notes: r.notes,
	starred: !!r.starred,
	phones: JSON.parse(r.phones) as Entry[],
	emails: JSON.parse(r.emails) as Entry[],
	rev: r.rev,
	updatedAt: r.updated_at,
});

/** Everyone, by what they are called. */
export async function listContacts(env: AppEnv, userId: number): Promise<Contact[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM dialer_contacts WHERE user_id = ? AND deleted = 0`).bind(userId).all<Row>();
	const order = new Intl.Collator("en", { sensitivity: "base", numeric: true });
	return results.map(toContact).sort((a, b) => order.compare(titleOf(a), titleOf(b)) || a.rev - b.rev);
}

export async function getContact(env: AppEnv, userId: number, id: string): Promise<Contact> {
	const row = await env.DB.prepare(`SELECT ${COLUMNS} FROM dialer_contacts WHERE user_id = ? AND id = ? AND deleted = 0`).bind(userId, id).first<Row>();
	if (!row) throw new HttpError(404, "There is no such contact");
	return toContact(row);
}

/** What changed after `since`, oldest first, a page at a time: go on from the last `rev` while there is `more`. */
export async function changesSince(env: AppEnv, userId: number, since: number): Promise<{ changes: Change[]; rev: number; more: boolean }> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM dialer_contacts WHERE user_id = ? AND rev > ? ORDER BY rev LIMIT ?`)
		.bind(userId, since, PAGE + 1)
		.all<Row>();
	const page = results.slice(0, PAGE);
	return {
		changes: page.map((r) => (r.deleted ? { id: r.id, rev: r.rev, deleted: true } : toContact(r))),
		rev: page.at(-1)?.rev ?? since,
		more: results.length > PAGE,
	};
}

/** One contact to write. `base` is the `rev` it was changed from (0: a new one); when it isn't the current one any more nothing is written. */
export interface Write {
	id: string;
	base: number;
	/** null deletes it. */
	contact: ContactInput | null;
}

/** Writes them in one transaction and gives the new `rev` of each that was written. */
async function write(env: AppEnv, userId: number, writes: Write[]): Promise<Map<string, number>> {
	if (!writes.length) return new Map();
	const rows = writes.map(({ id, base, contact: c }, i) => ({
		id,
		base,
		// Counted down from the user's new number, so that each has its own.
		back: writes.length - 1 - i,
		name: c?.name ?? "",
		company: c?.company ?? "",
		notes: c?.notes ?? "",
		starred: c?.starred ? 1 : 0,
		phones: JSON.stringify(c?.phones ?? []),
		emails: JSON.stringify(c?.emails ?? []),
		deleted: c ? 0 : 1,
	}));
	const [, written] = await env.DB.batch<{ id: string; rev: number }>([
		env.DB.prepare("INSERT INTO dialer_counters (user_id, rev) VALUES (?1, ?2) ON CONFLICT (user_id) DO UPDATE SET rev = rev + ?2").bind(userId, writes.length),
		env.DB.prepare(
			`INSERT INTO dialer_contacts (user_id, id, name, company, notes, starred, phones, emails, deleted, rev, updated_at)
			SELECT ?1, w.value ->> 'id', w.value ->> 'name', w.value ->> 'company', w.value ->> 'notes', w.value ->> 'starred', w.value ->> 'phones', w.value ->> 'emails',
				w.value ->> 'deleted', (SELECT rev FROM dialer_counters WHERE user_id = ?1) - (w.value ->> 'back'), ?3
			FROM json_each(?2) AS w
			LEFT JOIN dialer_contacts AS old ON old.user_id = ?1 AND old.id = w.value ->> 'id'
			WHERE coalesce(old.rev, 0) = w.value ->> 'base'
			ON CONFLICT (user_id, id) DO UPDATE SET name = excluded.name, company = excluded.company, notes = excluded.notes, starred = excluded.starred,
				phones = excluded.phones, emails = excluded.emails, deleted = excluded.deleted, rev = excluded.rev, updated_at = excluded.updated_at
			RETURNING id, rev`,
		).bind(userId, JSON.stringify(rows), now()),
	]);
	return new Map(written.results.map((r) => [r.id, r.rev]));
}

const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

/** What a phone changed: `{ changes: [{ id, base, …contact } | { id, base, deleted: true }] }`. */
export function parseWrites(raw: unknown): Write[] {
	if (!Array.isArray(raw) || raw.length > MAX_UPLOAD) return bad(`changes must list at most ${MAX_UPLOAD} contacts`);
	const seen = new Set<string>();
	return raw.map((r) => {
		if (!isObject(r) || typeof r.id !== "string" || !UUID.test(r.id)) return bad("Every change needs the id of its contact, a UUID");
		if (seen.has(r.id)) bad("The same contact is listed twice");
		seen.add(r.id);
		if (!Number.isSafeInteger(r.base) || (r.base as number) < 0) bad("Every change needs base, the rev it was made from (0 for a new contact)");
		return { id: r.id, base: r.base as number, contact: r.deleted === true ? null : parseContact(r) };
	});
}

/** Saves what a phone changed. `stale` are the ones that changed here too: the phone reads those first and sends them again. */
export async function upload(env: AppEnv, userId: number, writes: Write[]): Promise<{ saved: { id: string; rev: number }[]; stale: string[] }> {
	const revs = await write(env, userId, writes);
	return {
		saved: [...revs].map(([id, rev]) => ({ id, rev })),
		stale: writes.filter((w) => !revs.has(w.id)).map((w) => w.id),
	};
}

export async function createContact(env: AppEnv, userId: number, contact: ContactInput): Promise<Contact> {
	const id = crypto.randomUUID();
	await write(env, userId, [{ id, base: 0, contact }]);
	return getContact(env, userId, id);
}

/** Changes a contact from what it is now. */
export async function changeContact(env: AppEnv, userId: number, id: string, change: (now: Contact) => ContactInput): Promise<Contact> {
	const old = await getContact(env, userId, id);
	const revs = await write(env, userId, [{ id, base: old.rev, contact: change(old) }]);
	if (!revs.size) throw new HttpError(409, "The contact was changed somewhere else at the same moment. Try again.");
	return getContact(env, userId, id);
}

export async function setStarred(env: AppEnv, userId: number, ids: string[], starred: boolean): Promise<number> {
	const chosen = await these(env, userId, ids);
	return (await write(env, userId, chosen.map((c) => ({ id: c.id, base: c.rev, contact: { ...c, starred } })))).size;
}

/** Deletes them and says how many there were. */
export async function deleteContacts(env: AppEnv, userId: number, ids: string[]): Promise<number> {
	const chosen = await these(env, userId, ids);
	return (await write(env, userId, chosen.map((c) => ({ id: c.id, base: c.rev, contact: null })))).size;
}

async function these(env: AppEnv, userId: number, ids: string[]): Promise<Contact[]> {
	const { results } = await env.DB.prepare(`SELECT ${COLUMNS} FROM dialer_contacts WHERE user_id = ? AND deleted = 0 AND id IN (SELECT value FROM json_each(?))`)
		.bind(userId, JSON.stringify(ids))
		.all<Row>();
	return results.map(toContact);
}
