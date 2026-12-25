import type { Offered, ToolOutput } from "./apps";
import { CHATGPT, OpenAiError, ORIGINATOR } from "./lib";
import { events } from "./sse";

/** How the voice treats a text: `speakable` is said, `commentary` is background it may mention. */
export type Channel = "speakable" | "commentary";
export type Say = (text: string, channel: Channel) => void;
type Item = { type: string; [key: string]: unknown };

/** Using an app takes a step for every tap. */
const MAX_STEPS = 50;
const MAX_MS = 300_000;

/** One message, as the model takes it. */
export const message = (role: "user" | "assistant", text: string): Item => ({ type: "message", role, content: [{ type: role === "user" ? "input_text" : "output_text", text }] });

interface Job {
	model: string;
	id: string;
	headers: () => Promise<Record<string, string>>;
	apps?: Promise<Offered[]>;
	/** What the model is told, given what the apps say about themselves. */
	instructions: (apps: string[]) => string;
	/** What was said before. */
	history?: Item[];
	/** How long the model may take for one step. */
	maxMs: number;
	/** Texts come as they are written, letter by letter; otherwise in whole sentences, for a voice. */
	flowing?: true;
}

/** The text model: a tool loop on the user's ChatGPT plan. It does what the voice hands over, and answers in the chat. It remembers what it did before. */
export class Agent {
	#history: Item[];
	#stop = new AbortController();
	#last: Promise<unknown> = Promise.resolve();
	/** Something was already said in this request: what follows is a new paragraph. */
	#spoke = false;

	constructor(private readonly job: Job) {
		this.#history = [...(job.history ?? [])];
	}

	/** Does one request, or throws. A newer one stops it (the answer is then false), and goes on from what was done until then. */
	run(request: string, say: Say): Promise<boolean> {
		this.stop();
		const stop = (this.#stop = new AbortController());
		this.#spoke = false;
		const work = this.#last.catch(() => {}).then(async () => {
			this.#history.push(message("user", request));
			try {
				await this.#work((text, channel) => stop.signal.aborted || say(text, channel), AbortSignal.any([stop.signal, AbortSignal.timeout(MAX_MS)]));
			} catch (e) {
				if (!stop.signal.aborted) throw e;
			}
			return !stop.signal.aborted;
		});
		this.#last = work;
		return work;
	}

	stop(): void {
		this.#stop.abort();
	}

	async #work(say: Say, signal: AbortSignal): Promise<void> {
		const apps = (await this.job.apps) ?? [];
		const tools = new Map(apps.flatMap((a) => a.tools).map((t) => [t.name, t]));
		const instructions = this.job.instructions(apps.map((a) => a.about));
		for (let step = 0; step < MAX_STEPS; step++) {
			signal.throwIfAborted();
			const items = await this.#respond(instructions, [...tools.values()], say, signal);
			this.#history.push(...items);
			// Every call gets its output, whatever happens: the model must know what was done, and OpenAI refuses a call without one.
			const outputs = items.filter((i) => i.type === "function_call").map(async ({ call_id, name, arguments: args }) => {
				let output: ToolOutput;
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
			const done = await Promise.all(outputs);
			if (done.some((o) => typeof o.output !== "string")) this.#forgetPictures();
			this.#history.push(...done);
		}
		throw new Error("Too many steps");
	}

	/** Only the newest picture of the screen is worth its size. */
	#forgetPictures(): void {
		for (const item of this.#history) if (item.type === "function_call_output" && Array.isArray(item.output)) item.output = (item.output as Exclude<ToolOutput, string>).map((c) => (c.type === "input_text" ? c.text : "(an earlier picture)")).join("\n");
	}

	async #respond(instructions: string, tools: Offered["tools"], say: Say, signal: AbortSignal): Promise<Item[]> {
		const { model, id, headers, flowing, maxMs } = this.job;
		signal = AbortSignal.any([signal, AbortSignal.timeout(maxMs)]);
		const r = await fetch(`${CHATGPT}/responses`, {
			method: "POST",
			signal,
			headers: { ...(await headers()), originator: ORIGINATOR, "content-type": "application/json", accept: "text/event-stream", "session-id": id, "thread-id": id },
			body: JSON.stringify({
				model,
				instructions,
				input: this.#history,
				tools: tools.map(({ name, description, parameters }) => ({ type: "function", name, description, parameters, strict: false })),
				tool_choice: "auto",
				parallel_tool_calls: true,
				reasoning: { effort: "low" },
				include: ["reasoning.encrypted_content"],
				prompt_cache_key: id,
				store: false,
				stream: true,
			}),
		});
		if (!r.ok || !r.body) throw OpenAiError.refused("the agent", r.status, await r.text());
		const items: Item[] = [];
		let channel: Channel = "speakable";
		let text = "";
		const flush = () => {
			if (flowing ? text : text.trim()) {
				say(text, channel);
				if (channel === "speakable") this.#spoke = true;
			}
			text = "";
		};
		for await (const e of events(r.body)) {
			signal.throwIfAborted();
			if (e.type === "response.output_item.added" && e.item.type === "message") {
				channel = e.item.phase === "commentary" ? "commentary" : "speakable";
				if (flowing && this.#spoke && channel === "speakable") text = "\n\n";
			} else if (e.type === "response.output_text.delta") {
				text += e.delta;
				// Whole sentences go out at once, so the voice can start before the answer is complete.
				if (flowing || (text.length > 40 && /[.!?؟։]\s*$/.test(text))) flush();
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
