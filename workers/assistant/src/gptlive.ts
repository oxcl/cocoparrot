// GPT Live on the user's ChatGPT plan, the way Codex calls it: one model that hears, decides, thinks and speaks. The sound goes straight between the
// page and OpenAI; here the call is begun, and what is said in it is followed.
import { answer, ANSWERERS, CHATGPT, why, type Turn } from "./answer";
import type { AppEnv } from "./lib";
import { askWith, type Login } from "./services";

export const GPT_LIVE = { id: "gpt-live-1.1-codex", name: "GPT Live, all by itself" };
/** Does what GPT Live hands over. */
const HELPER = ANSWERERS.find((a) => a.from === "chatgpt")!;
/** The largest text OpenAI takes in one message to a call (CONTEXT_APPEND_MAX_BYTES in Codex). */
const MAX_CONTEXT_BYTES = 500;
const HEARTBEAT_MS = 10_000;

export interface Call {
	name: string;
	timeZone: string;
	/** The page's WebRTC offer. */
	sdp: string;
	login: Login;
}

const instructions = ({ name, timeZone }: Call) =>
	[
		`You are ${name}, a voice assistant, and never introduce yourself as ChatGPT. Talk like in a conversation: one to three short sentences, in the language the user speaks. That is English, Persian, Armenian, German or Russian.`,
		"Other people may be talking around the user. Only the clearest, closest voice is the user. If something isn't plainly said to you, stay silent. If the user hums, hesitates or is still looking for words, let them finish.",
		"You may be told that you were interrupted, and how much the user heard: don't mention that, and don't repeat or finish the old answer unless they ask.",
		"You have no internet and can't do anything on the user's devices yet: say so only if they ask for that. What needs careful thinking you hand over to your agent, without announcing it, and never invent its result.",
		`It is ${new Date().toLocaleString("en-GB", { timeZone, dateStyle: "full", timeStyle: "short" })}.`,
	].join("\n");

/** Begins a call. Its stream of JSON lines lasts as long as the call: { sdp }, then { role, text } for each piece that is said and { role, whole } at
 *  the end of a turn, { failed }. Whoever closes it hangs up. `heard(text)`: the user interrupted it, and heard only that of its answer. */
export function callGptLive(env: AppEnv, call: Call): { stream: ReadableStream<Uint8Array>; heard: (text: string) => void; end: () => void } {
	const encoder = new TextEncoder();
	const stop = new AbortController();
	const turns: Turn[] = [];
	let speaking = false;
	/** What was heard of the answer it is giving, if that was interrupted. */
	let cut: string | undefined;
	let page: ReadableByteStreamController;
	let control: WebSocket | undefined;
	let helping: AbortController | undefined;
	const send = (text: string) => void (stop.signal.aborted || page.enqueue(encoder.encode(text)));
	const tell = (message: object) => send(`${JSON.stringify(message)}\n`);
	// The empty line finds out about a page that left without saying so.
	const heartbeat = setInterval(send, HEARTBEAT_MS, "\n");

	const hangUp = () => {
		if (control?.readyState !== WebSocket.OPEN) return;
		control.send(JSON.stringify({ type: "session.close" }));
		control.close(1000);
	};
	const end = () => {
		if (stop.signal.aborted) return;
		stop.abort();
		clearInterval(heartbeat);
		hangUp();
		try {
			page.close();
		} catch {
			// The page left first.
		}
	};
	const fail = (e: unknown) => {
		if (stop.signal.aborted) return;
		console.error("gpt live", e);
		tell({ failed: (e instanceof Error ? e.message : String(e)).slice(0, 300) });
		end();
	};

	/** Has the text model do what the voice handed over; its sentences are spoken as they come. A newer request takes the place of the last. */
	const help = async (item: any) => {
		helping?.abort();
		const now = (helping = new AbortController());
		const signal = AbortSignal.any([stop.signal, now.signal]);
		const say = (text: string) => {
			if (signal.aborted || control?.readyState !== WebSocket.OPEN) return;
			for (const part of split(text)) control.send(JSON.stringify({ type: "delegation.context.append", delegation_item_id: item.id, channel: "speakable", content: [{ type: "input_text", text: part }] }));
		};
		const text = (item.content ?? []).filter((c: any) => c.type === "input_text").map((c: any) => c.text).join("");
		try {
			let sentence = "";
			for await (const piece of answer(env, HELPER, { name: call.name, timeZone: call.timeZone, thinking: "low", turns: [...turns.slice(-40), { role: "user", text }], silent: false }, call.login, signal)) {
				sentence += piece;
				if (!/[.!?؟։…]\s*$/.test(sentence)) continue;
				say(sentence);
				sentence = "";
			}
			if (sentence) say(sentence);
		} catch (e) {
			if (signal.aborted) return;
			console.error("gpt live's helper", e);
			say("This failed because of a technical problem.");
		}
	};

	const heard = (text: string) => {
		helping?.abort();
		const last = turns.at(-1);
		if (speaking) cut = `${text}—`;
		else if (last?.role === "assistant") last.text = `${text}—`;
		const told = text ? `The user interrupted you. Of your last answer they heard only: "${text}". They don't know the rest of it.` : "What you said last was not heard by the user.";
		if (control?.readyState !== WebSocket.OPEN) return;
		for (const part of split(`${told} Say no more of it, and answer what they say now.`)) control.send(JSON.stringify({ type: "session.context.append", channel: "commentary", content: [{ type: "input_text", text: part }] }));
	};

	const onEvent = (e: any) => {
		switch (e.type) {
			case "input_transcript.added":
			case "output_transcript.added":
				if (e.type === "output_transcript.added") speaking = true;
				if (e.item?.text) tell({ role: e.type.startsWith("input") ? "user" : "assistant", text: e.item.text });
				break;
			case "turn.done": {
				if (!e.turn) break;
				const role = e.turn.role === "user" ? "user" : "assistant";
				const whole = e.turn.transcript ?? "";
				if (whole) turns.push({ role, text: (role === "assistant" && cut) || whole });
				if (role === "assistant") {
					speaking = false;
					cut = undefined;
				}
				tell({ role, whole });
				break;
			}
			case "delegation.created":
				if (e.item?.target === "client") void help(e.item);
				break;
			case "error":
				// It hangs up itself if it can't go on.
				console.error("gpt live says", JSON.stringify(e.error).slice(0, 500));
		}
	};

	const begin = async () => {
		const id = crypto.randomUUID();
		const headers = { originator: "coco_assistant", "openai-alpha": "quicksilver=v2", "session-id": id, "thread-id": id, "x-session-id": id, "voice-session-id": crypto.randomUUID() };
		const told = instructions(call);
		const session = {
			model: GPT_LIVE.id,
			instructions: told,
			// OpenAI takes instructions without ever confirming them, so they also open the conversation.
			initial_items: [{ type: "message", role: "developer", content: [{ type: "input_text", text: told }] }],
			delegation: { type: "client" },
		};
		const r = await askWith(call.login, (account) => fetch(`${CHATGPT}/realtime/calls?intent=quicksilver&architecture=avas`, { method: "POST", signal: stop.signal, headers: { ...account, ...headers, "content-type": "application/json" }, body: JSON.stringify({ sdp: call.sdp, session }) }));
		const sdp = await r.text();
		if (!r.ok) {
			console.error("gpt live refused", r.status, sdp.slice(0, 500));
			throw new Error(why(r.status, sdp));
		}
		const callId = r.headers.get("location")?.split("?")[0]?.split("/").pop();
		if (!callId) throw new Error("OpenAI's answer has no call id");
		tell({ sdp }); // at once: the page connects meanwhile
		control = await join(callId, { ...call.login.headers, ...headers });
		control.accept();
		if (stop.signal.aborted) return hangUp();
		control.addEventListener("message", (m) => onEvent(JSON.parse(String(m.data))));
		control.addEventListener("close", end);
	};
	const stream = new ReadableStream({
		type: "bytes",
		start: (controller) => {
			page = controller;
			void begin().catch(fail);
		},
		cancel: end,
	});
	return { stream, heard, end };
}

/** Joins a call's control socket. It can take a moment to exist. */
async function join(callId: string, headers: Record<string, string>): Promise<WebSocket> {
	let refused = "";
	for (let attempt = 0; attempt < 7; attempt++) {
		if (attempt) await scheduler.wait(100 * 2 ** attempt);
		const r = await fetch(`https://api.openai.com/v1/live/${encodeURIComponent(callId)}`, { headers: { ...headers, upgrade: "websocket" } });
		if (r.webSocket) return r.webSocket;
		refused = `HTTP ${r.status} ${(await r.text()).slice(0, 200)}`;
	}
	throw new Error(`Couldn't join the call: ${refused}`);
}

/** Cuts a text into parts OpenAI takes, never inside a character. */
function split(text: string): string[] {
	const encoder = new TextEncoder();
	const parts = [""];
	let size = 0;
	for (const character of text) {
		const bytes = encoder.encode(character).length;
		if (size + bytes > MAX_CONTEXT_BYTES) {
			parts.push("");
			size = 0;
		}
		parts[parts.length - 1] += character;
		size += bytes;
	}
	return parts.filter(Boolean);
}
