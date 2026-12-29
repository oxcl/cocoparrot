// Today: all there is to do, best first, and what happened. docs/jobs/API.md "Today".
import { isAssisted } from "../agents";
import type { Owner } from "../caller";
import { OF_ASSISTANTS } from "../items";
import { now, type AppEnv } from "../lib";
import { dueItems } from "./due";
import { ITEM_COLUMNS, readItems, type Item, type ItemRow } from "./read";
import { rank } from "./rank";
import { cocoAtWork, type CocoAtWork } from "../work/claims";

export interface Today {
	/** What comes before everything else: applications ready to submit, then what can't wait. */
	top: Item[];
	todo: Item[];
	updates: Item[];
	/** What Coco is doing meanwhile; null when it doesn't work here. */
	coco: CocoAtWork | null;
}

const TOP: readonly string[] = ["reply", "prepare"];

type Row = ItemRow & { posted_on: string | null; found_at: number; submitted_at: number | null; priority: number | null };

export async function getToday(env: AppEnv, owner: Owner): Promise<Today> {
	const [{ results: all }, assisted, due, coco] = await Promise.all([
		env.DB.prepare(`SELECT ${ITEM_COLUMNS}, jobs_jobs.posted_on, jobs_jobs.created_at AS found_at, jobs_jobs.submitted_at, jobs_jobs.priority FROM jobs_items LEFT JOIN jobs_jobs ON jobs_jobs.id = jobs_items.job_id WHERE jobs_items.state = 'open' ORDER BY jobs_items.created_at, jobs_items.rowid`).all<Row>(),
		isAssisted(env),
		dueItems(env),
		cocoAtWork(env),
	]);
	const open = await readItems(env, owner, assisted ? all : all.filter((i) => !OF_ASSISTANTS.includes(i.type)));
	const rows = new Map(all.map((i) => [i.id, i]));
	const todos = open.filter((i) => i.section === "todo" && !TOP.includes(i.type));
	const ranked = rank(
		todos.map((item) => {
			const i = rows.get(item.id)!;
			return { id: i.id, type: i.type, jobId: i.job_id!, createdAt: i.created_at, postedOn: i.posted_on, foundAt: i.found_at, submittedAt: i.submitted_at, priority: i.priority };
		}),
		now(),
	);
	const inOrder = ranked.map(({ id }) => todos.find((t) => t.id === id)!);
	const updates = open.filter((i) => i.section === "update").reverse();
	return {
		top: [...inOrder.filter((i) => i.type === "submit"), ...open.filter((i) => TOP.includes(i.type)), ...due],
		todo: inOrder.filter((i) => i.type !== "submit"),
		updates: [...updates.filter((i) => i.type !== "rejected"), ...updates.filter((i) => i.type === "rejected")],
		coco,
	};
}
