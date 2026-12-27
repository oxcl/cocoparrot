// What can be changed and undone. A Target says which table a kind of thing lives in and how each of its fields (by API
// name) is stored; `write` makes the one guarded UPDATE that edits, deletes and undoes are all made of.
import type { Owner } from "./caller";
import type { AppEnv } from "./lib";

/** Changed fields by API name, as history keeps them. */
export type Fields = Record<string, unknown>;

interface Sql {
	sql: string;
	binds: unknown[];
}

export interface Field {
	column: string;
	/** SQL: the field holds this value. */
	holds(value: unknown): Sql;
	/** SQL: the column's new content, given an expression for its content so far. */
	put(content: Sql, value: unknown, at: number): Sql;
}

/** A column that is the value (text, a number, an id). */
export const plain = (column: string): Field => ({
	column,
	holds: (v) => ({ sql: `${column} IS ?`, binds: [v ?? null] }),
	put: (_, v) => ({ sql: "?", binds: [v ?? null] }),
});

/** A column that holds the value as JSON. */
export const json = (column: string): Field => ({
	column,
	holds: (v) => ({ sql: `${column} IS ?`, binds: [JSON.stringify(v)] }),
	put: (_, v) => ({ sql: "?", binds: [JSON.stringify(v)] }),
});

/** A column that holds yes or no as 1 or 0. */
export const flag = (column: string): Field => ({
	column,
	holds: (v) => ({ sql: `${column} = ?`, binds: [v ? 1 : 0] }),
	put: (_, v) => ({ sql: "?", binds: [v ? 1 : 0] }),
});

/** One field inside a JSON column. Not set and null are the same. */
export const member = (column: string, name: string): Field => ({
	column,
	holds: (v) => ({ sql: `json_extract(${column}, '$.${name}') IS json_extract(?, '$')`, binds: [JSON.stringify(v ?? null)] }),
	put: (content, v) =>
		v === undefined || v === null
			? { sql: `json_remove(${content.sql}, '$.${name}')`, binds: content.binds }
			: { sql: `json_set(${content.sql}, '$.${name}', json(?))`, binds: [...content.binds, JSON.stringify(v)] },
});

/** Deleting only marks a row, so it can come back. */
export const deleted: Field = {
	column: "deleted_at",
	holds: (v) => ({ sql: `(deleted_at IS NOT NULL) = ?`, binds: [v ? 1 : 0] }),
	put: (_, v, at) => ({ sql: "?", binds: [v ? at : null] }),
};

export interface Restored {
	statements: D1PreparedStatement[];
	/** For the undo's own activity row; without `before` it can't be undone in turn. */
	before?: Fields;
	after: Fields;
}

export interface Target {
	/** `activity.target_type`, and the first half of its actions ("bullet.edit"). */
	type: string;
	table: string;
	fields: Record<string, Field>;
	/** Whether the table has `updated_at`. */
	stamped: boolean;
	/** Throws when an undo may not put `to` back (its entry is gone…). */
	mayRestore?(env: AppEnv, id: string, to: Fields): Promise<void>;
	/** For fields that aren't simply written back: what puts `to` back, and what then changed. Null for all others. */
	restore?(env: AppEnv, owner: Owner, id: string, from: Fields, to: Fields, at: number): Promise<Restored | null>;
	/** What else follows from a change, in the same batch. The row already holds `changed`. */
	effects?(env: AppEnv, id: string, changed: Fields, at: number): D1PreparedStatement[];
}

/**
 * Sets the fields of `to`, provided the row still holds every field of `from` (and isn't deleted, unless that is what
 * changes). `guard` adds SQL. Changes nothing otherwise: follow it with mustChange.
 */
export function write(env: AppEnv, target: Target, id: string, from: Fields, to: Fields, at: number, guard?: string): D1PreparedStatement {
	const columns = new Map<string, Sql>();
	for (const [name, value] of Object.entries(to)) {
		const field = target.fields[name];
		columns.set(field.column, field.put(columns.get(field.column) ?? { sql: field.column, binds: [] }, value, at));
	}
	if (target.stamped) columns.set("updated_at", { sql: "?", binds: [at] });
	const where: Sql[] = [{ sql: "id = ?", binds: [id] }, ...Object.entries(from).map(([name, value]) => target.fields[name].holds(value))];
	if (target.fields.deleted && !("deleted" in from)) where.push(target.fields.deleted.holds(false));
	if (guard) where.push({ sql: guard, binds: [] });
	const set = [...columns].map(([column, { sql }]) => `${column} = ${sql}`).join(", ");
	return env.DB.prepare(`UPDATE ${target.table} SET ${set} WHERE ${where.map((w) => `(${w.sql})`).join(" AND ")}`).bind(
		...[...columns.values(), ...where].flatMap((s) => s.binds),
	);
}
