// Everything the user and Coco said to each other, by voice or in writing, and what Coco did for it. It stays in the user's own object.
import { normalize } from "@coco/items";

const PAGE = 50;
const MAX_FOUND = 8;
const MAX_EXCERPTS = 3;
const EXCERPT_CHARS = 300;
const TITLE_CHARS = 80;

export interface Conversation {
	id: string;
	/** Written by the text model (src/notes.ts); until then the user's first words. */
	title: string;
	/** What it was about; empty until it is written. */
	summary: string;
	updatedAt: number;
}
export type Turn = { role: "user" | "assistant"; text: string };
export type Message = Turn & { at: number };
/** Something Coco did: a tool it used, or a decision about what it heard. */
export interface Step {
	id: string;
	at: number;
	/** How long it took; null while it isn't done, or if the server ended before it was. */
	ms: number | null;
	name: string;
	/** What was asked for, as JSON. */
	input: string;
	ok: boolean;
	output: string;
	/** Whether there is a picture of the screen from right after it. */
	picture: boolean;
}
export type Found = Conversation & { excerpts: Turn[] };

const COLUMNS = `id, summary, updated_at AS updatedAt, coalesce(title, (SELECT substr(text, 1, ${TITLE_CHARS}) FROM messages WHERE conversation = c.id ORDER BY id LIMIT 1), '') AS title`;
/** Coco said something in it. */
const ANSWERED = "EXISTS (SELECT 1 FROM messages WHERE conversation = c.id AND role = 'assistant')";

export class History {
	constructor(private readonly sql: SqlStorage) {
		sql.exec(`
			CREATE TABLE IF NOT EXISTS conversations (id TEXT PRIMARY KEY, title TEXT, summary TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL, noted_at INTEGER NOT NULL DEFAULT 0);
			CREATE INDEX IF NOT EXISTS conversations_by_time ON conversations (updated_at);
			CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation TEXT NOT NULL, role TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL);
			CREATE INDEX IF NOT EXISTS messages_by_conversation ON messages (conversation, id);
			CREATE TABLE IF NOT EXISTS steps (id TEXT PRIMARY KEY, conversation TEXT NOT NULL, at INTEGER NOT NULL, ms INTEGER, name TEXT NOT NULL, input TEXT NOT NULL, ok INTEGER NOT NULL DEFAULT 0, output TEXT NOT NULL DEFAULT '');
			CREATE INDEX IF NOT EXISTS steps_by_conversation ON steps (conversation, at);
			CREATE TABLE IF NOT EXISTS pictures (step TEXT PRIMARY KEY, jpeg BLOB NOT NULL);
			CREATE VIRTUAL TABLE IF NOT EXISTS words USING fts5(text, tokenize = 'unicode61 remove_diacritics 2');
		`);
	}

	/** Keeps what was said, since `at`, and gives its number. Only the user begins a conversation: what Coco says into none isn't kept. */
	add(conversation: string, role: Turn["role"], text: string, at = Date.now()): number | undefined {
		const now = Date.now();
		if (role === "user") this.sql.exec("INSERT INTO conversations (id, updated_at) VALUES (?, ?) ON CONFLICT DO NOTHING", conversation, now);
		else if (!this.has(conversation)) return undefined;
		const { id } = this.sql.exec<{ id: number }>("INSERT INTO messages (conversation, role, text, at) VALUES (?, ?, ?, ?) RETURNING id", conversation, role, text, at).one();
		this.sql.exec("INSERT INTO words (rowid, text) VALUES (?, ?)", id, normalize(text));
		// Always later than what was noted, also within the same millisecond.
		this.sql.exec("UPDATE conversations SET updated_at = max(?, noted_at + 1) WHERE id = ?", now, conversation);
		return id;
	}

	/** Takes back a question that got no answer, and the conversation if it was all of it. */
	takeBack(conversation: string, message: number): void {
		this.sql.exec("DELETE FROM words WHERE rowid = ?", message);
		this.sql.exec("DELETE FROM messages WHERE id = ?", message);
		this.sql.exec("DELETE FROM conversations WHERE id = ? AND NOT EXISTS (SELECT 1 FROM messages WHERE conversation = conversations.id)", conversation);
	}

	delete(conversation: string): void {
		this.sql.exec("DELETE FROM words WHERE rowid IN (SELECT id FROM messages WHERE conversation = ?)", conversation);
		this.sql.exec("DELETE FROM messages WHERE conversation = ?", conversation);
		this.sql.exec("DELETE FROM pictures WHERE step IN (SELECT id FROM steps WHERE conversation = ?)", conversation);
		this.sql.exec("DELETE FROM steps WHERE conversation = ?", conversation);
		this.sql.exec("DELETE FROM conversations WHERE id = ?", conversation);
	}

	has(conversation: string): boolean {
		return this.get(conversation) !== undefined;
	}

	get(conversation: string): Conversation | undefined {
		return this.#conversations("WHERE id = ?", conversation)[0];
	}

	messages(conversation: string): Message[] {
		return this.sql.exec<Message>("SELECT role, text, at FROM messages WHERE conversation = ? ORDER BY id", conversation).toArray();
	}

	/** Keeps that something is being done, and gives what to call with what came of it. */
	begin(conversation: string, id: string, name: string, input: object): (ok: boolean, output: string) => void {
		const at = Date.now();
		this.sql.exec("INSERT INTO steps (id, conversation, at, name, input) VALUES (?, ?, ?, ?, ?)", id, conversation, at, name, JSON.stringify(input));
		return (ok, output) => void this.sql.exec("UPDATE steps SET ok = ?, output = ?, ms = ? WHERE id = ?", ok ? 1 : 0, output, Date.now() - at, id);
	}

	/** Keeps the picture of the screen after a step. The first one counts. */
	addPicture(step: string, jpeg: ArrayBuffer): void {
		this.sql.exec("INSERT INTO pictures (step, jpeg) SELECT id, ? FROM steps WHERE id = ? ON CONFLICT DO NOTHING", jpeg, step);
	}

	picture(step: string): ArrayBuffer | undefined {
		return this.sql.exec<{ jpeg: ArrayBuffer }>("SELECT jpeg FROM pictures WHERE step = ?", step).toArray()[0]?.jpeg;
	}

	steps(conversation: string): Step[] {
		return this.sql
			.exec<Record<string, SqlStorageValue>>("SELECT id, at, ms, name, input, ok, output, EXISTS (SELECT 1 FROM pictures WHERE step = steps.id) AS picture FROM steps WHERE conversation = ? ORDER BY at, rowid", conversation)
			.toArray()
			.map((s) => ({ ...(s as unknown as Step), ok: s.ok === 1, picture: s.picture === 1 }));
	}

	/** The latest first, a page at a time: `before` is the time of the last one of the page before. */
	list(before = Number.MAX_SAFE_INTEGER): Conversation[] {
		return this.#conversations("WHERE updated_at < ? ORDER BY updated_at DESC LIMIT ?", before, PAGE);
	}

	/** The latest in which something was talked about, and not only commands given. */
	talks(limit: number, except: string): Conversation[] {
		return this.#conversations(`WHERE id <> ? AND ${ANSWERED} ORDER BY updated_at DESC LIMIT ?`, except, limit);
	}

	/** Conversations with any of the `words` (the best first), or simply the latest, within a time and without the running one. */
	find({ words = "", from = 0, to = Number.MAX_SAFE_INTEGER, except = "" }: { words?: string; from?: number; to?: number; except?: string }): Found[] {
		const terms = normalize(words).match(/[\p{L}\p{N}]+/gu) ?? [];
		if (!terms.length) return this.#conversations("WHERE updated_at >= ? AND updated_at < ? AND id <> ? ORDER BY updated_at DESC LIMIT ?", from, to, except, MAX_FOUND).map((c) => ({ ...c, excerpts: [] }));
		const hits = this.sql.exec<Turn & { conversation: string }>(
			"SELECT m.conversation, m.role, m.text FROM words JOIN messages m ON m.id = words.rowid WHERE words MATCH ? AND m.at >= ? AND m.at < ? AND m.conversation <> ? ORDER BY bm25(words) LIMIT 100",
			terms.map((t) => `"${t}"*`).join(" OR "), from, to, except,
		);
		const found = new Map<string, Turn[]>();
		for (const { conversation, role, text } of hits) {
			const excerpts = found.get(conversation) ?? [];
			if (!excerpts.length && found.size === MAX_FOUND) continue;
			if (excerpts.length < MAX_EXCERPTS) excerpts.push({ role, text: around(text, terms) });
			found.set(conversation, excerpts);
		}
		return [...found].map(([id, excerpts]) => ({ ...this.get(id)!, excerpts }));
	}

	/** Talks that went on since their title and summary were written. */
	unnoted(limit: number): Conversation[] {
		return this.#conversations(`WHERE noted_at < updated_at AND ${ANSWERED} ORDER BY updated_at DESC LIMIT ?`, limit);
	}

	/** Keeps what `of`, as it was then, was about. The first title stays, so that the user finds it again. */
	note(of: Conversation, title: string, summary: string): void {
		this.sql.exec("UPDATE conversations SET title = coalesce(title, ?), summary = ?, noted_at = ? WHERE id = ?", title.slice(0, TITLE_CHARS) || null, summary, of.updatedAt, of.id);
	}

	#conversations(which: string, ...values: (string | number)[]): Conversation[] {
		return this.sql.exec<Conversation & Record<string, SqlStorageValue>>(`SELECT ${COLUMNS} FROM conversations c ${which}`, ...values).toArray();
	}
}

/** The part of a long text where the first of the `terms` is. */
function around(text: string, terms: string[]): string {
	if (text.length <= EXCERPT_CHARS) return text;
	const folded = normalize(text);
	const at = Math.min(...terms.map((t) => folded.indexOf(t)).filter((i) => i >= 0), text.length);
	const start = Math.max(0, Math.min(at, text.length) - EXCERPT_CHARS / 2);
	return `${start ? "…" : ""}${text.slice(start, start + EXCERPT_CHARS)}${start + EXCERPT_CHARS < text.length ? "…" : ""}`;
}
