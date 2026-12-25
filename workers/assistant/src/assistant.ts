import { DurableObject } from "cloudflare:workers";
import { Agent, type Channel } from "./agent";
import { appsOf, offeredBy } from "./apps";
import { ChatGpt } from "./chatgpt";
import { CHATGPT, OpenAiError, ORIGINATOR, type AppEnv } from "./lib";
import { phoneTools, plain, quickAction, type Action, type Outcome } from "./phone";
import { dictate } from "./simple";
import { sessionFor, type Choices } from "./voice";

/** The largest text OpenAI takes in one context message (CONTEXT_APPEND_MAX_BYTES in Codex). */
const MAX_CONTEXT_BYTES = 500;
const HEARTBEAT_MS = 10_000;
/** How long a phone may take to say what came of an action. */
const OUTCOME_MS = 8000;
/** A longer sentence isn't said the same way again. */
const MAX_LEARNED_WORDS = 7;
const encoder = new TextEncoder();

/** What the phone asks for: its WebRTC offer, how the voice should be, and whether it is locked. */
export type CallRequest = Choices & { sdp: string; locked?: unknown };
/** `userId`: whose apps the assistant uses. Said by the worker that has signed them in, never by the phone. */
export type OwnedCall = CallRequest & { userId: number };

/** One running call: the stream to the phone, OpenAI's control socket and the text model behind the voice. The audio itself goes phone ↔ OpenAI. */
interface Call {
	phone: ReadableStreamDefaultController<Uint8Array>;
	control?: WebSocket;
	agent?: Agent;
	/** Said since the last hand-over. */
	transcript: string[];
	/** What the user is saying right now, as far as it was heard. */
	hearing: string;
	/** The command of the user's latest sentence that was carried out at once. */
	quick?: Promise<Outcome>;
	/** The one sentence that the text model is working on; undefined if there were more. */
	sentence?: string;
	heartbeat: ReturnType<typeof setInterval>;
	ended: boolean;
}

/** A user's assistant: their ChatGPT login and at most one call. */
export class Assistant extends DurableObject<AppEnv> {
	#chatgpt = new ChatGpt(this.ctx.storage);
	#call: Call | undefined;
	/** Actions that the phone hasn't reported on yet. */
	#acting = new Map<string, (o: Outcome) => void>();

	async connected() {
		return this.#chatgpt.connected();
	}
	async startLogin() {
		return this.#chatgpt.connect();
	}
	async pollLogin() {
		return this.#chatgpt.poll();
	}
	async disconnect(): Promise<void> {
		this.#end(this.#call);
		await this.#chatgpt.disconnect();
	}

	/** What came of the action `id` that the phone was told to do. */
	outcome(id: string): Promise<Outcome> {
		return new Promise((resolve) => {
			const end = (o: Outcome) => {
				clearTimeout(late);
				this.#acting.delete(id);
				resolve(o);
			};
			const late = setTimeout(() => end({ ok: false, text: "The phone hasn't said whether it worked. It may be waiting for the user to unlock it" }), OUTCOME_MS);
			this.#acting.set(id, end);
		});
	}
	async report(id: string, outcome: Outcome): Promise<void> {
		this.#acting.get(id)?.(outcome);
	}

	/** Writes down a recording; undefined when that fails, for whatever reason. */
	async dictate(recording: ArrayBuffer): Promise<string | undefined> {
		try {
			return await dictate(await this.#chatgpt.headers(), new Blob([recording]));
		} catch (e) {
			console.error("dictation", e);
			return undefined;
		}
	}

	/** Starts a call. The answer is a stream of JSON lines that lasts as long as the call; closing it hangs up. */
	override async fetch(request: Request): Promise<Response> {
		const wanted = await request.json<OwnedCall>();
		this.#end(this.#call); // another phone, or the same one again
		let call!: Call;
		const body = new ReadableStream<Uint8Array>({
			start: (phone) => {
				// The empty line finds out about a phone that left without saying so.
				call = { phone, ended: false, transcript: [], hearing: "", heartbeat: setInterval(() => this.#send(call, "\n"), HEARTBEAT_MS) };
			},
			cancel: () => this.#end(call),
		});
		this.#call = call;
		this.ctx.waitUntil(this.#start(call, wanted).catch((e: unknown) => this.#fail(call, e)));
		return new Response(body, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store, no-transform" } });
	}

	async #start(call: Call, { sdp: offer, userId, locked: said, ...choices }: OwnedCall): Promise<void> {
		const id = crypto.randomUUID();
		const locked = said !== false; // a phone that doesn't say counts as locked
		const apps = locked ? [] : appsOf(this.env);
		// The apps are asked now, so that the first hand-over needn't wait for them.
		call.agent = new Agent(this.env.AGENT_MODEL, id, () => this.#chatgpt.headers(), Promise.all([phoneTools((action, always) => this.#act(call, action, always ? call.sentence : undefined)), ...apps.map((a) => offeredBy(a, userId))]), choices.timeZone);
		const headers = {
			...(await this.#chatgpt.headers()),
			originator: ORIGINATOR,
			"openai-alpha": "quicksilver=v2",
			"session-id": id,
			"thread-id": id,
			"x-session-id": id,
			"voice-session-id": crypto.randomUUID(),
		};
		const r = await fetch(`${CHATGPT}/realtime/calls?intent=quicksilver&architecture=avas`, {
			method: "POST",
			headers: { ...headers, "content-type": "application/json" },
			body: JSON.stringify({ sdp: offer, session: sessionFor(this.env.VOICE_MODEL, choices, { apps: apps.map((a) => a.title), locked }) }),
		});
		const sdp = await r.text();
		if (!r.ok) throw OpenAiError.refused("the call", r.status, sdp);
		const callId = r.headers.get("location")?.split("?")[0]?.split("/").pop();
		if (!callId) throw new Error("OpenAI's answer has no call id");
		this.#tell(call, { type: "answer", sdp }); // at once: the phone connects while we join
		const control = await joinCall(callId, headers);
		control.accept();
		call.control = control;
		if (call.ended) return hangUp(call); // meanwhile
		control.addEventListener("message", (m) => this.#onEvent(call, JSON.parse(String(m.data))));
		control.addEventListener("close", () => this.#end(call));
	}

	#onEvent(call: Call, e: any): void {
		switch (e.type) {
			case "input_transcript.added":
			case "output_transcript.added":
				if (!e.item?.text) break;
				if (e.type === "input_transcript.added") {
					if (!call.hearing) call.quick = undefined; // a new sentence
					call.hearing += e.item.text;
					this.#quickly(call, call.hearing, false);
				}
				this.#tell(call, { type: "speaking", role: e.type.startsWith("input") ? "user" : "assistant", text: e.item.text });
				break;
			case "turn.done":
				if (e.turn?.transcript) call.transcript.push(`${e.turn.role}: ${e.turn.transcript}`);
				if (e.turn?.role === "user") {
					this.#quickly(call, e.turn.transcript ?? "", true);
					call.hearing = "";
				}
				if (e.turn) this.#tell(call, { type: "said", role: e.turn.role === "user" ? "user" : "assistant", text: e.turn.transcript ?? "" });
				break;
			case "delegation.created":
				if (e.item?.target !== "client") break;
				this.ctx.waitUntil(this.#work(call, e.item));
				break;
			case "error":
				this.#fail(call, new Error(`The voice service failed: ${JSON.stringify(e.error)}`));
		}
	}

	/** Tells the phone to do something, and to do it by itself whenever it hears the sentence `learn`. */
	#act(call: Call, action: Action, learn?: string): Promise<Outcome> {
		const id = crypto.randomUUID();
		const outcome = this.outcome(id);
		this.#tell(call, { type: "do", id, action, learn });
		return outcome;
	}

	/** Does what the user says at once if it is a plain command, before any model has thought about it. */
	#quickly(call: Call, text: string, finished: boolean): void {
		if (call.quick) return;
		const action = quickAction(text, finished);
		if (!action) return;
		call.quick = this.#act(call, action);
		this.ctx.waitUntil(call.quick.then((o) => void (o.ok && call.transcript.push(`(the phone has done this: ${o.text})`))));
	}

	/** Gives the agent what the voice handed over, and the voice what the agent answers. */
	async #work(call: Call, item: any): Promise<void> {
		const wanted = (item.content ?? []).filter((c: any) => c.type === "input_text").map((c: any) => c.text).join("");
		const say = (text: string, channel: Channel) => {
			if (call.control?.readyState !== WebSocket.OPEN) return;
			for (const part of split(text)) call.control.send(JSON.stringify({ type: "delegation.context.append", delegation_item_id: item.id, channel, content: [{ type: "input_text", text: part }] }));
		};
		this.#quickly(call, wanted, true);
		const quick = await call.quick;
		call.quick = undefined;
		if (quick?.ok) return say(`Done: ${quick.text}`, "speakable");
		const users = call.transcript.filter((l) => l.startsWith("user: ")).map((l) => plain(l.slice(6)));
		call.sentence = users.length === 1 && users[0]!.split(" ").length <= MAX_LEARNED_WORDS && users[0] ? users[0] : undefined;
		const said = call.transcript.splice(0).join("\n");
		await call.agent!.run(JSON.stringify({ request: wanted, conversation: said }), say);
	}

	#tell(call: Call, message: object): void {
		this.#send(call, `${JSON.stringify(message)}\n`);
	}

	#send(call: Call, text: string): void {
		if (!call.ended) call.phone.enqueue(encoder.encode(text));
	}

	#fail(call: Call, e: unknown): void {
		console.error("call", e);
		this.#tell(call, OpenAiError.event(e));
		this.#end(call);
	}

	#end(call: Call | undefined): void {
		if (!call || call.ended) return;
		call.ended = true;
		if (this.#call === call) this.#call = undefined;
		clearInterval(call.heartbeat);
		call.agent?.stop();
		hangUp(call);
		try {
			call.phone.close();
		} catch {
			// The phone left first.
		}
	}
}

function hangUp({ control }: Call): void {
	if (control?.readyState !== WebSocket.OPEN) return;
	control.send(JSON.stringify({ type: "session.close" }));
	control.close(1000);
}

/** Joins a call's control socket. It can take a moment to exist. */
async function joinCall(callId: string, headers: Record<string, string>): Promise<WebSocket> {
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
export function split(text: string, max = MAX_CONTEXT_BYTES): string[] {
	const encoder = new TextEncoder();
	const parts: string[] = [];
	let part = "";
	let size = 0;
	for (const ch of text) {
		const bytes = encoder.encode(ch).length;
		if (size + bytes > max) {
			parts.push(part);
			part = "";
			size = 0;
		}
		part += ch;
		size += bytes;
	}
	return part ? [...parts, part] : parts;
}
