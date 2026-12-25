// One quick question to Coco AI, mostly while the owner waits in front of the screen.
import { runAgent, type FinishTool } from "@coco/ai-sdk";
import type { AppEnv } from "../lib";

const WAIT_MS = 10_000;

/** What `finish` was called with, or undefined when the AI can't be reached, is too slow or makes no sense. */
export async function ask<T>(env: AppEnv, system: string, about: object, finish: FinishTool<T>, waitMs = WAIT_MS): Promise<T | undefined> {
	const { AI } = env;
	if (!AI) return undefined;
	const result = await runAgent({
		step: (req) => AI.step({ userId: 0, feature: "assistant", ...req }),
		system,
		user: JSON.stringify(about),
		tools: [],
		finish,
		maxSteps: 2,
		timeoutMs: waitMs,
	}).catch(() => null);
	return result?.ok ? result.value : undefined;
}
