// Ids of new rows. The owner's apps may choose one, so that a retry finds what the first try made.
import { isOwner, type Caller } from "../caller";
import { HttpError, newId, type AppEnv } from "../lib";
import { uuid } from "../validation";

export function requestedId(caller: Caller, id: unknown): string {
	if (id === undefined || id === null) return newId();
	if (!isOwner(caller)) throw new HttpError(400, "Leave id out: Coco Jobs makes the ids of what agents add");
	return uuid(id, "id");
}

/** The row a create with this id made before (as `find` reads it), or null when the id is new. Used and gone is a 409. */
export async function usedId<T>(env: AppEnv, table: string, id: string, find: () => Promise<T | null>): Promise<T | null> {
	if (!(await env.DB.prepare(`SELECT 1 FROM ${table} WHERE id = ?`).bind(id).first())) return null;
	const there = await find();
	if (!there) throw new HttpError(409, "This was added before and has been deleted since");
	return there;
}
