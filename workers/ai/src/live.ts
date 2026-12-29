// The live model: one that hears, thinks and speaks at once. Only GPT Live on the person's ChatGPT plan does that so far. Its sound goes
// straight between the phone and OpenAI, so there is nothing to pass through here: the phone gets what opens a call.
import type { AiError } from "@coco/ai-sdk";
import { ProviderError } from "./call";
import { type ChatGptEnv, endOf, loginOf } from "./chatgpt";

export interface LiveEnv extends ChatGptEnv {
	/** "chatgpt" or "off". Not set, it is ChatGPT as soon as somebody signed in to it. */
	LIVE_URL?: string;
}

/** What a call on the plan carries, for the days or hours it is good for. What renews it stays here (ChatGptLogin). */
export interface LiveLogin {
	access: string;
	account: string;
	/** When it ends (ms since 1970), if it says so. */
	until: number | null;
}

export const talks = (env: LiveEnv): boolean => env.LIVE_URL !== "off" && !!env.CHATGPT && !!env.CHATGPT_LOGIN;

/** `refused`: the access OpenAI just didn't take. */
export async function liveLogin(env: LiveEnv, refused?: string): Promise<LiveLogin | AiError> {
	if (!talks(env)) return { error: "ai_off", status: 501, message: "Live conversation is off. Choose who does it in Coco Cloud, under AI." };
	try {
		const { access, accountId } = await loginOf(env, refused);
		const end = endOf(access);
		return { access, account: accountId, until: Number.isFinite(end) ? end : null };
	} catch (e) {
		const over = e instanceof ProviderError && e.kind === "signed_out";
		return over ? { error: "ai_off", status: 501, message: "ChatGPT ended the sign-in. Sign in again in Coco Cloud, under AI." } : { error: "ai_unavailable", status: 502, message: "ChatGPT can't be reached right now." };
	}
}
