// Which to-dos come first: a plain function of what is there. docs/jobs/API.md "Today".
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
/** What is one step from being sent comes before everything, then what only the owner knows, because Coco goes on from it. */
const STEPS: readonly (readonly ItemType[])[] = [["submit"], ["answer"], ["rewrite"], ["message", "followup"]];
const stepOf = (type: ItemType) => STEPS.findIndex((types) => types.includes(type));

const day = (time: number) => Math.floor(time / DAY);

/** By step, then best job first. In a step all that is about one job stays together, and what is alike keeps the order it came in. */
export function rank(todos: readonly Todo[], at: number): Todo[] {
	const keyed = todos.map((todo) => {
		const sent = todo.type === "message" || todo.type === "followup";
		const since = sent ? (todo.submittedAt ?? todo.createdAt) : todo.postedOn ? Date.parse(todo.postedOn) : todo.foundAt;
		return { todo, since, fresh: !sent && day(at) - day(since) <= FRESH_DAYS };
	});
	keyed.sort(
		(a, b) =>
			stepOf(a.todo.type) - stepOf(b.todo.type) ||
			(b.todo.priority ?? NO_PRIORITY) - (a.todo.priority ?? NO_PRIORITY) ||
			Number(b.fresh) - Number(a.fresh) ||
			b.since - a.since ||
			b.todo.foundAt - a.todo.foundAt ||
			a.todo.jobId.localeCompare(b.todo.jobId) ||
			b.todo.type.localeCompare(a.todo.type) ||
			a.todo.createdAt - b.todo.createdAt,
	);
	return keyed.map((k) => k.todo);
}
