import { now, type AppEnv } from "./lib";
import { settleAfterChange, settleApplications } from "./jobs/settle";
import { movePostings } from "./jobs/posting";
import { answerLeftBehind } from "./chat/chat";
import { hearLeftBehind } from "./jobs/talk";
import { forgetOldCodes } from "./oauth";
import { followUps, quietAgents } from "./today/timers";
import { tellWebsite } from "./website";
import { workOn } from "./work/engine";
import { expireClaims } from "./work/lifecycle";

/** What time alone brings about, by name for the log. Each looks at the clock it is given and may run any number of times. */
const TASKS: Record<string, (env: AppEnv, at: number) => Promise<void>> = {
	"expired claims": expireClaims,
	"follow-ups": followUps,
	"quiet agents": quietAgents,
	"sign-in codes": forgetOldCodes,
	website: (env) => tellWebsite(env),
	postings: movePostings,
	// Those too whose file couldn't be made before. The last: on Cloudflare's Free plan making a PDF ends the run.
	applications: (env) => settleApplications(env),
};

/** Every 10 minutes. A task that fails is logged and doesn't keep the others from running. */
export async function runTasks(env: AppEnv, at = now()): Promise<void> {
	for (const [name, task] of Object.entries(TASKS)) {
		await task(env, at).catch((err) => console.error("cron task failed", name, String(err)));
	}
}

/** One trigger for both, because Cloudflare's Free plan has five for the whole account. Every minute: what the owner said and wasn't heard at once, and what Coco does next. */
export async function everyMinute(env: AppEnv, at: number): Promise<void> {
	await Promise.all([
		hearLeftBehind(env).catch((err) => console.error("notes not heard", String(err))),
		answerLeftBehind(env).catch((err) => console.error("chat not answered", String(err))),
		workOn(env).catch((err) => console.error("work not done", String(err))),
		// What a request that broke off left: nothing is to be waited for longer than this. It reads only what was touched.
		settleAfterChange(env),
		new Date(at).getUTCMinutes() % 10 === 0 && runTasks(env, at),
	]);
}
