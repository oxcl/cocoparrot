// Batches that take effect whole or not at all. D1 runs a batch as one transaction, but a guarded UPDATE that finds
// nothing to change is not an error, so the rows after it (the activity, what a change starts) would still be written.
// `must` turns "that didn't hold" into an error, which rolls the whole batch back.
import type { AppEnv } from "./lib";
import { HttpError } from "./lib";

/** Somebody else changed it between the read and the write, or it no longer is what an undo expects. */
export class Conflict extends HttpError {
	constructor(message = "This changed since then. Read it again before changing it.") {
		super(409, message);
		this.name = "Conflict";
	}
}

/** Rolls the batch back unless `condition` (SQL) holds. SQLite has no "raise" outside triggers: json() of no JSON is the error. */
export const must = (env: AppEnv, condition: string, ...binds: unknown[]): D1PreparedStatement =>
	env.DB.prepare(`SELECT CASE WHEN ${condition} THEN 1 ELSE json('no, ' || changes()) END`).bind(...binds);

/** Rolls the batch back when the statement before it changed no row. */
export const mustChange = (env: AppEnv): D1PreparedStatement => must(env, "changes() > 0");

/** The rows of `sql` for all these ids at once, given to it as one JSON list; asks nothing when there are none. */
export async function rowsFor<T>(env: AppEnv, sql: string, ids: readonly (string | null)[]): Promise<T[]> {
	const some = [...new Set(ids.filter((id) => id !== null))];
	return some.length ? (await env.DB.prepare(sql).bind(JSON.stringify(some)).all<T>()).results : [];
}

/** Runs a batch; a `must` that didn't hold is a {@link Conflict} and nothing was written. */
export async function commit(env: AppEnv, statements: D1PreparedStatement[]): Promise<D1Result[]> {
	try {
		return await env.DB.batch(statements);
	} catch (err) {
		// A UNIQUE that fails is the same news: what was read before isn't so any more.
		if (/malformed JSON|UNIQUE constraint failed/.test(String(err))) throw new Conflict();
		throw err;
	}
}

/**
 * For work on several rows that must not fail because something else moved in between: runs `attempt`, which reads
 * everything itself, once more after a {@link Conflict}. What the caller has to hear about, it throws as another error.
 */
export async function again<T>(attempt: () => Promise<T>): Promise<T> {
	for (let left = 3; ; left--) {
		try {
			return await attempt();
		} catch (err) {
			if (!(err instanceof Conflict) || !left) throw err;
		}
	}
}

/** SQL: a new UUID, another one in every row. */
export const NEW_ID = "lower(hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)), 2) || '-a' || substr(hex(randomblob(2)), 2) || '-' || hex(randomblob(6)))";

/** `INSERT` of one row that does nothing when the row is there already or `where` (SQL) doesn't hold. Follow it with {@link mustChange}. */
export function insert(env: AppEnv, table: string, row: Record<string, unknown>, where = "1", ...binds: unknown[]): D1PreparedStatement {
	const columns = Object.keys(row);
	return env.DB.prepare(`INSERT INTO ${table} (${columns.join(", ")}) SELECT ${columns.map(() => "?").join(", ")} WHERE ${where} ON CONFLICT DO NOTHING`).bind(...Object.values(row), ...binds);
}
