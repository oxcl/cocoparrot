import { DurableObject } from "cloudflare:workers";
import { Agent, message, type Channel } from "./agent";
import { appsOf, offeredBy, recorded, type Offered } from "./apps";
import { ChatGpt } from "./chatgpt";
import { History, type Conversation, type Message, type Step } from "./history";
import { memoryTools, recent } from "./memory";
import { pageOf } from "./report";
import { notesFrom, NOTES_INSTRUCTIONS, transcript } from "./notes";
import { CHATGPT, OpenAiError, ORIGINATOR, type AppEnv } from "./lib";
import { asksUser, phoneTools, plain, unlockedFirst, quickAction, type Action, type Outcome } from "./phone";
import { dictate, type Turn } from "./simple";
import { agentInstructions, chatInstructions, sessionFor, type Choices } from "./voice";

/** The largest text OpenAI takes in one context message (CONTEXT_APPEND_MAX_BYTES in Codex). */
const MAX_CONTEXT_BYTES = 500;
const HEARTBEAT_MS = 10_000;
/** How long a phone may take to say what came of an action. */
const OUTCOME_MS = 8000;
/** The same where it asks the user first. */
const ASKING_MS = 50_000;
/** A longer sentence isn't said the same way again. */
const MAX_LEARNED_WORDS = 7;
/** Nobody waits longer for one step of the text model on a call. */
const CALL_MS = 50_000;
/** In writing it may take its time. */
const CHAT_MS = 180_000;
/** A conversation gets its title and summary once nothing was said for this long. */
const NOTE_AFTER_MS = 60_000;
const NOTE_MS = 60_000;
const MAX_NOTED_AT_ONCE = 5;
/** How much of a long conversation the text model and the voice still know when it goes on; the text model can look up the rest. */
const MAX_BEFORE_CHARS = 100_000;
const MAX_BEFORE_CALL_CHARS = 6000;
const encoder = new TextEncoder();

/** What the phone asks for: the `conversation` this belongs to (a UUID that the phone makes for a new one), its WebRTC offer, how the voice should be, and whether it is locked. */
export type CallRequest = Choices & { conversation: string; sdp: string; locked?: unknown };
/** `userId`: whose apps the assistant uses. Said by the worker that has signed them in, never by the phone. */
export type OwnedCall = CallRequest & { userId: number };
/** What the user writes. The chat is a screen of the app, which the phone never shows while it is locked. */
export type ChatRequest = Choices & { conversation: string; text: string };
export type OwnedChat = ChatRequest & { userId: number };

/** One running call: the stream to the phone, OpenAI's control socket and the text model behind the voice. The audio itself goes phone ↔ OpenAI. */
interface Call {
	conversation: string;
	phone: ReadableStreamDefaultController<Uint8Array>;
	control?: WebSocket;
	agent?: Agent;
	/** Said since the last hand-over. */
	transcript: string[];
	/** What the user is saying right now, as far as it was heard. */
	hearing: string;
	/** When that began. What it led to was done after it. */
	since?: number;
	/** The command of the user's latest sentence that was carried out at once. */
	quick?: Promise<Outcome>;
	/** The one sentence that the text model is working on; undefined if there were more. */
	sentence?: string;
	/** What the voice says isn't heard: it would only confirm or announce something. Until the user speaks again, or there is an answer. */
	quiet: boolean;
	/** Requests that the text model is working on. */
	working: number;
	heartbeat: ReturnType<typeof setInterval>;
	ended: boolean;
}

/** A user's assistant: their ChatGPT login, what was said until now, and at most one call and one answer in writing at a time. */
export class Assistant extends DurableObject<AppEnv> {
	#chatgpt = new ChatGpt(this.ctx.storage);
	#history = new History(this.ctx.storage.sql);
	#call: Call | undefined;
	/** Ends the answer that is being written. */
	#writing: { conversation: string; end: () => void } | undefined;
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

	async conversations(before?: number): Promise<Conversation[]> {
		return this.#history.list(before);
	}
	async conversation(id: string): Promise<(Conversation & { messages: Message[]; steps: Step[] }) | undefined> {
		const found = this.#history.get(id);
		return found && { ...found, messages: this.#history.messages(id), steps: this.#history.steps(id) };
	}
	async picture(step: string): Promise<ArrayBuffer | undefined> {
		return this.#history.picture(step);
	}
	async addPicture(step: string, jpeg: ArrayBuffer): Promise<void> {
		this.#history.addPicture(step, jpeg);
	}
	/** Everything about one conversation, as a page to look at. */
	async page(id: string): Promise<Uint8Array<ArrayBuffer> | undefined> {
		const found = await this.conversation(id);
		return found && pageOf(found, (step) => this.#history.picture(step));
	}
	async forget(id: string): Promise<void> {
		if (this.#writing?.conversation === id) this.#writing.end();
		if (this.#call?.conversation === id) this.#end(this.#call);
		this.#history.delete(id);
	}

	/** The simple voice has heard something: keeps it, and gives what Coco has to know to answer. */
	async heard(conversation: string, text: string, { locked, timeZone }: { locked: boolean; timeZone?: unknown }): Promise<{ before: Turn[]; memory?: string }> {
		const before = this.#history.messages(conversation);
		this.#keep(conversation, "user", text);
		return { before, memory: locked ? undefined : recent(this.#history, conversation, timeZone) };
	}
	async answered(conversation: string, text: string): Promise<void> {
		this.#keep(conversation, "assistant", text);
	}

	/** Keeps what was said, and has the conversation summed up when it has come to rest. */
	#keep(conversation: string, role: Turn["role"], text: string, at?: number): number | undefined {
		if (!text.trim()) return undefined;
		const id = this.#history.add(conversation, role, text.trim(), at);
		if (id !== undefined) this.ctx.waitUntil(this.ctx.storage.setAlarm(Date.now() + NOTE_AFTER_MS));
		return id;
	}

	/** Writes the titles and summaries that are due. What fails is tried again after the next conversation. */
	override async alarm(): Promise<void> {
		for (const c of this.#history.unnoted(MAX_NOTED_AT_ONCE)) {
			try {
				let answer = "";
				const writer = new Agent({ model: this.env.AGENT_MODEL, id: crypto.randomUUID(), headers: () => this.#chatgpt.headers(), instructions: () => NOTES_INSTRUCTIONS, maxMs: NOTE_MS });
				await writer.run(transcript(this.#history.messages(c.id)), (text, channel) => void (channel === "speakable" && (answer += text)));
				const { title, summary } = notesFrom(answer);
				if (title) this.#history.note(c, title, summary);
			} catch (e) {
				return console.error("notes", e);
			}
		}
	}

	/** What came of the action `id` that the phone is told to do. */
	outcome(conversation: string, id: string, { type, ...details }: Action): Promise<Outcome> {
		const done = this.#history.begin(conversation, id, `phone__${type}`, details);
		return new Promise((resolve) => {
			const end = (o: Outcome) => {
				clearTimeout(late);
				this.#acting.delete(id);
				done(o.ok, o.text);
				if (o.picture) this.#history.addPicture(id, Uint8Array.from(atob(o.picture), (c) => c.charCodeAt(0)).buffer);
				resolve(o);
			};
			const late = setTimeout(() => end({ ok: false, text: "The phone hasn't said whether it worked. It may be waiting for the user to unlock it" }), asksUser({ type } as Action) ? ASKING_MS : OUTCOME_MS);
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

	/** A call or a written message. The answer is a stream of JSON lines. */
	override async fetch(request: Request): Promise<Response> {
		return new URL(request.url).pathname === "/chat" ? this.#chat(await request.json()) : this.#dial(await request.json());
	}

	/** Answers what the user wrote. Closing the stream stops the answer; what was written until then is kept. */
	#chat({ conversation, text, userId, ...choices }: OwnedChat): Response {
		this.#writing?.end();
		const before = this.#history.messages(conversation);
		const question = this.#keep(conversation, "user", text)!;
		let phone!: ReadableStreamDefaultController<Uint8Array>;
		let answer = "";
		let ended = false;
		const send = (line: string) => {
			try {
				if (!ended) phone.enqueue(encoder.encode(`${line}\n`));
			} catch {
				// The phone has left; `cancel` ends it.
			}
		};
		const tell = (what: object) => send(JSON.stringify(what));
		const heartbeat = setInterval(() => send(""), HEARTBEAT_MS);
		let acted = false;
		const record = (app: Offered) =>
			recorded(app, (name, input) => {
				acted = true;
				return this.#history.begin(conversation, crypto.randomUUID(), name, input);
			});
		const id = crypto.randomUUID();
		const agent = new Agent({
			model: this.env.AGENT_MODEL,
			id,
			headers: () => this.#chatgpt.headers(),
			apps: Promise.all([
				phoneTools((action) => {
					const id = crypto.randomUUID();
					acted = true;
					const outcome = this.outcome(conversation, id, action);
					tell({ type: "do", id, action });
					return outcome;
				}, ["close"]),
				record(memoryTools(this.#history, conversation, choices.timeZone)),
				...appsOf(this.env).map(async (a) => record(await offeredBy(a, userId))),
			]),
			instructions: (apps) => chatInstructions(choices, apps),
			history: lately(before, MAX_BEFORE_CHARS).map((m) => message(m.role, m.text)),
			maxMs: CHAT_MS,
			flowing: true,
		});
		const end = (failure?: object) => {
			if (ended) return;
			clearInterval(heartbeat);
			// What was done must not be lost, nor done again by sending the question once more.
			if (!answer.trim() && acted) answer = "I stopped before I was finished.";
			// Without an answer the question isn't kept either: the phone gives it back to the user, to send again.
			if (answer.trim()) this.#keep(conversation, "assistant", answer);
			else this.#history.takeBack(conversation, question);
			if (answer.trim()) tell({ type: "said", role: "assistant", text: answer.trim() });
			if (failure) tell(failure);
			ended = true;
			agent.stop();
			if (this.#writing === writing) this.#writing = undefined;
			try {
				phone.close();
			} catch {
				// The phone left first.
			}
		};
		const writing = { conversation, end };
		this.#writing = writing;
		const body = new ReadableStream<Uint8Array>({ start: (c) => void (phone = c), cancel: () => end() });
		const work = agent.run(text, (piece, channel) => {
			if (ended || channel !== "speakable") return;
			answer += piece;
			tell({ type: "speaking", role: "assistant", text: piece });
		});
		this.ctx.waitUntil(
			work.then(
				() => end(answer.trim() ? undefined : OpenAiError.event(undefined)),
				(e: unknown) => {
					console.error("chat", e);
					end(OpenAiError.event(e));
				},
			),
		);
		return new Response(body, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store, no-transform" } });
	}

	/** Starts a call. Its stream lasts as long as the call; closing it hangs up. */
	#dial(wanted: OwnedCall): Response {
		this.#end(this.#call); // another phone, or the same one again
		let call!: Call;
		const body = new ReadableStream<Uint8Array>({
			start: (phone) => {
				// The empty line finds out about a phone that left without saying so.
				call = { conversation: wanted.conversation, phone, ended: false, transcript: [], hearing: "", quiet: false, working: 0, heartbeat: setInterval(() => this.#send(call, "\n"), HEARTBEAT_MS) };
			},
			cancel: () => this.#end(call),
		});
		this.#call = call;
		this.ctx.waitUntil(this.#start(call, wanted).catch((e: unknown) => this.#fail(call, e)));
		return new Response(body, { headers: { "content-type": "application/x-ndjson", "cache-control": "no-store, no-transform" } });
	}

	async #start(call: Call, { sdp: offer, userId, locked: said, conversation, ...choices }: OwnedCall): Promise<void> {
		const id = crypto.randomUUID();
		const locked = said !== false; // a phone that doesn't say counts as locked
		const apps = appsOf(this.env);
		// Once is enough: the call ends when the screen goes dark.
		let unlocking: Promise<Outcome> | undefined;
		const unlock = async () => {
			const outcome = await (unlocking ??= this.#act(call, { type: "unlock" }));
			if (!outcome.ok) unlocking = undefined;
			return outcome;
		};
		const guarded = (app: Offered) => recorded(locked ? unlockedFirst(app, unlock) : app, (name, input) => this.#history.begin(conversation, crypto.randomUUID(), name, input));
		// The apps are asked now, so that the first hand-over needn't wait for them.
		const before = locked ? [] : this.#history.messages(conversation);
		call.agent = new Agent({
			model: this.env.AGENT_MODEL,
			id,
			headers: () => this.#chatgpt.headers(),
			apps: Promise.all([
				phoneTools((action, always) => this.#act(call, action, always ? call.sentence : undefined)),
				guarded(memoryTools(this.#history, conversation, choices.timeZone, locked)),
				...apps.map(async (a) => guarded(await offeredBy(a, userId))),
			]),
			instructions: (abouts) => agentInstructions(abouts, choices.timeZone),
			history: lately(before, MAX_BEFORE_CHARS).map((m) => message(m.role, m.text)),
			maxMs: CALL_MS,
		});
		const memory = [
			!locked && recent(this.#history, conversation, choices.timeZone),
			before.length > 0 && `This conversation began before the call. Go on from there, without greeting. Until now:\n${lately(before, MAX_BEFORE_CALL_CHARS).map((m) => `${m.role}: ${m.text}`).join("\n")}`,
		].filter(Boolean).join("\n\n");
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
			body: JSON.stringify({ sdp: offer, session: sessionFor(this.env.VOICE_MODEL, choices, { apps: apps.map((a) => a.title), locked, memory }) }),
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
					if (!call.hearing) {
						// a new sentence
						call.quick = undefined;
						call.since = Date.now();
						this.#mood(call, { quiet: false });
					}
					call.hearing += e.item.text;
					this.#quickly(call, call.hearing, false);
				}
				if (call.quiet && e.type === "output_transcript.added") break;
				this.#tell(call, { type: "speaking", role: e.type.startsWith("input") ? "user" : "assistant", text: e.item.text });
				break;
			case "turn.done":
				if (call.quiet && e.turn?.role !== "user") break;
				if (e.turn?.transcript) this.#keep(call.conversation, e.turn.role === "user" ? "user" : "assistant", e.turn.transcript, e.turn.role === "user" ? call.since : undefined);
				if (e.turn?.role === "user") call.since = undefined;
				if (e.turn?.transcript) call.transcript.push(`${e.turn.role}: ${e.turn.transcript}`);
				if (e.turn?.role === "user") {
					const said = e.turn.transcript ?? "";
					// It began like a command and went on: the rest is for the models.
					if (call.quick && said && !quickAction(said, true)) {
						call.quick = undefined;
						this.#mood(call, { quiet: false });
					} else this.#quickly(call, said, true);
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
		const outcome = this.outcome(call.conversation, id, action);
		this.#tell(call, { type: "do", id, action, learn });
		return outcome;
	}

	/** What the phone has to know beside the words: whether the voice is to be heard, and whether something is being done. */
	#mood(call: Call, change: { quiet?: boolean; working?: number }): void {
		const before = [call.quiet, call.working > 0].join();
		Object.assign(call, change);
		if ([call.quiet, call.working > 0].join() !== before) this.#tell(call, { type: "mood", quiet: call.quiet, working: call.working > 0 });
	}

	/** Does what the user says at once if it is a plain command, before any model has thought about it. */
	#quickly(call: Call, text: string, finished: boolean): void {
		if (call.quick) return;
		const action = quickAction(text, finished);
		if (!action) return;
		this.#mood(call, { quiet: true });
		const quick = (call.quick = this.#act(call, action));
		this.ctx.waitUntil(
			quick.then((o) => {
				if (o.ok) call.transcript.push(`(the phone has done this: ${o.text})`);
				else if (call.quick === quick) this.#mood(call, { quiet: false });
			}),
		);
	}

	/** Gives the agent what the voice handed over, and the voice what the agent answers. */
	async #work(call: Call, item: any): Promise<void> {
		const wanted = (item.content ?? []).filter((c: any) => c.type === "input_text").map((c: any) => c.text).join("");
		const send = (text: string, channel: Channel) => {
			if (call.control?.readyState !== WebSocket.OPEN) return;
			for (const part of split(text)) call.control.send(JSON.stringify({ type: "delegation.context.append", delegation_item_id: item.id, channel, content: [{ type: "input_text", text: part }] }));
		};
		this.#quickly(call, wanted, true);
		const quick = await call.quick;
		call.quick = undefined;
		if (quick?.ok) return send(`Done, and the user sees it: ${quick.text}. Say nothing.`, "commentary");
		const users = call.transcript.filter((l) => l.startsWith("user: ")).map((l) => plain(l.slice(6)));
		call.sentence = users.length === 1 && users[0]!.split(" ").length <= MAX_LEARNED_WORDS && users[0] ? users[0] : undefined;
		const said = call.transcript.splice(0).join("\n");
		const done = this.#history.begin(call.conversation, crypto.randomUUID(), "request", { request: wanted });
		let answer = "";
		const say = (text: string, channel: Channel) => {
			if (channel === "speakable") {
				answer += text;
				this.#mood(call, { quiet: false });
			}
			send(text, channel);
		};
		// "One moment", which the voice likes to say now, tells the user nothing.
		this.#mood(call, { quiet: true, working: call.working + 1 });
		try {
			const finished = await call.agent!.run(JSON.stringify({ request: wanted, conversation: said }), say);
			if (finished && !answer) send("Done, and the user sees it. Say nothing.", "commentary");
			done(finished, finished ? answer : `${answer}\nStopped: something else was asked for`.trim());
		} catch (e) {
			console.error("agent", e);
			done(false, `${answer}\n${(e as Error).message}`.trim());
			say("This failed because of a technical problem, or took too long.", "speakable");
		} finally {
			this.#mood(call, { working: call.working - 1 });
		}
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
		if (call.hearing) this.#keep(call.conversation, "user", call.hearing, call.since); // it ended the call, or was cut off
		call.agent?.stop();
		hangUp(call);
		try {
			call.phone.close();
		} catch {
			// The phone left first.
		}
	}
}

/** The last of what was said, as much as fits; at least the very last. */
function lately(messages: Message[], maxChars: number): Message[] {
	let size = 0;
	const from = messages.findLastIndex((m) => (size += m.text.length) > maxChars);
	return messages.slice(Math.min(from + 1, messages.length - 1));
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
