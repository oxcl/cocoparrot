import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { HttpError, cocoSecureHeaders, jsonErrorHandler, jsonNotFound, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { logger } from "hono/logger";
import { APP, type AppEnv } from "./lib";
import { OpenAiError } from "./lib";
import { quickAction, type Outcome } from "./phone";
import { answerTo, type AskRequest } from "./simple";
import type { CallRequest, ChatRequest, OwnedCall, OwnedChat } from "./assistant";
export { Assistant } from "./assistant";

const MAX_OFFER_CHARS = 64 * 1024;
const MAX_TEXT_CHARS = 32_000;
const UUID = /^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/;
/** What an app shows on the screen. */
const MAX_OUTCOME_CHARS = 20_000;
const MAX_PICTURE_CHARS = 1_000_000;
const MAX_RECORDING_BYTES = 8 * 1024 * 1024;

type Env = { Bindings: AppEnv; Variables: { identity: Identity } };

const app = new Hono<Env>();
app.use("*", logger());
app.get("/health", (c) => c.json({ status: "ok", env: c.env.APP_ENV, time: new Date().toISOString() }));

/** The API of the phone app (docs/assistant/API.md). */
const api = new Hono<Env>();
api.use("*", cocoAuth({ app: APP }));

const mine = (c: { env: AppEnv; var: { identity: Identity } }) => c.env.ASSISTANT.getByName(String(c.var.identity.userId));

/** What OpenAI answered is shown to the user: it is their account and they can act on it. */
const upstream = <T>(p: Promise<T>) => p.catch((e: unknown): never => {
	console.error("openai", e);
	throw new HttpError(502, e instanceof Error ? e.message : String(e));
});

const http = new Hono<Env>();
http.use("*", cocoSecureHeaders());
http.use("*", noStore());
http.get("/chatgpt", async (c) => c.json({ connected: await mine(c).connected() }));
http.post("/chatgpt/connect", async (c) => c.json(await upstream(mine(c).startLogin())));
http.post("/chatgpt/poll", async (c) => c.json({ connected: await upstream(mine(c).pollLogin()) }));
http.delete("/chatgpt", async (c) => {
	await mine(c).disconnect();
	return c.json({ connected: false });
});

/** Ids are UUIDs. The phone names a conversation when it begins one, so that everything said in it goes to the same place. */
function uuid(id: unknown): string {
	if (typeof id !== "string" || !UUID.test(id)) throw new HttpError(400, "Expected an id, a UUID");
	return id;
}

http.get("/conversations", async (c) => {
	const before = c.req.query("before");
	if (before !== undefined && !/^\d{1,15}$/.test(before)) throw new HttpError(400, "before is a time in milliseconds");
	return c.json({ conversations: await mine(c).conversations(before === undefined ? undefined : Number(before)) });
});
http.get("/conversations/:id", async (c) => {
	const found = await mine(c).conversation(uuid(c.req.param("id")));
	if (!found) throw new HttpError(404, "There is no such conversation");
	return c.json(found);
});
/** All of it in one file, pictures included, to look at or to hand to whoever works on Coco. */
http.get("/conversations/:id/report", async (c) => {
	const page = await mine(c).page(uuid(c.req.param("id")));
	if (page === undefined) throw new HttpError(404, "There is no such conversation");
	return c.body(page, 200, { "content-type": "text/html; charset=utf-8", "content-security-policy": "default-src 'none'; img-src data:; style-src 'unsafe-inline'" });
});
http.delete("/conversations/:id", async (c) => {
	await mine(c).forget(uuid(c.req.param("id")));
	return c.body(null, 204);
});

/** The screen after a step (its id is that of the `do`), which the phone sends when it has time. */
http.put("/steps/:id/picture", async (c) => {
	const jpeg = await c.req.arrayBuffer();
	if (jpeg.byteLength > MAX_PICTURE_CHARS || jpeg.byteLength < 3 || new DataView(jpeg).getUint16(0) !== 0xffd8) throw new HttpError(400, "Expected a small JPEG");
	await mine(c).addPicture(uuid(c.req.param("id")), jpeg);
	return c.body(null, 204);
});
http.get("/steps/:id/picture", async (c) => {
	const jpeg = await mine(c).picture(uuid(c.req.param("id")));
	if (!jpeg) throw new HttpError(404, "There is no such picture");
	return c.body(jpeg, 200, { "content-type": "image/jpeg" });
});

// What the user writes, answered by a stream of JSON lines.
http.post("/chat", async (c) => {
	const wanted = await c.req.json<Partial<ChatRequest>>().catch(() => ({}) as Partial<ChatRequest>);
	const text = typeof wanted.text === "string" ? wanted.text.trim() : "";
	if (!text || text.length > MAX_TEXT_CHARS) throw new HttpError(400, `Expected a text of at most ${MAX_TEXT_CHARS} characters`);
	const owned = { ...wanted, text, conversation: uuid(wanted.conversation), userId: c.var.identity.userId } satisfies OwnedChat;
	const chat = await mine(c).fetch("https://assistant/chat", { method: "POST", body: JSON.stringify(owned) });
	return new Response(chat.body, chat);
});

// The call: the phone's WebRTC offer, answered by a stream of JSON lines with the answer first, then what is said. One
// request on a connection the phone has open already, because every round trip here is waiting time.
http.post("/call", async (c) => {
	const wanted = await c.req.json<Partial<CallRequest>>().catch(() => ({}) as Partial<CallRequest>);
	if (typeof wanted.sdp !== "string" || !wanted.sdp.startsWith("v=0") || wanted.sdp.length > MAX_OFFER_CHARS) throw new HttpError(400, "Expected a WebRTC offer");
	const owned = { ...(wanted as CallRequest), conversation: uuid(wanted.conversation), userId: c.var.identity.userId } satisfies OwnedCall;
	const call = await mine(c).fetch("https://assistant/call", { method: "POST", body: JSON.stringify(owned) });
	return new Response(call.body, call); // whose headers can be added to
});

// The simple voice: one recording (or its text) in, what was said and the answer to it out, in the same JSON lines as a call.
http.post("/ask", async (c) => {
	if (Number(c.req.header("content-length") ?? 0) > MAX_RECORDING_BYTES) throw new HttpError(413, "The recording is too long");
	const form = await c.req.formData().catch(() => undefined);
	const file = form?.get("file");
	let wanted: AskRequest;
	try {
		wanted = JSON.parse(String(form!.get("request") ?? "{}"));
	} catch {
		throw new HttpError(400, "Expected a request");
	}
	const conversation = uuid(wanted?.conversation);
	const own = typeof wanted.text === "string" ? wanted.text.trim().slice(0, 4000) : "";
	const recording = file instanceof File && file.size && file.size <= MAX_RECORDING_BYTES ? await file.arrayBuffer() : undefined;
	if (!own && !recording) throw new HttpError(400, "Expected a recording or a text");
	return new Response(
		lines(async (tell) => {
			const text = own || (await mine(c).dictate(recording!));
			// The phone then writes down by itself what is said.
			if (text === undefined) return tell({ type: "error", reason: "dictation" });
			tell({ type: "said", role: "user", text });
			if (!text) return;
			const action = quickAction(text, true);
			const known = await mine(c).heard(conversation, text, { locked: wanted.locked !== false, timeZone: wanted.timeZone });
			if (action) {
				const id = crypto.randomUUID();
				const coming = mine(c).outcome(conversation, id, action);
				tell({ type: "do", id, action });
				if ((await coming).ok) return; // the user sees it
			}
			const answer = await answerTo(c.env, c.var.identity.userId, text, wanted, known);
			await mine(c).answered(conversation, answer.text);
			tell({ type: "said", role: "assistant", ...answer });
		}),
		{ headers: { "content-type": "application/x-ndjson", "cache-control": "no-store, no-transform" } },
	);
});

// The models with which the phone recognises commands by itself (docs/assistant/API.md "On the phone").
http.get("/speech/:file{[a-z]+-[0-9]+\\.zip}", async (c) => {
	const file = await c.env.SPEECH.get(c.req.param("file"));
	if (!file) throw new HttpError(404, "There is no such model");
	return new Response(file.body, { headers: { "content-type": "application/zip", "content-length": String(file.size) } });
});

// What came of an action that a stream told the phone to do.
http.post("/done", async (c) => {
	const { id, ok, text, picture } = await c.req.json<{ id?: unknown; ok?: unknown; text?: unknown; picture?: unknown }>().catch(() => ({}) as Record<string, undefined>);
	if (typeof id !== "string" || typeof ok !== "boolean" || typeof text !== "string") throw new HttpError(400, "Expected id, ok and text");
	if (picture !== undefined && (typeof picture !== "string" || picture.length > MAX_PICTURE_CHARS || !/^[A-Za-z0-9+/]+={0,2}$/.test(picture))) throw new HttpError(400, "Expected a small picture in base64");
	await mine(c).report(id, { ok, text: text.slice(0, MAX_OUTCOME_CHARS), picture });
	return c.body(null, 204);
});

/** A stream of JSON lines, sent as `work` tells them. */
function lines(work: (tell: (message: object) => void) => Promise<void>): ReadableStream<Uint8Array> {
	const encoder = new TextEncoder();
	return new ReadableStream({
		async start(out) {
			const tell = (message: object) => out.enqueue(encoder.encode(`${JSON.stringify(message)}\n`));
			try {
				await work(tell);
			} catch (e) {
				console.error("ask", e);
				tell(OpenAiError.event(e));
			}
			out.close();
		},
	});
}

api.route("/", http);
app.route("/api/v1", api);
app.notFound(jsonNotFound);
app.onError(jsonErrorHandler());

export default app;
