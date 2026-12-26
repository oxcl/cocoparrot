import { DurableObject } from "cloudflare:workers";
import { ChatGpt } from "./chatgpt";
import { OpenAiError, type AppEnv } from "./lib";

/** A sentence the user kept, with what Coco should do about it (`Decision.does`). */
export interface Sample {
	id: string;
	at: number;
	should: string;
	/** What it says, to recognise it by. */
	text: string;
}

const MAX_SAMPLES = 500;

/** What the lab keeps of one user. */
export class Lab extends DurableObject<AppEnv> {
	readonly #chatgpt = new ChatGpt(this.ctx.storage);
	readonly #sql = this.ctx.storage.sql;

	constructor(ctx: DurableObjectState, env: AppEnv) {
		super(ctx, env);
		this.#sql.exec("CREATE TABLE IF NOT EXISTS samples (id TEXT PRIMARY KEY, at INTEGER NOT NULL, should TEXT NOT NULL, text TEXT NOT NULL, recording BLOB) WITHOUT ROWID");
	}

	connected() {
		return this.#chatgpt.connected();
	}
	startLogin() {
		return this.#chatgpt.connect();
	}
	pollLogin() {
		return this.#chatgpt.poll();
	}
	disconnect() {
		return this.#chatgpt.disconnect();
	}

	/** For a request on the user's plan; undefined if ChatGPT must be connected first. */
	async login(): Promise<Record<string, string> | undefined> {
		try {
			return await this.#chatgpt.headers();
		} catch (e) {
			if (e instanceof OpenAiError && e.reason === "login") return undefined;
			throw e;
		}
	}

	samples(): Sample[] {
		return this.#sql.exec("SELECT id, at, should, text FROM samples ORDER BY at DESC").toArray() as unknown as Sample[];
	}

	/** Keeps a sentence, or says anew what it should lead to. False if there are too many. */
	keep(id: string, should: string, text: string, recording: ArrayBuffer | null): boolean {
		if (Number(this.#sql.exec("SELECT COUNT(*) AS n FROM samples WHERE id <> ?", id).one().n) >= MAX_SAMPLES) return false;
		this.#sql.exec("INSERT INTO samples (id, at, should, text, recording) VALUES (?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET should = excluded.should", id, Date.now(), should, text, recording);
		return true;
	}

	/** Null for one that was typed. */
	recording(id: string): { recording: ArrayBuffer | null; text: string } | undefined {
		return this.#sql.exec("SELECT recording, text FROM samples WHERE id = ?", id).toArray()[0] as { recording: ArrayBuffer | null; text: string } | undefined;
	}

	forget(id: string): void {
		this.#sql.exec("DELETE FROM samples WHERE id = ?", id);
	}
}
