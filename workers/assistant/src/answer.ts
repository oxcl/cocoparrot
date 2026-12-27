// What answers: a language model on the Cloudflare account this runs on or on the user's own, asked only for what was said to the assistant.
import type { AppEnv } from "./lib";
import { askWith, DEEPSEEK, type Login } from "./services";
import { events } from "./sse";

export const ANSWERERS = [
	{ id: "@cf/deepseek-ai/deepseek-v4.1-flash-1214", name: "DeepSeek 1214, Cloudflare", from: "cloudflare" },
	{ id: "deepseek-flash", name: "DeepSeek Flash, own key", from: "deepseek" },
	{ id: "gpt-6-luna", name: "GPT-6 Luna, fast mode", from: "chatgpt" },
] as const;
export type Answerer = (typeof ANSWERERS)[number];
export const THINKING = ["none", "low"] as const;

/** What Codex uses: models on a ChatGPT plan. */
export const CHATGPT = "https://chatgpt.com/backend-api/codex";
const MAX_MS = 60_000;

export interface Turn {
	role: "user" | "assistant";
	text: string;
}
export interface Wanted {
	name: string;
	thinking: (typeof THINKING)[number];
	timeZone: string;
	/** What was said to the assistant and what it answered, the request last. */
	turns: Turn[];
	/** Whether they stopped in the middle of it and said nothing more. */
	silent: boolean;
}

const instructions = ({ name, timeZone, silent }: Wanted) =>
	[
		`You are ${name}, a voice assistant. Answer like in a conversation: one to three short sentences in the user's language, without lists or Markdown. It is read aloud.`,
		"What the user says was written down by a machine and may be misheard; Arabic letters are Persian. An answer of yours that ends in — was interrupted: they heard only that much of it. You can't do anything on their devices yet or look anything up: say so only if they ask for that, not after an answer you know.",
		`It is ${new Date().toLocaleString("en-GB", { timeZone, dateStyle: "full", timeStyle: "short" })}.`,
		...(silent ? ["They stopped in the middle of what they said last and have been silent for 10 seconds. Answer if it is clear what they want; otherwise ask in a few words whether they are still there."] : []),
	].join("\n");

/** The answer, piece by piece. `login`: whose account it is on; no headers on Cloudflare. */
export async function* answer(env: AppEnv, model: Answerer, wanted: Wanted, login: Login, stop: AbortSignal): AsyncGenerator<string> {
	const signal = AbortSignal.any([stop, AbortSignal.timeout(MAX_MS)]);
	const ask = async (url: string, headers: Record<string, string>, body: object) => {
		const r = await askWith(login, (account) => fetch(url, { method: "POST", signal, headers: { ...account, ...headers, "content-type": "application/json", accept: "text/event-stream" }, body: JSON.stringify({ model: model.id, stream: true, ...body }) }));
		if (!r.ok || !r.body) throw new Error(why(r.status, await r.text()));
		return events(r.body);
	};
	if (model.from !== "chatgpt") {
		const messages = [{ role: "system", content: instructions(wanted) }, ...wanted.turns.map(({ role, text }) => ({ role, content: text }))];
		const asked = { messages, max_tokens: 2000, reasoning_effort: wanted.thinking };
		const said =
			model.from === "cloudflare"
				? events((await env.AI.run(model.id as keyof AiModels, { ...asked, stream: true } as never, { signal })) as unknown as ReadableStream<Uint8Array>)
				: await ask(`${DEEPSEEK}/chat/completions`, {}, { ...asked, thinking: { type: wanted.thinking === "none" ? "disabled" : "enabled" } });
		for await (const e of said) {
			const text = e.choices?.[0]?.delta?.content;
			if (text) yield text;
		}
		return;
	}
	const id = crypto.randomUUID();
	const input = wanted.turns.map(({ role, text }) => ({ type: "message", role, content: [{ type: role === "user" ? "input_text" : "output_text", text }] }));
	const asked = { instructions: instructions(wanted), input, reasoning: { effort: wanted.thinking }, service_tier: "priority", prompt_cache_key: id, store: false };
	for await (const e of await ask(`${CHATGPT}/responses`, { originator: "coco_assistant", "session-id": id, "thread-id": id }, asked)) {
		if (e.type === "response.output_text.delta") yield e.delta;
		else if (e.type === "response.completed") return;
		else if (e.type === "response.failed" || e.type === "error") throw new Error(e.response?.error?.message ?? e.message ?? "The model failed");
	}
	throw new Error("The answer ended early");
}

export function why(status: number, body: string): string {
	if (body.includes("usage_limit_reached")) return "Your ChatGPT plan's limit is used up for now";
	if (status === 402) return "There is no credit left on this account";
	let said: string | undefined;
	try {
		const { error, detail } = JSON.parse(body);
		said = error?.message ?? (typeof detail === "string" ? detail : undefined);
	} catch {}
	return said ?? `The model's service answered ${status}`;
}
