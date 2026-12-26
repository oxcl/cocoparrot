// The text model on the user's ChatGPT plan: it answers what needs an answer. It can use a phone that only pretends.
import { OpenAiError } from "./lib";
import { events } from "./sse";

export interface Turn {
	role: "user" | "assistant";
	text: string;
}
export type Effort = "none" | "low" | "medium" | "high";
export const EFFORTS: readonly Effort[] = ["none", "low", "medium", "high"];

const URL = "https://chatgpt.com/backend-api/codex/responses";
const MAX_STEPS = 8;
const MAX_MS = 60_000;
type Item = { type: string; [key: string]: unknown };

export interface Wanted {
	model: string;
	effort: Effort;
	/** Who Coco should be, in the user's words; empty for the usual one. */
	character: string;
	timeZone: string;
	/** Everything said, the request last. */
	turns: Turn[];
	apps: string[];
	screen: Record<string, string>;
}

const string = { type: "string" };
const number = { type: "integer" };
const TOOLS: Record<string, { about: string; takes: Record<string, object> }> = {
	open_app: { about: "Opens an app.", takes: { name: string } },
	flashlight: { about: "Turns the flashlight on or off.", takes: { on: { type: "boolean" } } },
	camera: { about: "Opens the camera.", takes: { mode: { ...string, enum: ["photo", "selfie", "video"] } } },
	timer: { about: "Starts a timer.", takes: { seconds: number, label: string } },
	alarm: { about: "Sets an alarm or a reminder.", takes: { at: { ...string, description: "The local date and time, YYYY-MM-DDTHH:MM" }, title: string } },
	volume: { about: "Sets how loud music and videos are.", takes: { percent: number } },
	send_message: { about: "Sends a message to someone.", takes: { app: string, to: string, text: string } },
	tap: { about: "Presses an element of the screen, by its number.", takes: { element: number } },
	close: { about: "Ends the conversation, when the user says goodbye.", takes: {} },
};

const instructions = ({ character, timeZone, apps, screen }: Wanted) =>
	[
		character || "You are Coco, the assistant on the user's phone. You are warm and to the point. If you don't know something, say so.",
		"The user talks with you, and a voice reads your answer aloud: one to three short spoken sentences in the user's language, without lists, headings, Markdown or emoji.",
		"What you are given was heard by a machine and may be misheard: take what makes sense. When all that was asked for is done and the user can see it for themselves, write nothing at all: no confirmation. Never announce what you are about to do. Write nothing either if it plainly wasn't said to you. You have no internet.",
		`The apps on the phone: ${apps.join(", ") || "unknown"}.`,
		...(Object.keys(screen).length ? [`On the screen, by number: ${JSON.stringify(screen)}`] : []),
		`It is ${new Date().toLocaleString("en-GB", { timeZone, dateStyle: "full", timeStyle: "short" })}.`,
	].join("\n\n");

/** Answers sentence by sentence, and tells what it would do on a phone. */
export async function think(wanted: Wanted, login: Record<string, string>, on: { say: (sentence: string) => void; does: (tool: string, args: object) => void }, stop: AbortSignal): Promise<void> {
	const signal = AbortSignal.any([stop, AbortSignal.timeout(MAX_MS)]);
	const id = crypto.randomUUID();
	const input: Item[] = wanted.turns.map(({ role, text }) => ({ type: "message", role, content: [{ type: role === "user" ? "input_text" : "output_text", text }] }));
	const body = {
		model: wanted.model,
		instructions: instructions(wanted),
		tools: Object.entries(TOOLS).map(([name, { about, takes }]) => ({ type: "function", name, description: about, parameters: { type: "object", properties: takes, required: Object.keys(takes), additionalProperties: false }, strict: false })),
		tool_choice: "auto",
		parallel_tool_calls: true,
		reasoning: { effort: wanted.effort },
		include: ["reasoning.encrypted_content"],
		prompt_cache_key: id,
		store: false,
		stream: true,
	};
	for (let step = 0; step < MAX_STEPS; step++) {
		const r = await fetch(URL, { method: "POST", signal, headers: { ...login, originator: "coco_assistant", "content-type": "application/json", accept: "text/event-stream", "session-id": id, "thread-id": id }, body: JSON.stringify({ ...body, input }) });
		if (!r.ok || !r.body) throw OpenAiError.refused(r.status, await r.text());
		const calls = [];
		for (const item of await answer(r.body, on.say)) {
			input.push(item);
			if (item.type !== "function_call") continue;
			on.does(String(item.name), JSON.parse(String(item.arguments) || "{}"));
			calls.push({ type: "function_call_output", call_id: item.call_id, output: "Done" });
		}
		if (!calls.length) return;
		input.push(...calls);
	}
	throw new Error("Too many steps");
}

async function answer(body: ReadableStream<Uint8Array>, say: (sentence: string) => void): Promise<Item[]> {
	const items: Item[] = [];
	let text = "";
	let aloud = true;
	const flush = () => {
		if (aloud && text.trim()) say(text.trim());
		text = "";
	};
	for await (const e of events(body)) {
		if (e.type === "response.output_item.added" && e.item.type === "message") aloud = e.item.phase !== "commentary";
		else if (e.type === "response.output_text.delta") {
			text += e.delta;
			// Whole sentences go out at once, so that the voice can begin before the answer is complete.
			if (text.length > 20 && /[.!?؟։]\s*$/.test(text)) flush();
		} else if (e.type === "response.output_item.done") {
			flush();
			const { id: _, ...item } = e.item; // nothing is stored at OpenAI, so ids mean nothing there
			items.push(item);
		} else if (e.type === "response.completed") return items;
		else if (e.type === "response.failed" || e.type === "error") throw new Error(e.response?.error?.message ?? e.message ?? "The model failed");
	}
	throw new Error("The answer ended early");
}
