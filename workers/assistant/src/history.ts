// Everything the user and Coco said to each other, by voice or in writing. It stays in the user's own object.
import { normalize } from "@coco/items";
import type { Turn } from "./simple";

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
export type Message = Turn & { at: number };
export type Found = Conversation & { excerpts: Turn[] };

const COLUMNS = `id, summary, updated_at AS updatedAt, coalesce(title, (SELECT substr(text, 1, ${TITLE_CHARS}) FROM messages WHERE conversation = c.id ORDER BY id LIMIT 1), '') AS title`;

export class History {
	constructor(private readonly sql: SqlStorage) {
		sql.exec(`
			CREATE TABLE IF NOT EXISTS conversations (id TEXT PRIMARY KEY, title TEXT, summary TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL, noted_at INTEGER NOT NULL DEFAULT 0);
			CREATE INDEX IF NOT EXISTS conversations_by_time ON conversations (updated_at);
			CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, conversation TEXT NOT NULL, role TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL);
			CREATE INDEX IF NOT EXISTS messages_by_conversation ON messages (conversation, id);
			CREATE VIRTUAL TABLE IF NOT EXISTS words USING fts5(text, tokenize = 'unicode61 remove_diacritics 2');
		`);
	}

	/** Keeps what was said and gives its number. Only the user begins a conversation: what Coco says into none isn't kept. */
	add(conversation: string, role: Turn["role"], text: string): number | undefined {
		const now = Date.now();
		if (role === "user") this.sql.exec("INSERT INTO conversations (id, updated_at) VALUES (?, ?) ON CONFLICT DO NOTHING", conversation, now);
		else if (!this.has(conversation)) return undefined;
		const { id } = this.sql.exec<{ id: number }>("INSERT INTO messages (conversation, role, text, at) VALUES (?, ?, ?, ?) RETURNING id", conversation, role, text, now).one();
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

	/** The latest first, a page at a time: `before` is the time of the last one of the page before. */
	list(before = Number.MAX_SAFE_INTEGER, limit = PAGE): Conversation[] {
		return this.#conversations("WHERE updated_at < ? ORDER BY updated_at DESC LIMIT ?", before, limit);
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

	/** Conversations that went on since their title and summary were written. */
	unnoted(limit: number): Conversation[] {
		return this.#conversations("WHERE noted_at < updated_at ORDER BY updated_at DESC LIMIT ?", limit);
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
