// Undo puts back what a change found, provided the fields still hold what it left. An undo is a change like any other,
// so undoing it is the redo. docs/jobs/API.md "Undo".
import { activityRow, commitChange, record, toActivity, undoable, type Activity } from "./activity";
import type { Owner } from "./caller";
import { Conflict, mustChange } from "./db";
import { HttpError, now, type AppEnv } from "./lib";
import { write, type Fields, type Restored } from "./target";
import { targetOf } from "./targets";

const SAID = /^(Undid|Redid): /;

export async function undo(env: AppEnv, owner: Owner, id: number): Promise<Activity> {
	const row = await activityRow(env, owner, id);
	if (row.undone_at !== null) throw new HttpError(409, "This was undone already");
	const target = targetOf(row.target_type);
	if (!target || !undoable(row)) throw new HttpError(409, "This can't be undone");
	const from: Fields = JSON.parse(row.after!);
	const to: Fields = JSON.parse(row.before!);
	await target.mayRestore?.(env, row.target_id, to);

	const at = now();
	// Undoing an undo is a redo; undoing that is an undo again.
	const redo = row.action.endsWith(".undo");
	const { statements, before, after }: Restored = (await target.restore?.(env, owner, row.target_id, from, to, at)) ?? {
		statements: [write(env, target, row.target_id, from, to, at), mustChange(env), ...(target.effects?.(env, row.target_id, to, at) ?? [])],
		before: from,
		after: to,
	};
	const written = await commitChange(env, owner, [
		env.DB.prepare("UPDATE jobs_activity SET undone_at = ? WHERE id = ? AND undone_at IS NULL").bind(at, id),
		mustChange(env),
		...statements,
		record(
			env,
			owner,
			{
				action: `${row.target_type}.${redo ? "redo" : "undo"}`,
				targetType: row.target_type,
				targetId: row.target_id,
				jobId: row.job_id,
				summary: `${redo ? "Redid" : "Undid"}: ${row.summary.replace(SAID, "")}`,
				before,
				after,
			},
			at,
		),
	]).catch((err) => {
		throw err instanceof Conflict ? new Conflict("This can't be undone: it was changed since then") : err;
	});
	return toActivity(owner, written[0]);
}
