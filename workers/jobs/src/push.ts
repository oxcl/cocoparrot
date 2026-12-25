// Who is told what: notices for the owner's phones (docs/SHARED.md §5, docs/jobs/API.md "Today"). How they get there is
// the business of @coco/push.
import { noticePush } from "@coco/items";
import { deliver } from "@coco/push";
import { dropPhone, phonesToTell } from "./devices";
import { APP, type AppEnv } from "./lib";

/** Shown once to a phone whose Coco Auth session has ended, so the owner knows no more notices come. */
const SIGNED_OUT = noticePush(APP, "signed-out", "Coco Jobs was signed out, so it no longer notifies you. Open the app and sign in again.");

/** Sends a notice to every phone the owner is signed in on and wants to be told on, and says how many those are. */
export async function notify(env: AppEnv, notice: string, message: string): Promise<number> {
	const phones = await phonesToTell(env);
	if (!phones.length) return 0;
	const alive = new Set((await env.AUTH.liveCredentials({ sessionIds: phones.map((p) => p.sessionId) })).sessionIds);
	const [there, ended] = [phones.filter((p) => alive.has(p.sessionId)), phones.filter((p) => !alive.has(p.sessionId))];
	const [gone] = await Promise.all([deliver(env, there, noticePush(APP, notice, message)), deliver(env, ended, SIGNED_OUT)]);
	await Promise.all([...gone, ...ended].map((p) => dropPhone(env, p)));
	return there.length - gone.length;
}

/** For what happened anyway: a notice that can't be sent is logged and keeps nothing from going on. */
export async function tell(env: AppEnv, notice: string, message: string): Promise<void> {
	await notify(env, notice, message).catch((err) => console.error("notice not sent", notice, String(err)));
}
