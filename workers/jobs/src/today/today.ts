// Today: what to do now, at most five at a time, and what happened. docs/jobs/API.md "Today".
import { isAssisted } from "../agents";
import type { Owner } from "../caller";
import { again, Conflict } from "../db";
import { OF_ASSISTANTS } from "../items";
import { now, type AppEnv } from "../lib";
import { dueItems } from "./due";
import { ITEM_COLUMNS, readItem, type Item, type ItemRow } from "./read";
import { nextBatch, rank, topUp } from "./rank";

export interface Today {
	/** Always shown, not counted. */
	top: Item[];
	todo: Item[];
	/** To-dos that are open and not shown. */
	remaining: number;
	updates: Item[];
}

const TOP: readonly string[] = ["reply", "prepare"];

type Row = ItemRow & { posted_on: string | null; found_at: number; submitted_at: number | null; priority: number | null };

/** `more`: load the next batch if this one is done. */
export function getToday(env: AppEnv, owner: Owner, more = false): Promise<Today> {
	return again(async () => {
		const [{ results: all }, stored, assisted] = await Promise.all([
			env.DB.prepare(`SELECT ${ITEM_COLUMNS}, jobs.posted_on, jobs.created_at AS found_at, jobs.submitted_at, jobs.priority FROM items LEFT JOIN jobs ON jobs.id = items.job_id WHERE items.state = 'open' ORDER BY items.created_at, items.rowid`).all<Row>(),
			env.DB.prepare("SELECT today_batch FROM settings WHERE id = 1").first<string>("today_batch"),
			isAssisted(env),
		]);
		const open = assisted ? all : all.filter((i) => !OF_ASSISTANTS.includes(i.type));
		const todos = open.filter((i) => i.section === "todo" && !TOP.includes(i.type));
		const ranked = rank(
			todos.map((i) => ({ id: i.id, type: i.type, jobId: i.job_id!, createdAt: i.created_at, postedOn: i.posted_on, foundAt: i.found_at, submittedAt: i.submitted_at, priority: i.priority })),
			now(),
		).map((t) => t.id);
		const before: string[] = JSON.parse(stored!);
		const batch = (more ? nextBatch : topUp)(before, ranked);
		if (batch.join() !== before.join()) {
			const { meta } = await env.DB.prepare("UPDATE settings SET today_batch = ? WHERE id = 1 AND today_batch = ?").bind(JSON.stringify(batch), stored).run();
			if (!meta.changes) throw new Conflict();
		}

		const shown = ranked.filter((id) => batch.includes(id));
		const updates = open.filter((i) => i.section === "update").reverse();
		const read = (rows: Row[]) => Promise.all(rows.map((row) => readItem(env, owner, row)));
		const [due, top, todo, news] = await Promise.all([
			dueItems(env),
			read(open.filter((i) => TOP.includes(i.type))),
			read(shown.map((id) => todos.find((t) => t.id === id)!)),
			read([...updates.filter((i) => i.type !== "rejected"), ...updates.filter((i) => i.type === "rejected")]),
		]);
		return { top: [...top, ...due], todo, remaining: ranked.length - shown.length, updates: news };
	});
}
