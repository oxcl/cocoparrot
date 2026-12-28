// The generic LLM client of Coco AI. Nothing here knows about a feature: it builds a request and calls `chat` (text) or
// `complete` (the whole assistant message, for tool calls). A call that fails, answers an error body, answers nothing, or
// whose answer is rejected, throws LlmUnavailableError.

import type { AiError } from "@coco/ai-sdk";
import { ProviderError, refused, type CallOptions, type LlmRequest } from "./call";
import { MODEL, respond, type ChatGptEnv } from "./chatgpt";

/** Where the calls go. A provider with a `url` speaks the OpenAI chat-completions protocol; the others are Workers AI and the person's ChatGPT plan. */
export interface Provider {
	name: string;
	url?: string;
	model: string;
	key?: string;
	/** What it takes besides the messages and tools. */
	extra: (o: { session: string }) => { headers?: Record<string, string>; body?: object };
	/** OpenAI's own newer models refuse `max_tokens`. */
	maxTokens: "max_tokens" | "max_completion_tokens";
}

/** DeepSeek on OpenCode Go (paid subscription). */
export const OPENCODE: Provider = {
	name: "opencode-go",
	url: "https://opencode.ai/inference/go/openai/v1/chat/completions",
	model: "deepseek-v4.1-flash",
	// The Go endpoint requires a session.
	extra: ({ session }) => ({ headers: { "x-opencode-session": session }, body: { temperature: 0, reasoning_effort: "none" } }),
	maxTokens: "max_tokens",
};

/** On the account the worker runs on. It calls tools, knows many languages and isn't kept for the paid plan. */
const WORKERS_AI: Provider = {
	name: "workers-ai",
	model: "@cf/google/gemma-4-26b-a4b-it",
	extra: () => ({ body: { temperature: 0, chat_template_kwargs: { enable_thinking: false } } }),
	maxTokens: "max_completion_tokens",
};

const CHATGPT: Provider = { name: "chatgpt", model: MODEL, extra: () => ({}), maxTokens: "max_tokens" };

export const USER_AGENT = "coco-ai/1.0";

export interface LlmEnv extends ChatGptEnv {
	/** Workers AI. */
	AI?: Pick<Ai, "run">;
	/**
	 * The person's own choice, set by Coco Cloud: "cloudflare"; "chatgpt", their plan, with the secret CHATGPT_LOGIN; the address of a
	 * service that speaks OpenAI's protocol ("https://openrouter.ai/api/v1"), with AI_MODEL and the secret AI_KEY; or "off". Empty:
	 * OpenCode if there is a key for it, else Workers AI. For voice there are VOICE_URL, VOICE_MODEL and VOICE_KEY (transcribe.ts).
	 */
	AI_URL?: string;
	AI_MODEL?: string;
	AI_KEY?: string;
	/** OpenCode API key (a Worker secret). */
	OPENCODE_API_KEY?: string;
	/**
	 * Local development only: chat-completions URL of a fake model on this machine (scripts/fake-llm.mjs), used before all others
	 * and without a key. Any URL that is not loopback is ignored, so it can do nothing once deployed.
	 */
	DEV_LLM_URL?: string;
}

const LOOPBACK = new Set(["127.0.0.1", "localhost", "[::1]"]);

/** The fake model of DEV_LLM_URL, or null when there is none or it is not on this machine. */
export function devProvider(env: LlmEnv): Provider | null {
	if (!env.DEV_LLM_URL || !URL.canParse(env.DEV_LLM_URL)) return null;
	const url = new URL(env.DEV_LLM_URL);
	return url.protocol === "http:" && LOOPBACK.has(url.hostname) && !url.username ? { ...OPENCODE, name: "dev", url: url.href, model: "fake-llm", key: "dev" } : null;
}

/** Whom to ask; null when the person turned AI off. */
export function providerOf(env: LlmEnv): Provider | null {
	const dev = devProvider(env);
	if (dev) return dev;
	if (env.AI_URL === "off") return null;
	if (env.AI_URL === "cloudflare") return WORKERS_AI;
	if (env.AI_URL === "chatgpt") return CHATGPT;
	if (env.AI_URL) {
		const url = `${env.AI_URL.replace(/\/+$/, "").replace(/\/chat\/completions$/, "")}/chat/completions`;
		const openai = URL.canParse(url) && new URL(url).hostname === "api.openai.com";
		return { name: "own", url, model: env.AI_MODEL ?? "", key: env.AI_KEY, extra: () => ({}), maxTokens: openai ? "max_completion_tokens" : "max_tokens" };
	}
	return env.OPENCODE_API_KEY ? { ...OPENCODE, key: env.OPENCODE_API_KEY } : WORKERS_AI;
}

export interface ChatOptions<T> extends CallOptions {
	system: string;
	user: string;
	maxTokens: number;
	/** Turns the model's text into the result; throw to reject the answer. */
	parse?: (text: string) => T;
}

/** What the person can do something about. */
const SAID: Record<string, string> = {
	signed_out: "ChatGPT ended the sign-in. Sign in again in Coco Cloud, under AI.",
	limit: "What your AI plan allows is used up for now",
	key: "The key for web search isn't accepted. Put in another in Coco Cloud, under AI.",
};

/** The provider failed. The message is for the person; the provider's bodies and the key are never put into it. */
export class LlmUnavailableError extends Error {
	constructor(readonly kind?: string, readonly retryAt?: number) {
		super(SAID[kind ?? ""] ?? "The AI is unavailable right now");
		this.name = "LlmUnavailableError";
	}

	/** As the caller of Coco AI gets it. */
	get answer(): AiError {
		if (this.kind === "limit") return { error: "ai_used_up", status: 429, message: this.message, ...(this.retryAt ? { retryAt: this.retryAt } : {}) };
		return { error: "ai_unavailable", status: 502, message: this.message };
	}
}

export async function sha256Hex(s: string): Promise<string> {
	const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
	return [...digest].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** The stable session id of a feature and a user (who is not named to the provider). */
export const sessionId = async (feature: string, userId: number): Promise<string> => `coco-ai-${feature}-${(await sha256Hex(String(userId))).slice(0, 12)}`;

/** The assistant message (and the tokens it cost, if told) as `accept` takes it; `accept` throws to reject an answer. `request` is the messages and tools. */
export async function complete<T>(env: LlmEnv, opts: CallOptions, request: LlmRequest, accept: (message: any, tokens?: number) => T): Promise<{ value: T; model: string }> {
	const provider = providerOf(env);
	try {
		if (!provider) throw new ProviderError("off");
		const { message, tokens } = await callProvider(env, provider, opts, request);
		return { value: accept(message, tokens), model: provider.model };
	} catch (e) {
		throw unavailable(provider?.name, e);
	}
}

/** Logs what failed: only the provider and the kind, never the body, the prompt or the key. */
export function unavailable(provider: string | undefined, e: unknown): LlmUnavailableError {
	const kind = e instanceof ProviderError ? e.kind : "bad_output";
	console.error("llm provider failed", provider, kind);
	return new LlmUnavailableError(kind, e instanceof ProviderError ? e.retryAt : undefined);
}

/** One system and one user message, answered in text. */
export async function chat<T = string>(env: LlmEnv, opts: ChatOptions<T>): Promise<{ value: T; model: string }> {
	const request = {
		messages: [
			{ role: "system", content: opts.system },
			{ role: "user", content: opts.user },
		],
		maxTokens: opts.maxTokens,
	};
	return complete(env, opts, request, (message) => {
		const content = message?.content;
		if (typeof content !== "string" || !content.trim()) throw new ProviderError("empty");
		return opts.parse ? opts.parse(content) : (content as unknown as T);
	});
}

/** One chat-completions call; returns the assistant message and the tokens of prompt and answer. */
async function callProvider(env: LlmEnv, p: Provider, opts: CallOptions, { maxTokens, ...request }: LlmRequest): Promise<{ message: any; tokens?: number }> {
	const extra = p.extra(opts);
	const content = { ...request, [p.maxTokens]: maxTokens, ...extra.body };
	const body = p.url ? await post(p, p.url, opts, extra.headers, content) : p === CHATGPT ? await respond(env, opts, request) : await runWorkersAi(env, p, opts, content);
	if (body?.error || body?.type === "error") throw new ProviderError("error_body");
	const tokens = body?.usage?.total_tokens;
	return { message: body?.choices?.[0]?.message, ...(typeof tokens === "number" ? { tokens } : {}) };
}

async function post(p: Provider, url: string, opts: CallOptions, headers: Record<string, string> | undefined, content: object): Promise<any> {
	let res: Response;
	try {
		res = await fetch(url, {
			method: "POST",
			headers: { ...(p.key ? { Authorization: `Bearer ${p.key}` } : {}), "Content-Type": "application/json", "User-Agent": USER_AGENT, ...headers },
			body: JSON.stringify({ model: p.model, ...content }),
			signal: AbortSignal.timeout(opts.timeoutMs),
		});
	} catch {
		throw new ProviderError("network");
	}
	if (!res.ok) {
		await res.body?.cancel().catch(() => {});
		throw refused(res);
	}
	try {
		return await res.json();
	} catch {
		throw new ProviderError("bad_json");
	}
}

async function runWorkersAi(env: LlmEnv, p: Provider, opts: CallOptions, content: any): Promise<any> {
	if (!env.AI) throw new ProviderError("no_binding");
	// It can't be told which tool, only that there has to be one: then that is the only one it gets.
	const only = typeof content.tool_choice === "object" ? content.tool_choice.function.name : null;
	const input = only ? { ...content, tools: content.tools.filter((t: any) => t.function.name === only), tool_choice: "required" } : content;
	try {
		return await env.AI.run(p.model as never, input as never, { signal: AbortSignal.timeout(opts.timeoutMs) } as never);
	} catch (e) {
		throw workersAiError(e);
	}
}

/** Its message may quote the prompt, so only this is told of it: whether the day's free share, which begins again at 00:00 UTC, is used up. */
export function workersAiError(e: unknown): ProviderError {
	const usedUp = /\b4006\b|\bneurons\b/i.test(e instanceof Error ? e.message : "");
	return usedUp ? new ProviderError("limit", new Date().setUTCHours(24, 0, 0, 0)) : new ProviderError("workers_ai");
}
