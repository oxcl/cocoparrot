import { now, type AppEnv } from "./lib";
import { settleApplications } from "./jobs/settle";
import { hearLeftBehind } from "./jobs/talk";
import { forgetOldCodes } from "./oauth";
import { followUps, quietAgents } from "./today/timers";
import { tellWebsite } from "./website";
import { expireClaims } from "./work/lifecycle";
import { writeNext } from "./work/writer";

/** What time alone brings about, by name for the log. Each looks at the clock it is given and may run any number of times. */
const TASKS: Record<string, (env: AppEnv, at: number) => Promise<void>> = {
	"expired claims": expireClaims,
	"follow-ups": followUps,
	"quiet agents": quietAgents,
	// For what was missed right after a change, because something failed then.
	applications: settleApplications,
	"sign-in codes": forgetOldCodes,
	website: (env) => tellWebsite(env),
};

/** Every 10 minutes. A task that fails is logged and doesn't keep the others from running. */
export async function runTasks(env: AppEnv, at = now()): Promise<void> {
	for (const [name, task] of Object.entries(TASKS)) {
		await task(env, at).catch((err) => console.error("cron task failed", name, String(err)));
	}
}

/** Every minute, what Coco does itself. What the owner said comes first: an application may be written anew because of it. */
export async function everyMinute(env: AppEnv): Promise<void> {
	await hearLeftBehind(env).catch((err) => console.error("notes not heard", String(err)));
	await writeNext(env);
}
