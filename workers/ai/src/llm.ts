// The generic LLM client of Coco AI. Nothing here knows about a feature: it builds a request and calls `chat` (text) or
// `complete` (the whole assistant message, for tool calls). A call that fails, answers an error body, answers nothing, or
// whose answer is rejected, throws LlmUnavailableError.

export interface Provider {
	name: string;
	url: string;
	model: string;
}

/** DeepSeek on OpenCode Go (paid subscription), over the OpenAI chat-completions protocol. */
export const PROVIDER: Provider = {
	name: "opencode-go",
	url: "https://opencode.ai/inference/go/openai/v1/chat/completions",
	model: "deepseek-v4.1-flash",
};

export const USER_AGENT = "coco-ai/1.0";

export interface LlmEnv {
	/** OpenCode API key (a Worker secret). */
	OPENCODE_API_KEY?: string;
	/**
	 * Local development only: chat-completions URL of a fake model on this machine (scripts/fake-llm.mjs), used instead of
	 * PROVIDER and without the key. Any URL that is not loopback is ignored, so it can do nothing once deployed.
	 */
	DEV_LLM_URL?: string;
}

const LOOPBACK = new Set(["127.0.0.1", "localhost", "[::1]"]);

/** The fake model of DEV_LLM_URL, or null when there is none or it is not on this machine. */
export function devProvider(env: LlmEnv): Provider | null {
	if (!env.DEV_LLM_URL || !URL.canParse(env.DEV_LLM_URL)) return null;
	const url = new URL(env.DEV_LLM_URL);
	return url.protocol === "http:" && LOOPBACK.has(url.hostname) && !url.username ? { name: "dev", url: url.href, model: "fake-llm" } : null;
}

export interface ChatOptions<T> extends CallOptions {
	system: string;
	user: string;
	maxTokens: number;
	/** Turns the model's text into the result; throw to reject the answer. */
	parse?: (text: string) => T;
}

/** The provider failed. The message is safe to log; its bodies and the key are never put into it. */
export class LlmUnavailableError extends Error {
	constructor() {
		super("The LLM provider failed");
		this.name = "LlmUnavailableError";
	}
}

export async function sha256Hex(s: string): Promise<string> {
	const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s)));
	return [...digest].map((b) => b.toString(16).padStart(2, "0")).join("");
}

/** The stable session id of a feature and a user (who is not named to the provider). */
export const sessionId = async (feature: string, userId: number): Promise<string> => `coco-ai-${feature}-${(await sha256Hex(String(userId))).slice(0, 12)}`;

export interface CallOptions {
	/** How long the provider may take for the whole answer. */
	timeoutMs: number;
	/** `sessionId(feature, userId)`, sent as x-opencode-session (the Go endpoint requires one). */
	session: string;
}

/** The assistant message (and the tokens it cost, if told) as `accept` takes it; `accept` throws to reject an answer. `request` is the body without the model. */
export async function complete<T>(env: LlmEnv, opts: CallOptions, request: object, accept: (message: any, tokens?: number) => T): Promise<{ value: T; model: string }> {
	const dev = devProvider(env);
	const provider = dev ?? PROVIDER;
	try {
		const { message, tokens } = await callProvider(provider, dev ? "dev" : env.OPENCODE_API_KEY, opts, request);
		return { value: accept(message, tokens), model: provider.model };
	} catch (e) {
		// Only the provider and the failure kind: never the body, the prompt or the key.
		console.error("llm provider failed", provider.name, e instanceof ProviderError ? e.kind : "bad_output");
		throw new LlmUnavailableError();
	}
}

/** One system and one user message, answered in text. */
export async function chat<T = string>(env: LlmEnv, opts: ChatOptions<T>): Promise<{ value: T; model: string }> {
	const request = {
		messages: [
			{ role: "system", content: opts.system },
			{ role: "user", content: opts.user },
		],
		max_tokens: opts.maxTokens,
	};
	return complete(env, opts, request, (message) => {
		const content = message?.content;
		if (typeof content !== "string" || !content.trim()) throw new ProviderError("empty");
		return opts.parse ? opts.parse(content) : (content as unknown as T);
	});
}

export class ProviderError extends Error {
	constructor(readonly kind: string) {
		super(kind);
	}
}

/** One chat-completions call; returns the assistant message and the tokens of prompt and answer. */
async function callProvider(p: Provider, key: string | undefined, opts: CallOptions, request: object): Promise<{ message: any; tokens?: number }> {
	if (!key) throw new ProviderError("no_key");
	let res: Response;
	try {
		res = await fetch(p.url, {
			method: "POST",
			headers: {
				Authorization: `Bearer ${key}`,
				"Content-Type": "application/json",
				"User-Agent": USER_AGENT,
				"x-opencode-session": opts.session,
			},
			body: JSON.stringify({ model: p.model, ...request, temperature: 0, reasoning_effort: "none" }),
			signal: AbortSignal.timeout(opts.timeoutMs),
		});
	} catch {
		throw new ProviderError("network");
	}
	if (!res.ok) {
		await res.body?.cancel().catch(() => {});
		throw new ProviderError(`http_${res.status}`);
	}
	let body: any;
	try {
		body = await res.json();
	} catch {
		throw new ProviderError("bad_json");
	}
	if (body?.error || body?.type === "error") throw new ProviderError("error_body");
	const tokens = body?.usage?.total_tokens;
	return { message: body?.choices?.[0]?.message, ...(typeof tokens === "number" ? { tokens } : {}) };
}
