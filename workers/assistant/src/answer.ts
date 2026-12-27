// What answers: a language model on the user's own account, asked only for what was said to the assistant.
import { events } from "./sse";

export const ANSWERERS = [
	{ id: "deepseek-flash", name: "DeepSeek Flash", from: "deepseek" },
	{ id: "gpt-6-luna", name: "GPT-6 Luna, fast mode", from: "chatgpt" },
] as const;
export type Answerer = (typeof ANSWERERS)[number];
export const THINKING = ["none", "low"] as const;

const DEEPSEEK = "https://api.deepseek.com";
const CHATGPT = "https://chatgpt.com/backend-api/codex/responses";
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
}

const instructions = ({ name, timeZone }: Wanted) =>
	[
		`You are ${name}, a voice assistant. Answer like in a conversation: one to three short sentences in the user's language, without lists or Markdown.`,
		"What the user says was written down by a machine and may be misheard. You can't do anything on their devices yet or look anything up: say so if they ask for it.",
		`It is ${new Date().toLocaleString("en-GB", { timeZone, dateStyle: "full", timeStyle: "short" })}.`,
	].join("\n");

export const isDeepSeekKey = async (key: string): Promise<boolean> => {
	const r = await fetch(`${DEEPSEEK}/models`, { headers: { authorization: `Bearer ${key}` }, signal: AbortSignal.timeout(10_000) });
	if (r.ok || r.status === 401) return r.ok;
	throw new Error(`DeepSeek answered ${r.status}`);
};

/** The answer, piece by piece. `login`: the headers that say whose account it is on. */
export async function* answer(model: Answerer, wanted: Wanted, login: Record<string, string>, stop: AbortSignal): AsyncGenerator<string> {
	const signal = AbortSignal.any([stop, AbortSignal.timeout(MAX_MS)]);
	const ask = async (url: string, headers: Record<string, string>, body: object) => {
		const r = await fetch(url, { method: "POST", signal, headers: { ...login, ...headers, "content-type": "application/json", accept: "text/event-stream" }, body: JSON.stringify({ model: model.id, stream: true, ...body }) });
		if (!r.ok || !r.body) throw new Error(why(r.status, await r.text()));
		return events(r.body);
	};
	if (model.from === "deepseek") {
		const messages = [{ role: "system", content: instructions(wanted) }, ...wanted.turns.map(({ role, text }) => ({ role, content: text }))];
		const thinking = wanted.thinking === "none" ? { thinking: { type: "disabled" } } : { thinking: { type: "enabled" }, reasoning_effort: wanted.thinking };
		for await (const e of await ask(`${DEEPSEEK}/chat/completions`, {}, { messages, max_tokens: 2000, ...thinking })) {
			const text = e.choices?.[0]?.delta?.content;
			if (text) yield text;
		}
		return;
	}
	const id = crypto.randomUUID();
	const input = wanted.turns.map(({ role, text }) => ({ type: "message", role, content: [{ type: role === "user" ? "input_text" : "output_text", text }] }));
	const asked = { instructions: instructions(wanted), input, reasoning: { effort: wanted.thinking }, service_tier: "priority", prompt_cache_key: id, store: false };
	for await (const e of await ask(CHATGPT, { originator: "coco_assistant", "session-id": id, "thread-id": id }, asked)) {
		if (e.type === "response.output_text.delta") yield e.delta;
		else if (e.type === "response.completed") return;
		else if (e.type === "response.failed" || e.type === "error") throw new Error(e.response?.error?.message ?? e.message ?? "The model failed");
	}
	throw new Error("The answer ended early");
}

function why(status: number, body: string): string {
	if (body.includes("usage_limit_reached")) return "Your ChatGPT plan's limit is used up for now";
	if (status === 402) return "There is no credit left on this account";
	let said: string | undefined;
	try {
		const { error, detail } = JSON.parse(body);
		said = error?.message ?? (typeof detail === "string" ? detail : undefined);
	} catch {}
	return said ?? `The model's service answered ${status}`;
}
