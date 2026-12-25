import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { HttpError, cocoSecureHeaders, jsonErrorHandler, jsonNotFound, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { logger } from "hono/logger";
import { APP, type AppEnv } from "./lib";
import type { ChatRequest, HearRequest, OwnedChat, OwnedHearing } from "./assistant";
export { Assistant } from "./assistant";

const MAX_TEXT_CHARS = 32_000;
const UUID = /^[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/;
/** What an app shows on the screen. */
const MAX_OUTCOME_CHARS = 20_000;
const MAX_PICTURE_CHARS = 1_000_000;
const MAX_RECORDING_BYTES = 8 * 1024 * 1024;
const MAX_APPS = 200;
const MAX_APP_CHARS = 40;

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

const texts = (all: unknown, max: number, fits: (text: string) => boolean) => [...new Set((Array.isArray(all) ? all : []).filter((t): t is string => typeof t === "string" && fits(t)))].slice(0, max);

// What the user says: one recording in, what it leads to out, as a stream of JSON lines.
http.post("/hear", async (c) => {
	if (Number(c.req.header("content-length") ?? 0) > MAX_RECORDING_BYTES) throw new HttpError(413, "The recording is too long");
	const form = await c.req.formData().catch(() => undefined);
	const file = form?.get("file") as unknown;
	if (!(file instanceof File) || !file.size || file.size > MAX_RECORDING_BYTES) throw new HttpError(400, "Expected a recording");
	let wanted: Partial<HearRequest>;
	try {
		wanted = Object(JSON.parse(String(form!.get("request"))));
	} catch {
		throw new HttpError(400, "Expected a request");
	}
	const owned = {
		...wanted,
		conversation: uuid(wanted.conversation),
		languages: texts(wanted.languages, 5, (l) => /^[a-z]{2,3}$/.test(l)),
		apps: texts(wanted.apps, MAX_APPS, (name) => name.length > 0 && name.length <= MAX_APP_CHARS && name !== "none"),
		did: texts(wanted.did, 3, (what) => what.length <= 200),
		userId: c.var.identity.userId,
	} satisfies OwnedHearing;
	const body = new FormData();
	body.append("file", file);
	body.append("request", JSON.stringify(owned));
	const answer = await mine(c).fetch("https://assistant/hear", { method: "POST", body });
	return new Response(answer.body, answer);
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

api.route("/", http);
app.route("/api/v1", api);
app.notFound(jsonNotFound);
app.onError(jsonErrorHandler());

export default app;
