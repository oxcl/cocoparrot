// Which to-dos come first, and which of them are shown: plain functions of what is there. docs/jobs/API.md "Today".
import type { ItemType } from "../items";
import { NO_PRIORITY } from "../jobs/known";

/** What the order depends on. */
export interface Todo {
	id: string;
	type: ItemType;
	jobId: string;
	createdAt: number;
	/** YYYY-MM-DD */
	postedOn: string | null;
	foundAt: number;
	submittedAt: number | null;
	/** 1 to 5, 5 first. */
	priority: number | null;
}

const DAY = 86_400_000;
/** Applying within so many days after the posting comes before everything else of the same priority. */
const FRESH_DAYS = 3;
/** Within a job. What the owner knows comes first, because a new round of Write may follow from it. */
const ORDER: readonly ItemType[] = ["answer", "rewrite", "submit", "message", "followup"];

const day = (time: number) => Math.floor(time / DAY);

/** Best first. All that is about one job stays together, and what is alike keeps the order it came in. */
export function rank(todos: readonly Todo[], at: number): Todo[] {
	const keyed = todos.map((todo) => {
		const sent = todo.type === "message" || todo.type === "followup";
		const since = sent ? (todo.submittedAt ?? todo.createdAt) : todo.postedOn ? Date.parse(todo.postedOn) : todo.foundAt;
		return { todo, since, fresh: !sent && day(at) - day(since) <= FRESH_DAYS };
	});
	keyed.sort(
		(a, b) =>
			(b.todo.priority ?? NO_PRIORITY) - (a.todo.priority ?? NO_PRIORITY) ||
			Number(b.fresh) - Number(a.fresh) ||
			b.since - a.since ||
			b.todo.foundAt - a.todo.foundAt ||
			a.todo.jobId.localeCompare(b.todo.jobId) ||
			ORDER.indexOf(a.todo.type) - ORDER.indexOf(b.todo.type) ||
			a.todo.createdAt - b.todo.createdAt,
	);
	return keyed.map((k) => k.todo);
}

export const BATCH = 5;

/**
 * The batch as it is now: `batch` are the ids it was loaded with, `ranked` all that is open, best first. What is done
 * keeps its place in the batch, so nothing moves up; only a batch that was never full is topped up.
 */
export function topUp(batch: readonly string[], ranked: readonly string[]): string[] {
	return [...batch, ...ranked.filter((id) => !batch.includes(id)).slice(0, Math.max(0, BATCH - batch.length))];
}

/** The batch after "5 more": the next ones once nothing of it is left to do, else as it is (a retry loads nothing twice). */
export function nextBatch(batch: readonly string[], ranked: readonly string[]): string[] {
	return batch.some((id) => ranked.includes(id)) ? topUp(batch, ranked) : ranked.slice(0, BATCH);
}
