import type { Offered } from "./apps";
import { CHATGPT, OpenAiError, ORIGINATOR } from "./lib";
import { events } from "./sse";
import { agentInstructions } from "./voice";

/** How the voice treats a text: `speakable` is said, `commentary` is background it may mention. */
export type Channel = "speakable" | "commentary";
export type Say = (text: string, channel: Channel) => void;
type Item = { type: string; [key: string]: unknown };

const MAX_STEPS = 12;
/** Nobody waits longer on a call. */
const MAX_MS = 50_000;

/** The text model that does what the voice hands over: a tool loop on the user's ChatGPT plan, remembering the call so far. */
export class Agent {
	#history: Item[] = [];
	#stop = new AbortController();
	#last: Promise<void> = Promise.resolve();

	constructor(
		private readonly model: string,
		private readonly id: string,
		private readonly headers: () => Promise<Record<string, string>>,
		private readonly apps: Promise<Offered[]>,
		private readonly timeZone: unknown,
	) {}

	/** Does one request. A newer one stops it, and goes on from what was done until then. */
	run(request: string, say: Say): Promise<void> {
		this.stop();
		const stop = (this.#stop = new AbortController());
		this.#last = this.#last.then(async () => {
			this.#history.push({ type: "message", role: "user", content: [{ type: "input_text", text: request }] });
			try {
				await this.#work((text, channel) => stop.signal.aborted || say(text, channel), AbortSignal.any([stop.signal, AbortSignal.timeout(MAX_MS)]));
			} catch (e) {
				if (stop.signal.aborted) return;
				console.error("agent", e);
				say("This failed because of a technical problem, or took too long.", "speakable");
			}
		});
		return this.#last;
	}

	stop(): void {
		this.#stop.abort();
	}

	async #work(say: Say, signal: AbortSignal): Promise<void> {
		const apps = await this.apps;
		const tools = new Map(apps.flatMap((a) => a.tools).map((t) => [t.name, t]));
		const instructions = agentInstructions(apps.map((a) => a.about), this.timeZone);
		for (let step = 0; step < MAX_STEPS; step++) {
			signal.throwIfAborted();
			const items = await this.#respond(instructions, [...tools.values()], say, signal);
			this.#history.push(...items);
			// Every call gets its output, whatever happens: the model must know what was done, and OpenAI refuses a call without one.
			const outputs = items.filter((i) => i.type === "function_call").map(async ({ call_id, name, arguments: args }) => {
				let output: string;
				try {
					const tool = tools.get(String(name));
					if (signal.aborted) output = "Not done: stopped before it began";
					else output = tool ? await tool.call(JSON.parse(String(args) || "{}")) : `There is no tool ${name}`;
				} catch (e) {
					output = (e as Error).name === "TimeoutError" ? "No answer in time. It may have been done or not: look before you try again" : `Failed: ${(e as Error).message}`;
				}
				return { type: "function_call_output", call_id, output };
			});
			if (!outputs.length) return;
			this.#history.push(...(await Promise.all(outputs)));
		}
		throw new Error("Too many steps");
	}

	async #respond(instructions: string, tools: Offered["tools"], say: Say, signal: AbortSignal): Promise<Item[]> {
		const r = await fetch(`${CHATGPT}/responses`, {
			method: "POST",
			signal,
			headers: { ...(await this.headers()), originator: ORIGINATOR, "content-type": "application/json", accept: "text/event-stream", "session-id": this.id, "thread-id": this.id },
			body: JSON.stringify({
				model: this.model,
				instructions,
				input: this.#history,
				tools: tools.map(({ name, description, parameters }) => ({ type: "function", name, description, parameters, strict: false })),
				tool_choice: "auto",
				parallel_tool_calls: true,
				reasoning: { effort: "low" },
				include: ["reasoning.encrypted_content"],
				prompt_cache_key: this.id,
				store: false,
				stream: true,
			}),
		});
		if (!r.ok || !r.body) throw OpenAiError.refused("the agent", r.status, await r.text());
		const items: Item[] = [];
		let channel: Channel = "speakable";
		let text = "";
		const flush = () => {
			if (text.trim()) say(text, channel);
			text = "";
		};
		for await (const e of events(r.body)) {
			signal.throwIfAborted();
			if (e.type === "response.output_item.added" && e.item.type === "message") {
				channel = e.item.phase === "commentary" ? "commentary" : "speakable";
			} else if (e.type === "response.output_text.delta") {
				text += e.delta;
				// Whole sentences go out at once, so the voice can start before the answer is complete.
				if (text.length > 40 && /[.!?؟։]\s*$/.test(text)) flush();
			} else if (e.type === "response.output_item.done") {
				flush();
				const { id: _, ...item } = e.item; // nothing is stored at OpenAI, so ids mean nothing there
				items.push(item);
			} else if (e.type === "response.completed") {
				return items;
			} else if (e.type === "response.failed" || e.type === "error") {
				throw new Error(e.response?.error?.message ?? e.message ?? "The model failed");
			}
		}
		throw new Error("The answer ended early");
	}
}
