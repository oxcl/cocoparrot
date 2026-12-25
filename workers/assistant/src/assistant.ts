import { DurableObject } from "cloudflare:workers";
import { Agent, message } from "./agent";
import { appsOf, offeredBy, recorded, type Offered } from "./apps";
import { ChatGpt } from "./chatgpt";
import { elementFor, judge, type Verdict } from "./decide";
import { History, type Conversation, type Message, type Step, type Turn } from "./history";
import { memoryTools } from "./memory";
import { transcribe } from "./models";
import { pageOf } from "./report";
import { notesFrom, NOTES_INSTRUCTIONS, transcript } from "./notes";
import { OpenAiError, type AppEnv } from "./lib";
import { asksUser, phoneTools, plain, quickAction, unlockedFirst, wantsStop, type Action, type Outcome } from "./phone";
import { chatInstructions, spoken, voiceInstructions, type Choices } from "./voice";

const HEARTBEAT_MS = 10_000;
/** How long a phone may take to say what came of an action. */
const OUTCOME_MS = 8000;
/** The same where it asks the user first. */
const ASKING_MS = 50_000;
/** A longer sentence isn't said the same way again. */
const MAX_LEARNED_WORDS = 7;
/** Nobody who talks waits longer for one step of the text model. */
const VOICE_MS = 50_000;
/** In writing it may take its time. */
const CHAT_MS = 180_000;
/** After this long without a word a conversation by voice is read again from the history. */
const TALK_MS = 10 * 60_000;
/** What is said just before counts for what is meant now; what is said later isn't an answer to it. */
const JUST_BEFORE_MS = 2 * 60_000;
/** The rest of a sentence comes within this. */
const REST_MS = 15_000;
/** This much of what was heard is what Coco itself is saying: the loudspeaker was heard. */
const ECHO = 0.6;
/** A conversation gets its title and summary once nothing was said for this long. */
const NOTE_AFTER_MS = 60_000;
const NOTE_MS = 60_000;
const MAX_NOTED_AT_ONCE = 5;
/** How much of a long conversation the text model still knows when it goes on; it can look up the rest. */
const MAX_BEFORE_CHARS = 100_000;
const encoder = new TextEncoder();
const JSON_LINES = { "content-type": "application/x-ndjson", "cache-control": "no-store, no-transform" };

/** What comes with a recording: the `conversation` it belongs to (a UUID that the phone makes for a new one) and what the phone knows of the moment. */
export type HearRequest = Choices & {
	conversation: string;
	/** A phone that doesn't say counts as locked. */
	locked?: unknown;
	/** Another app is in front. */
	away?: unknown;
	/** Coco was speaking while this was recorded. */
	speaking?: unknown;
	/** The codes of the languages the phone is set to. */
	languages: string[];
	/** The names of the apps on the phone. */
	apps: string[];
	/** What the phone has already done at this sentence by itself. */
	did: string[];
};
/** `userId`: whose apps the assistant uses. Said by the worker that has signed them in, never by the phone. */
export type OwnedHearing = HearRequest & { userId: number };
/** What the user writes. The chat is a screen of the app, which the phone never shows while it is locked. */
export type ChatRequest = Choices & { conversation: string; text: string };
export type OwnedChat = ChatRequest & { userId: number };

type Tell = (message: object) => void;
/** A sentence that the text model has to think about, with the `screen` if that was read for it, and what was `tried` in vain. */
type Thought = { text: string; screen?: string; tried?: string };
/** Does what was decided, and gives what is left to think about. */
type Rest = () => Promise<Thought | undefined>;

/** The conversation by voice that goes on right now, and the text model that remembers it. */
interface Talk {
	/** With another one of these it is another talk. */
	key: string;
	conversation: string;
	agent: Agent;
	/** The stream of the sentence that the text model is working on. */
	tell: Tell;
	/** That sentence if it is short enough to be learned. */
	sentence?: string;
	/** What was done since without the text model. */
	done: string[];
	/** Has the phone unlocked, once for a sentence. */
	unlocking?: Promise<Outcome>;
	unlocked: boolean;
	/** What Coco said last. */
	answer: string;
	usedAt: number;
}

/** A user's assistant: their ChatGPT login, what was said until now, and at most one answer by voice and one in writing at a time. */
export class Assistant extends DurableObject<AppEnv> {
	#chatgpt = new ChatGpt(this.ctx.storage);
	#history = new History(this.ctx.storage.sql);
	#talk: Talk | undefined;
	/** The beginning of a sentence whose rest is still to come. */
	#begun: { conversation: string; text: string; at: number } | undefined;
	/** Until the last sentence was decided about: a recording that is written down sooner waits for the one before. */
	#deciding: Promise<unknown> = Promise.resolve();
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
		this.#forgetTalk();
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
		if (this.#talk?.conversation === id) this.#forgetTalk();
		this.#history.delete(id);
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

	/** A recording or a written message. The answer is a stream of JSON lines. */
	override async fetch(request: Request): Promise<Response> {
		if (new URL(request.url).pathname === "/chat") return this.#chat(await request.json());
		const form = await request.formData();
		return this.#hear(await (form.get("file") as unknown as File).arrayBuffer(), JSON.parse(form.get("request") as string));
	}

	/** Does what was said, if it was said to Coco. Closing the stream stops it. */
	#hear(recording: ArrayBuffer, wanted: OwnedHearing): Response {
		const writing = transcribe(this.env, recording, wanted.languages);
		writing.catch(() => {}); // told below
		const began = Date.now();
		let left = false;
		let stop: (() => void) | undefined;
		return stream(
			async (tell) => {
				let rest: Rest | undefined;
				const decided = this.#deciding.then(async () => {
					let heard: string;
					try {
						heard = await writing;
					} catch (e) {
						console.error("transcriber", e);
						return tell({ type: "error", reason: "unheard" });
					}
					if (left) return;
					rest = await this.#decide(heard, Date.now() - began, wanted, tell);
				});
				this.#deciding = decided.catch(() => {});
				await decided;
				const think = await rest?.();
				if (think && !left) await this.#think(think, wanted, tell, (s) => (stop = s));
			},
			() => {
				left = true;
				stop?.();
			},
		);
	}

	/** Finds out what to do about a sentence. */
	async #decide(heard: string, ms: number, { conversation, away: beside, speaking, apps, did }: OwnedHearing, tell: Tell): Promise<Rest | undefined> {
		const away = beside === true;
		if (!heard || (speaking === true && this.#isEcho(conversation, heard))) return void tell({ type: "ignored" });
		const begun = this.#begun?.conversation === conversation && Date.now() - this.#begun.at < REST_MS ? this.#begun.text : "";
		this.#begun = undefined;
		const text = begun && !quickAction(heard) && !wantsStop(heard) ? `${begun} ${heard}` : heard;
		const act = async (action: Action, learn?: string) => {
			const outcome = await this.#act(conversation, action, tell, learn);
			if (outcome.ok && this.#talk?.conversation === conversation) this.#talk.done.push(outcome.text);
			return outcome.ok ? undefined : { text, tried: `${action.type}: ${outcome.text}` };
		};
		const user = () => {
			this.#keep(conversation, "user", text);
			tell({ type: "said", role: "user", text });
		};
		const halt = () => {
			this.#talk?.agent.stop();
			tell({ type: "stop" });
		};
		if (wantsStop(text)) {
			user();
			return void halt();
		}
		const command = quickAction(text);
		// "Open Sara's chat" sounds like an app, and "Open Insta" isn't quite the name of one.
		if (command && (command.type !== "open_app" || !apps.length || apps.some((name) => plain(name) === command.name))) {
			user();
			return () => act(command);
		}

		const before = this.#history.messages(conversation).filter((m) => m.at > Date.now() - JUST_BEFORE_MS);
		const id = crypto.randomUUID();
		const asked = Date.now();
		let verdict: Verdict = { type: "think" };
		let said: string;
		try {
			({ verdict, said } = await judge(this.env, text, { before, away, apps, did: did.length > 0 }));
		} catch (e) {
			// Slower without it, but it goes on.
			console.error("decider", e);
			said = "no decision";
		}
		// What others say begins no conversation.
		const step = (ok = true) => this.#history.has(conversation) && this.#history.begin(conversation, id, `voice__${verdict.type}`, { heard: text })(ok, `Written down in ${ms} ms, decided in ${Date.now() - asked} ms: ${said}`);
		if (verdict.type === "ignore") {
			step();
			return void tell({ type: "ignored" });
		}
		if (verdict.type === "unfinished") {
			this.#begun = { conversation, text, at: Date.now() };
			step();
			return void tell({ type: "unfinished", text });
		}
		user();
		step();
		if (this.#talk?.conversation === conversation) this.#talk.done.push(...did);
		if (verdict.type === "done") return;
		if (verdict.type === "stop") return void halt();
		if (verdict.type === "act") {
			const { action, learn } = verdict;
			return () => act(action, learn ? learnable(text) : undefined);
		}
		if (verdict.type === "think") return async () => ({ text });
		return async () => {
			const seen = await this.#act(conversation, { type: "see", picture: false }, tell);
			if (!seen.ok) return { text };
			const done = this.#history.begin(conversation, crypto.randomUUID(), "voice__choose", { heard: text });
			const { element, said: which } = await elementFor(this.env, text, seen.text).catch((e: unknown) => {
				console.error("decider", e);
				return { element: undefined, said: "no decision" };
			});
			done(element !== undefined, which);
			if (element === undefined) return { text, screen: seen.text };
			return act({ type: "tap", element, long: false, confirm: "" });
		};
	}

	/** Has the text model do or answer it, and tells the phone what to say, sentence by sentence. */
	async #think({ text, screen, tried }: Thought, wanted: OwnedHearing, tell: Tell, onStop: (stop: () => void) => void): Promise<void> {
		const talk = this.#talkFor(wanted);
		const done = talk.done.splice(0);
		talk.usedAt = Date.now();
		talk.tell = tell;
		talk.sentence = learnable(text);
		talk.unlocking = undefined;
		talk.answer = "";
		let answer = "";
		let language: string | undefined;
		tell({ type: "working" });
		const running = talk.agent.run(JSON.stringify({ said: text, ...(done.length && { already_done: done }), ...(tried && { tried }), ...(screen && { screen_now: screen }) }), (piece, channel) => {
			if (channel !== "speakable") return;
			const sentence = spoken(piece);
			language = sentence.language ?? language;
			if (!sentence.text) return;
			answer = `${answer} ${sentence.text}`.trim();
			talk.answer = answer;
			tell({ type: "speaking", role: "assistant", text: sentence.text, language });
		});
		onStop(() => {
			if (talk.tell === tell) talk.agent.stop();
		});
		try {
			await running;
		} catch (e) {
			console.error("agent", e);
			tell(OpenAiError.event(e));
		} finally {
			this.#keep(wanted.conversation, "assistant", answer);
			talk.usedAt = Date.now();
			if (answer) tell({ type: "said", role: "assistant", text: answer });
			// What it has read since must not be known on the locked phone.
			if (talk.unlocked && this.#talk === talk) this.#talk = undefined;
		}
	}

	/** The talk that goes on, or a new one that knows what was said before. */
	#talkFor({ conversation, userId, locked: said, prompt, timeZone }: OwnedHearing): Talk {
		const locked = said !== false;
		const key = JSON.stringify([conversation, locked, prompt, timeZone]);
		if (this.#talk?.key === key && Date.now() - this.#talk.usedAt < TALK_MS) return this.#talk;
		this.#forgetTalk();
		const unlock = async () => {
			const outcome = await (talk.unlocking ??= this.#act(conversation, { type: "unlock" }, talk.tell));
			if (outcome.ok) talk.unlocked = true;
			else talk.unlocking = undefined;
			return outcome;
		};
		const guarded = (app: Offered) => recorded(locked ? unlockedFirst(app, unlock) : app, (name, input) => this.#history.begin(conversation, crypto.randomUUID(), name, input));
		// The sentence that begins it is kept already, and comes as the request.
		const before = locked ? [] : this.#history.messages(conversation).slice(0, -1);
		const talk: Talk = {
			key,
			conversation,
			tell: () => {},
			done: [],
			unlocked: false,
			answer: "",
			usedAt: Date.now(),
			agent: new Agent({
				model: this.env.AGENT_MODEL,
				id: crypto.randomUUID(),
				headers: () => this.#chatgpt.headers(),
				apps: Promise.all([
					phoneTools((action, always) => this.#act(conversation, action, talk.tell, always ? talk.sentence : undefined)),
					guarded(memoryTools(this.#history, conversation, timeZone, locked)),
					...appsOf(this.env).map(async (a) => guarded(await offeredBy(a, userId))),
				]),
				instructions: (apps) => voiceInstructions({ prompt, timeZone }, apps, locked),
				history: lately(before, MAX_BEFORE_CHARS).map((m) => message(m.role, m.text)),
				maxMs: VOICE_MS,
			}),
		};
		return (this.#talk = talk);
	}

	#forgetTalk(): void {
		this.#talk?.agent.stop();
		this.#talk = undefined;
	}

	/** Whether this is Coco's own voice, out of the loudspeaker. */
	#isEcho(conversation: string, heard: string): boolean {
		const own = new Set(plain(this.#talk?.conversation === conversation ? this.#talk.answer : "").split(" "));
		const words = plain(heard).split(" ").filter(Boolean);
		return words.filter((w) => own.has(w)).length >= words.length * ECHO;
	}

	/** Tells the phone to do something, and to do it by itself whenever it hears the sentence `learn`. */
	#act(conversation: string, action: Action, tell: Tell, learn?: string): Promise<Outcome> {
		const id = crypto.randomUUID();
		const outcome = this.outcome(conversation, id, action);
		tell({ type: "do", id, action, learn });
		return outcome;
	}

	/** Answers what the user wrote. Closing the stream stops the answer; what was written until then is kept. */
	#chat({ conversation, text, userId, ...choices }: OwnedChat): Response {
		this.#writing?.end();
		if (this.#talk?.conversation === conversation) this.#forgetTalk(); // it doesn't know what is written now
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
		return new Response(body, { headers: JSON_LINES });
	}
}

/** The last of what was said, as much as fits; at least the very last. */
function lately(messages: Message[], maxChars: number): Message[] {
	let size = 0;
	const from = messages.findLastIndex((m) => (size += m.text.length) > maxChars);
	return messages.slice(Math.min(from + 1, messages.length - 1));
}

/** The sentence as the phone may learn it, if it is short enough. */
function learnable(text: string): string | undefined {
	const said = plain(text);
	return said && said.split(" ").length <= MAX_LEARNED_WORDS ? said : undefined;
}

/** An answer of JSON lines, as `work` tells them. `onLeave`: the phone has closed it. */
function stream(work: (tell: Tell) => Promise<void>, onLeave: () => void): Response {
	let phone!: ReadableStreamDefaultController<Uint8Array>;
	let ended = false;
	const send = (line: string) => {
		if (!ended) phone.enqueue(encoder.encode(`${line}\n`));
	};
	// The empty line keeps the connection, and finds out about a phone that left without saying so.
	const heartbeat = setInterval(() => send(""), HEARTBEAT_MS);
	const end = () => {
		ended = true;
		clearInterval(heartbeat);
	};
	const body = new ReadableStream<Uint8Array>({
		start(controller) {
			phone = controller;
			void work((message) => send(JSON.stringify(message)))
				.catch((e: unknown) => {
					console.error("voice", e);
					send(JSON.stringify(OpenAiError.event(e)));
				})
				.finally(() => {
					if (ended) return;
					end();
					controller.close();
				});
		},
		cancel() {
			end();
			onLeave();
		},
	});
	return new Response(body, { headers: JSON_LINES });
}
