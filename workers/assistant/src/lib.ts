import type { AiBinding } from "@coco/ai-sdk";
import type { AuthBinding } from "@coco/auth-sdk";
import type { McpServiceMethods } from "@coco/worker-kit";
import type { Assistant } from "./assistant";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed. */
export type AppEnv = Omit<Env, "AUTH" | "AI" | "ASSISTANT" | "BIRTHDAY" | "CALENDAR"> & { AUTH: AuthBinding; AI: AiBinding; ASSISTANT: DurableObjectNamespace<Assistant>; BIRTHDAY: McpServiceMethods; CALENDAR: McpServiceMethods };

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "assistant";

/** How calls to OpenAI name this client. */
export const ORIGINATOR = "coco_assistant";

/** The ChatGPT backend that Codex uses: voice calls on a ChatGPT plan. */
export const CHATGPT = "https://chatgpt.com/backend-api/codex";

/** Codex's dictation: a recording in, its text out. It goes on working when the plan's voice time is used up. */
export const DICTATION = "https://chatgpt.com/backend-api/transcribe";

/** Why OpenAI didn't do something, in the few kinds the phone has words for. The details go to the log only. */
export class OpenAiError extends Error {
	constructor(
		/** `limit`: the plan's voice time is used up. `login`: ChatGPT must be connected (again). */
		readonly reason: "limit" | "login" | "failed",
		message: string,
		/** When the limit ends, in milliseconds. */
		readonly until?: number,
	) {
		super(message);
	}

	/** Reads OpenAI's reason for refusing something. */
	static refused(what: string, status: number, body: string): OpenAiError {
		const message = `OpenAI refused ${what} (HTTP ${status}): ${body.slice(0, 500)}`;
		let error: { type?: string; resets_at?: number } | undefined;
		try {
			error = JSON.parse(body).error;
		} catch {
			// Not every refusal is JSON.
		}
		if (error?.type === "usage_limit_reached") return new OpenAiError("limit", message, error.resets_at ? error.resets_at * 1000 : undefined);
		return new OpenAiError(status === 401 ? "login" : "failed", message);
	}

	/** What the phone is told about any failure. */
	static event(e: unknown) {
		return { type: "error", reason: e instanceof OpenAiError ? e.reason : "failed", until: e instanceof OpenAiError ? e.until : undefined };
	}
}
