// The one trigger, every minute: starts what is due. Each piece of work runs in a Durable Object of its own (`Runner`), because a run of
// the trigger has 10 ms of computing and 50 calls to others on the Free plan, for all of them together.
import { type App, type CocoEnv, isApp, type PartName } from "./env";

/** When each part works by itself, in UTC. */
const PLAN: readonly [PartName, string][] = [
	["auth", "17 3 * * *"],
	["jobs", "* * * * *"],
	["mail", "*/2 * * * *"],
	["mail", "17 */6 * * *"],
	["calendar", "*/5 * * * *"],
];

/** Minutes and hours, as `*`, a step of them or one; the rest of the pattern is always `*` here. */
export function isDue(pattern: string, at: Date): boolean {
	const fits = (field: string, n: number) => field === "*" || (field.startsWith("*/") ? n % Number(field.slice(2)) === 0 : n === Number(field));
	const [minute, hour] = pattern.split(" ");
	return fits(minute, at.getUTCMinutes()) && fits(hour, at.getUTCHours());
}

export const dueAt = (time: number, on: ReadonlySet<App>) => PLAN.filter(([part, pattern]) => isDue(pattern, new Date(time)) && (!isApp(part) || on.has(part)));

export async function startDue(env: CocoEnv, time: number, on: ReadonlySet<App>): Promise<void> {
	const all = await Promise.allSettled(dueAt(time, on).map(([part, pattern]) => env.RUNNER.getByName(`${part} ${pattern}`).run(part, pattern, time)));
	for (const r of all) if (r.status === "rejected") console.error("scheduled work", r.reason);
}
