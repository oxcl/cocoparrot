// Telling the other screens and phones that something changed. Open screens hear it on their live socket (@coco/live),
// phones in the background get a sync push (@coco/push). Nothing polls, so whatever changes what somebody sees must end
// here, after it is stored and in `waitUntil`.
import { syncPush } from "@coco/items";
import { changed } from "@coco/live";
import type { AppEnv } from "./lib";
import { pushTo } from "./push";
import { ITEM_APP } from "./search";

/** SQL: whether the user `u` can read the line `line`. */
const canRead = (line: string) => `(u.kind = 'owner' OR EXISTS (SELECT 1 FROM grants g WHERE g.user_id = u.id AND g.line_id IN (0, ${line}) AND g.can_read = 1)
	OR (u.kind = 'member' AND EXISTS (SELECT 1 FROM lines l JOIN devices o ON o.id = l.device_id WHERE l.id = ${line} AND o.user_id = u.id)))`;

/** Something only this user has (a draft) changed: their open screens. */
export const showUser = (env: AppEnv, userId: number) => changed(env, [userId]);

/** Something on these lines changed: the open screens of everyone who can read one of them. */
export async function showLines(env: AppEnv, lineIds: Iterable<number>) {
	const ids = [...new Set(lineIds)];
	if (!ids.length) return;
	// Agents have API keys, not screens.
	const { results } = await env.DB.prepare(
		`SELECT DISTINCT u.id FROM json_each(?) line JOIN users u ON u.kind <> 'agent' AND ${canRead("line.value")}`,
	)
		.bind(JSON.stringify(ids))
		.all<{ id: number }>();
	await changed(env, results.map((u) => u.id));
}

/** The same for every line of a phone. */
export async function showLinesOf(env: AppEnv, deviceId: string) {
	const { results } = await env.DB.prepare("SELECT id FROM lines WHERE device_id = ?").bind(deviceId).all<{ id: number }>();
	await showLines(env, results.map((l) => l.id));
}

/** A user's read state etc. changed: their open screens, and their other phones pull /changes. */
export async function tellUser(env: AppEnv, userId: number, exceptDevice: string | null) {
	const phones = async () => {
		const { results } = await env.DB.prepare("SELECT id FROM devices WHERE user_id = ? AND push_transport <> 'none' AND id <> ?")
			.bind(userId, exceptDevice ?? "")
			.all<{ id: string }>();
		await pushTo(env, results.map((r) => r.id), syncPush(ITEM_APP));
	};
	await Promise.all([showUser(env, userId), phones()]);
}

/** Spam/trash changed on a line: the screens and phones of everyone who can read it (the owning phone applies it locally). */
export async function tellLine(env: AppEnv, lineId: number, exceptDevice: string | null) {
	const phones = async () => pushTo(env, await phonesThatCanRead(env, lineId, exceptDevice), syncPush(ITEM_APP));
	await Promise.all([showLines(env, [lineId]), phones()]);
}

export async function phonesThatCanRead(env: AppEnv, lineId: number, exceptDevice: string | null): Promise<string[]> {
	const { results } = await env.DB.prepare(
		`SELECT d.id FROM devices d JOIN users u ON u.id = d.user_id
		 WHERE d.push_transport <> 'none' AND d.session_id IS NOT NULL AND d.id <> ?1 AND ${canRead("?2")}`,
	)
		.bind(exceptDevice ?? "", lineId)
		.all<{ id: string }>();
	return results.map((d) => d.id);
}
