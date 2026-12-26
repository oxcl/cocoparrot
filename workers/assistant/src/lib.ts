import type { AuthBinding, Identity } from "@coco/auth-sdk";
import type { Lab } from "./lab";

/** Bindings: wrangler.jsonc (worker-configuration.d.ts) with the RPC bindings typed. */
export type AppEnv = Omit<Env, "AUTH" | "LAB"> & { AUTH: AuthBinding; LAB: DurableObjectNamespace<Lab> };
export type HonoEnv = { Bindings: AppEnv; Variables: { identity: Identity } };

/** This product's app name in Coco Auth: sessions must be opened for it, users need it in their apps. */
export const APP = "assistant";

/** Why OpenAI didn't do something, in words for the user; the details are in the message, for the log. */
export class OpenAiError extends Error {
	constructor(
		readonly reason: "limit" | "login" | "failed",
		message: string,
	) {
		super(message);
	}

	static refused(status: number, body: string): OpenAiError {
		const reason = body.includes("usage_limit_reached") ? "limit" : status === 401 ? "login" : "failed";
		return new OpenAiError(reason, `OpenAI refused (HTTP ${status}): ${body.slice(0, 500)}`);
	}
}

/** In pieces, as a call takes only so many arguments. */
export function base64(bytes: ArrayBuffer): string {
	const all = new Uint8Array(bytes);
	let text = "";
	for (let i = 0; i < all.length; i += 0x8000) text += String.fromCharCode(...all.subarray(i, i + 0x8000));
	return btoa(text);
}
