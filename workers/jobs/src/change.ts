// The three ways anything changes: add, edit, remove. Each writes the change and its activity row in one batch, or nothing.
import { commitChange, record, type ActivityKind, type Entered } from "./activity";
import type { Caller } from "./caller";
import { Conflict, mustChange } from "./db";
import { now, type AppEnv } from "./lib";
import { write, type Fields, type Target } from "./target";

/** What history says about a change besides its fields. */
export interface About {
	summary: string;
	/** What was done, when it isn't plainly "add", "edit" or "delete". */
	verb?: string;
	kind?: ActivityKind;
	jobId?: string | null;
	runId?: string | null;
}

const entered = (target: Target, id: string, verb: string, { verb: said, ...about }: About, before: Fields, after: Fields): Entered => ({
	...about,
	action: `${target.type}.${said ?? verb}`,
	targetType: target.type,
	targetId: id,
	before,
	after,
});

const same = (a: unknown, b: unknown) => JSON.stringify(a ?? null) === JSON.stringify(b ?? null);

/** What {@link add} runs, for a batch that does more. */
export function adding(env: AppEnv, caller: Caller, target: Target, id: string, insert: D1PreparedStatement, fields: Fields, about: About, at: number): D1PreparedStatement[] {
	const after = { deleted: false, ...fields };
	return [insert, mustChange(env), ...(target.effects?.(env, id, after, at) ?? []), record(env, caller, entered(target, id, "add", about, { deleted: true }, after), at)];
}

/** Adds the row `insert` (db.ts) makes; `fields` is what it holds. A {@link Conflict} when the row was there already or its guard didn't hold. */
export async function add(env: AppEnv, caller: Caller, target: Target, id: string, insert: D1PreparedStatement, fields: Fields, about: About): Promise<void> {
	await commitChange(env, caller, adding(env, caller, target, id, insert, fields, about, now()));
}

/** What {@link edit} runs, for a batch that does more; nothing when no field differs. */
export function editing(env: AppEnv, caller: Caller, target: Target, id: string, from: Fields, to: Fields, about: About, at: number, guard?: string): D1PreparedStatement[] {
	const names = Object.keys(to).filter((name) => !same(from[name], to[name]));
	if (!names.length) return [];
	const pick = (fields: Fields): Fields => Object.fromEntries(names.map((name) => [name, fields[name] ?? null]));
	const [before, after] = [pick(from), pick(to)];
	return [
		write(env, target, id, before, after, at, guard),
		mustChange(env),
		...(target.effects?.(env, id, after, at) ?? []),
		record(env, caller, entered(target, id, "edit", about, before, after), at),
	];
}

/** Changes the fields that differ between `from` (as read) and `to`. Writes nothing when none does. */
export async function edit(env: AppEnv, caller: Caller, target: Target, id: string, from: Fields, to: Fields, about: About, guard?: string): Promise<void> {
	const statements = editing(env, caller, target, id, from, to, about, now(), guard);
	if (statements.length) await commitChange(env, caller, statements);
}

/** What {@link remove} runs, for a batch that does more. */
export function removing(env: AppEnv, caller: Caller, target: Target, id: string, fields: Fields, about: About, at: number, guard?: string): D1PreparedStatement[] {
	const after = { deleted: true };
	return [
		write(env, target, id, { deleted: false }, after, at, guard),
		mustChange(env),
		...(target.effects?.(env, id, after, at) ?? []),
		record(env, caller, entered(target, id, "delete", about, { deleted: false, ...fields }, after), at),
	];
}

/** Marks the row deleted. `fields` is what it held, for history. */
export async function remove(env: AppEnv, caller: Caller, target: Target, id: string, fields: Fields, about: About, guard?: string): Promise<void> {
	await commitChange(env, caller, removing(env, caller, target, id, fields, about, now(), guard));
}

/**
 * A create that may be a retry: answers what `find` finds, before making anything and again when somebody else was
 * faster, so the same request never adds twice.
 */
export async function once<T>(find: () => Promise<T | null>, make: () => Promise<T>): Promise<{ value: T; created: boolean }> {
	const there = await find();
	if (there) return { value: there, created: false };
	try {
		return { value: await make(), created: true };
	} catch (err) {
		if (!(err instanceof Conflict)) throw err;
		const other = await find();
		if (!other) throw err;
		return { value: other, created: false };
	}
}
