// The person's own ChatGPT plan, called the way OpenAI's Codex calls it: the login and keeping it fresh, and one model turn over the
// Responses API. Coco Cloud signs in and gives this worker the login as the secret CHATGPT_LOGIN (android/core/cloud, ChatGpt.kt).
import { DurableObject } from "cloudflare:workers";
import { decryptString, encryptString, sha256 } from "@coco/worker-kit/crypto";
import { base64 } from "@coco/worker-kit/encoding";
import { ProviderError, type CallOptions, type LlmRequest } from "./call";

const TOKENS = "https://auth.openai.com/oauth/token";
/** The public OAuth client of the Codex CLI. */
const CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann";
const REFRESH_BEFORE_MS = 5 * 60_000;
const API = "https://chatgpt.com/backend-api";
/** What asks, for OpenAI. */
const ORIGINATOR = "coco_ai";
export const MODEL = "gpt-6-luna";
/** For `work`. Not every plan has it. */
const BEST_MODEL = "gpt-6.2-sol";

/** What the secret holds, as the phone got it; the renewed ones have the same shape. */
interface Login {
	access: string;
	refresh: string;
	accountId: string;
}

export interface ChatGptEnv {
	CHATGPT?: DurableObjectNamespace<ChatGptLogin>;
	CHATGPT_LOGIN?: string;
}

/** When the token ends, in ms. One that doesn't say is renewed when it is refused. */
export function endOf(jwt: string): number {
	try {
		const { exp } = JSON.parse(atob(jwt.split(".")[1].replace(/-/g, "+").replace(/_/g, "/")));
		return Number(exp) * 1000 || Infinity;
	} catch {
		return Infinity;
	}
}

/**
 * Keeps the login fresh. What renews it works once, so there is one of these for everybody. It is kept sealed with the secret it came
 * from: with another secret, or none, what is stored is of no use to anyone.
 */
export class ChatGptLogin extends DurableObject {
	#renewing: Promise<Login | null> | undefined;

	/** For the next call; null when ChatGPT ended the login. `refused`: the token ChatGPT just didn't take. */
	async get(secret: string, refused?: string): Promise<{ access: string; accountId: string } | null> {
		const key = base64(await sha256(secret));
		let login = await this.#read(key, secret);
		if (login && (login.access === refused || endOf(login.access) - Date.now() < REFRESH_BEFORE_MS)) {
			this.#renewing ??= this.#renew(key, login).finally(() => (this.#renewing = undefined));
			login = await this.#renewing;
		}
		return login && { access: login.access, accountId: login.accountId };
	}

	/** "null" stands for a login that ended. */
	async #read(key: string, secret: string): Promise<Login | null> {
		const kept = await this.ctx.storage.get<string>("login");
		// Not ours to open: it came from an earlier sign-in.
		const text = kept ? await decryptString(key, kept).catch(() => secret) : secret;
		return JSON.parse(text);
	}

	async #renew(key: string, old: Login): Promise<Login | null> {
		const r = await fetch(TOKENS, {
			method: "POST",
			headers: { "content-type": "application/json" },
			body: JSON.stringify({ client_id: CLIENT_ID, grant_type: "refresh_token", refresh_token: old.refresh }),
			signal: AbortSignal.timeout(15_000),
		});
		const over = r.status === 400 || r.status === 401;
		if (!r.ok && !over) {
			await r.body?.cancel();
			throw new ProviderError(`login_${r.status}`);
		}
		const answer = over ? null : await r.json<{ access_token?: string; refresh_token?: string }>();
		const login = answer && { access: answer.access_token ?? old.access, refresh: answer.refresh_token ?? old.refresh, accountId: old.accountId };
		await this.ctx.storage.put("login", await encryptString(key, JSON.stringify(login)));
		return login;
	}
}

/** What the next call carries. `refused`: the token ChatGPT just didn't take. */
export async function loginOf(env: ChatGptEnv, refused?: string): Promise<{ access: string; accountId: string }> {
	if (!env.CHATGPT || !env.CHATGPT_LOGIN) throw new ProviderError("signed_out");
	const login = await env.CHATGPT.get(env.CHATGPT.idFromName("login")).get(env.CHATGPT_LOGIN, refused).catch(() => {
		throw new ProviderError("login"); // no connection to what renews it: the next call may work
	});
	if (!login) throw new ProviderError("signed_out");
	return login;
}

/** A call on the plan. A token that isn't taken any more is renewed once. */
export async function askChatGpt(env: ChatGptEnv, path: string, timeoutMs: number, init: { headers?: Record<string, string>; body: string | FormData }): Promise<Response> {
	const signal = AbortSignal.timeout(timeoutMs);
	let refused: string | undefined;
	for (;;) {
		const login = await loginOf(env, refused);
		let r: Response;
		try {
			r = await fetch(API + path, { method: "POST", signal, headers: { ...init.headers, authorization: `Bearer ${login.access}`, "chatgpt-account-id": login.accountId, originator: ORIGINATOR }, body: init.body });
		} catch {
			throw new ProviderError("network");
		}
		if (r.ok) return r;
		const said = await r.text().catch(() => "");
		if (r.status === 401 && refused === undefined) refused = login.access;
		else throw said.includes("usage_limit_reached") ? new ProviderError("limit", resetsAt(said)) : new ProviderError(r.status === 401 ? "signed_out" : `http_${r.status}`);
	}
}

function resetsAt(said: string): number | undefined {
	try {
		return Number(JSON.parse(said).error.resets_at) * 1000 || undefined;
	} catch {
		return undefined;
	}
}

/** One model turn. Takes and answers what chat completions do. The plan takes no limit for the answer and no temperature. */
export async function respond(env: ChatGptEnv, options: CallOptions, request: Omit<LlmRequest, "maxTokens">): Promise<any> {
	const messages = request.messages as any[];
	const body = {
		instructions: messages.filter((m) => m.role === "system").map((m) => m.content).join("\n\n"),
		input: messages.flatMap(item),
		...(request.tools ? { tools: request.tools.map(({ function: f }) => ({ type: "function", ...f, strict: false })) } : {}),
		...(request.tool_choice ? { tool_choice: typeof request.tool_choice === "string" ? request.tool_choice : { type: "function", name: request.tool_choice.function.name } } : {}),
	};
	const plain = { model: MODEL, reasoning: { effort: "none" }, ...body };
	const { output, usage } = await (options.work
		? turn(env, options, { model: BEST_MODEL, reasoning: { effort: "medium" }, ...body }).catch((e) => {
				if (e instanceof ProviderError && (e.kind === "http_400" || e.kind === "http_404")) return turn(env, options, plain); // not in this plan
				throw e;
			})
		: turn(env, options, plain));
	return completion(output, usage);
}

/** Has the model search the web or open a page, and answer as `schema` (JSON) says. `output` holds what it did, too. */
export async function browse(env: ChatGptEnv, options: CallOptions, instructions: string, user: string, schema: object): Promise<{ answer: any; output: any[] }> {
	const { output } = await turn(env, options, {
		model: MODEL,
		reasoning: { effort: "low" },
		instructions,
		input: [item({ role: "user", content: user })].flat(),
		tools: [{ type: "web_search", external_web_access: true }],
		tool_choice: "auto",
		text: { format: { type: "json_schema", name: "answer", strict: true, schema } },
	});
	try {
		return { answer: JSON.parse(completion(output, undefined).choices[0].message.content ?? ""), output };
	} catch {
		throw new ProviderError("bad_output");
	}
}

/** One call of the Responses API, always streamed: what the model put out. */
async function turn(env: ChatGptEnv, { session, timeoutMs }: CallOptions, body: object): Promise<{ output: any[]; usage: any }> {
	const headers = { "content-type": "application/json", accept: "text/event-stream", "session-id": session, "thread-id": session };
	const r = await askChatGpt(env, "/codex/responses", timeoutMs, { headers, body: JSON.stringify({ stream: true, store: false, prompt_cache_key: session, ...body }) });

	const output: any[] = [];
	for (const event of (await r.text().catch(() => { throw new ProviderError("network"); })).split(/\r?\n\r?\n/)) {
		const data = event.split(/\r?\n/).filter((l) => l.startsWith("data:")).map((l) => l.slice(5)).join("\n").trim();
		if (!data || data === "[DONE]") continue;
		let e: any;
		try {
			e = JSON.parse(data);
		} catch {
			throw new ProviderError("bad_json");
		}
		if (e.type === "response.output_item.done") output.push(e.item);
		else if (e.type === "response.completed") return { output, usage: e.response?.usage };
		else if (e.type === "response.failed" || e.type === "response.incomplete" || e.type === "error") throw new ProviderError("error_body");
	}
	throw new ProviderError("cut_off");
}

function item(m: any): object[] {
	if (m.role === "system") return [];
	if (m.role === "tool") return [{ type: "function_call_output", call_id: m.tool_call_id, output: m.content }];
	const text = m.content ? [{ type: "message", role: m.role, content: [{ type: m.role === "user" ? "input_text" : "output_text", text: m.content }] }] : [];
	return [...text, ...(m.tool_calls ?? []).map((c: any) => ({ type: "function_call", call_id: c.id, name: c.function.name, arguments: c.function.arguments }))];
}

function completion(output: any[], usage: any) {
	const text = output.filter((o) => o?.type === "message").flatMap((o) => o.content ?? []).filter((c) => c.type === "output_text").map((c) => c.text).join("");
	const calls = output.filter((o) => o?.type === "function_call").map((o) => ({ id: o.call_id, type: "function", function: { name: o.name, arguments: o.arguments } }));
	return { choices: [{ message: { role: "assistant", content: text || null, ...(calls.length ? { tool_calls: calls } : {}) } }], usage };
}
