// For Coco's other workers, over service bindings: they have authenticated the user and pass the id.
import { WorkerEntrypoint } from "cloudflare:workers";
import type { BirthdayDate, BirthdayServiceMethods } from "@coco/calendar-sdk";
import type { McpMessage, McpServiceMethods } from "@coco/worker-kit";
import { APP, type AppEnv } from "./lib";
import { answerMcp } from "./mcp";
import { listPeople, presentsFor } from "./people";
import { remindersFor } from "./reminders";
import { getSettings } from "./settings";

async function mayUse(env: AppEnv, userId: number): Promise<boolean> {
	const [user] = await env.AUTH.getUsers([userId]);
	return !!user && !user.disabled && user.apps.includes(APP);
}

/** The dates of a user's people for Coco Calendar (contract: @coco/calendar-sdk). */
export class BirthdayService extends WorkerEntrypoint<AppEnv> implements BirthdayServiceMethods {
	async dates(userId: number): Promise<BirthdayDate[]> {
		if (!(await mayUse(this.env, userId))) return [];
		const [people, settings] = await Promise.all([listPeople(this.env, userId), getSettings(this.env, userId)]);
		return people.flatMap((p) => p.events.map((e) => ({ ...e, personId: p.id, name: p.name, presents: presentsFor(p, e), reminders: remindersFor(p, settings) })));
	}
}

/** The MCP server for Coco Assistant (contract: @coco/worker-kit). */
export class McpService extends WorkerEntrypoint<AppEnv> implements McpServiceMethods {
	async answer(userId: number, message: unknown): Promise<McpMessage | null> {
		if (await mayUse(this.env, userId)) return answerMcp(this.env, userId, message);
		return { jsonrpc: "2.0", id: (message as { id?: unknown } | null)?.id ?? null, error: { code: -32000, message: "This user doesn't have Coco Birthday" } };
	}
}
