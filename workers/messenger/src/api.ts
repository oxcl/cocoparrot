import { agenticSearchRoute, translateRoutes, voiceRoutes } from "@coco/ai-sdk";
import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { isTimeZone, searchRoute } from "@coco/items";
import { connectLive } from "@coco/live";
import { intParam as int, jsonErrorHandler, readJsonObject } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { createKey, createUser, listDevices, listKeys, listUsers, removeDevice, revokeKey, updateLine, updateUser } from "./admin";
import { download, readFile, uploadPicture } from "./attachments";
import { APP, PERMS, principalFor, type Principal } from "./auth";
import {
	ApiError,
	changes,
	conversations,
	deleteDraft,
	listLines,
	messageAction,
	outboxStatus,
	saveDraft,
	send,
	setConversationFlag,
	setState,
	thread,
	views,
} from "./core";
import type { AppEnv } from "./lib";
import { searchAdapter } from "./search";
import { isSpam } from "./spam";

type Env = { Bindings: AppEnv; Variables: { identity: Identity; p: Principal } };

/** The public API (docs/messenger/API.md). Same capabilities for the web app, the phones, CLIs and agents. */
export const api = new Hono<Env>();

// Coco Auth: a Bearer access token (phones, CLIs) or API key (agents), or the web's cookies. Cookie-authenticated writes
// need JSON or a same-origin signal (CSRF, checked by cocoAuth); sessions must have been opened for messenger.
api.use("*", cocoAuth({ app: APP }));
api.use("*", async (c, next) => {
	c.set("p", await principalFor(c.env, c.executionCtx, c.var.identity));
	await next();
});

api.onError(jsonErrorHandler());

// Translation through Coco AI (cached server-side, docs/ai/API.md).
api.route("/translate", translateRoutes());
api.route("/transcribe", voiceRoutes());

/** Shared: { from, text } of a text that just arrived → { spam }. The phone asks before it notifies; what isn't known isn't spam. */
api.post("/spam", async (c) => {
	const b = await readJsonObject<{ from?: string; text?: string }>(c);
	if (typeof b.from !== "string" || typeof b.text !== "string" || !b.text.trim()) throw new ApiError(400, "Expected { from: string, text: string }");
	return c.json({ spam: await isSpam(c.env.AI, c.var.identity.userId, b.from, b.text) });
});

/** The request's JSON object body (400 if it isn't one, 413 over 1 MiB). */
const body = <T extends object>(c: Context): Promise<T> => readJsonObject<T>(c);
const timeZone = (tz: string | undefined) => {
	if (tz && !isTimeZone(tz)) throw new ApiError(400, "tz must be a time zone like Europe/Berlin");
	return tz || undefined;
};
const lineParam = (v: string) => {
	const n = int(v);
	if (n === undefined) throw new ApiError(404, "No such line");
	return n;
};

// ---------- Who am I ----------

api.get("/me", async (c) => {
	const p = c.var.p;
	const lines = await listLines(c.env, p);
	return c.json({
		user: { id: p.user.id, username: p.user.username, kind: p.user.kind, feedSince: p.user.feedSince },
		client: p.client,
		owner: p.user.kind === "owner",
		permissions: [...PERMS],
		lines: lines.map((l) => ({ id: l.id, name: l.name, number: l.number, device: l.deviceName, online: l.online, ...l.perms })),
	});
});

// ---------- Reading ----------

api.get("/views", async (c) => c.json(await views(c.env, c.var.p)));

api.get("/lines", async (c) => c.json({ lines: await listLines(c.env, c.var.p) }));

/** Message search, the shared contract (docs/SHARED.md §3): ?q=&tier=index|upstream&cursor=&limit=&container=<line id>. */
api.get("/search", searchRoute(searchAdapter));
/** Agentic search (docs/ai/API.md): { q, tz?, people?, container? } → NDJSON progress and one result. */
api.post("/search/agent", agenticSearchRoute(searchAdapter));

api.get("/conversations", async (c) =>
	c.json(
		await conversations(c.env, c.var.p, {
			view: c.req.query("view"),
			before: int(c.req.query("before")),
			limit: int(c.req.query("limit")),
			q: c.req.query("q"),
			tz: timeZone(c.req.query("tz")),
		}),
	),
);

api.get("/conversations/:line/:key", async (c) =>
	c.json(
		await thread(c.env, c.var.p, lineParam(c.req.param("line")), c.req.param("key"), {
			trash: c.req.query("view") === "trash",
			before: int(c.req.query("before")),
			limit: int(c.req.query("limit")),
		}),
	),
);

api.get("/changes", async (c) => c.json(await changes(c.env, c.var.p, int(c.req.query("since")) ?? 0)));

/** Says when something changed that the caller can see (docs/SHARED.md §13), for the web and the app while they are open. */
api.get("/live", (c) => connectLive(c.env, c.req.raw, c.var.p.user.id, c.var.identity.sessionId));

// ---------- Changing things ----------

/** The caller's own state: { read?, starred?, archived?, pinned?, until? } */
api.post("/conversations/:line/:key/state", async (c) => {
	const b = await body<Record<string, unknown>>(c);
	const pick = (k: string) => (typeof b[k] === "boolean" ? (b[k] as boolean) : undefined);
	return c.json(
		await setState(c.env, c.executionCtx, c.var.p, lineParam(c.req.param("line")), c.req.param("key"), {
			read: pick("read"),
			starred: pick("starred"),
			archived: pick("archived"),
			pinned: pick("pinned"),
			until: typeof b.until === "number" && Number.isFinite(b.until) && b.read === true ? b.until : undefined,
		}),
	);
});

const untilOf = (v: unknown) => (typeof v === "number" && Number.isFinite(v) ? v : undefined);

/** Shared: { spam: bool } — needs organize. */
api.post("/conversations/:line/:key/spam", async (c) => {
	const b = await body<{ spam?: boolean; until?: number }>(c);
	if (typeof b.spam !== "boolean") throw new ApiError(400, "Expected { spam: boolean, until?: number }");
	return c.json(await setConversationFlag(c.env, c.executionCtx, c.var.p, lineParam(c.req.param("line")), c.req.param("key"), "spam", b.spam, untilOf(b.until)));
});

/** Shared: { trashed: bool } — needs organize. */
api.post("/conversations/:line/:key/trash", async (c) => {
	const b = await body<{ trashed?: boolean; until?: number }>(c);
	if (typeof b.trashed !== "boolean") throw new ApiError(400, "Expected { trashed: boolean, until?: number }");
	return c.json(
		await setConversationFlag(c.env, c.executionCtx, c.var.p, lineParam(c.req.param("line")), c.req.param("key"), "trashed", b.trashed, untilOf(b.until)),
	);
});

api.post("/messages/action", async (c) => {
	const b = await body<{ ids?: unknown; action?: string }>(c);
	const action = b.action;
	if (!Array.isArray(b.ids) || !(action === "spam" || action === "unspam" || action === "trash" || action === "restore")) {
		throw new ApiError(400, "Expected { ids: string[], action: 'spam' | 'unspam' | 'trash' | 'restore' }");
	}
	return c.json(await messageAction(c.env, c.executionCtx, c.var.p, b.ids.map(String), action));
});

/** A picture for the next /send, as the body: { id }. */
api.post("/attachments", async (c) => c.json(await uploadPicture(c.env, c.var.p, await readFile(c)), 201));
api.get("/attachments/:id", async (c) => download(c.env, c.var.p, c.req.param("id")));

api.post("/send", async (c) => {
	const b = await body<{ line?: number; to?: string; body?: string; clientId?: string; attachments?: unknown }>(c);
	const r = await send(c.env, c.executionCtx, c.var.p, b);
	return c.json(r, "duplicate" in r ? 200 : 202);
});

api.get("/outbox/:id", async (c) => c.json(await outboxStatus(c.env, c.var.p, c.req.param("id"))));

// ---------- Drafts (the caller's own) ----------

api.put("/drafts", async (c) => c.json(await saveDraft(c.env, c.executionCtx, c.var.p, await body(c))));
api.delete("/drafts/:id", async (c) => {
	await deleteDraft(c.env, c.executionCtx, c.var.p, c.req.param("id"));
	return c.json({ ok: true });
});

// ---------- Keys, users, lines, phones ----------

api.get("/keys", async (c) => c.json(await listKeys(c.env, c.var.p)));
api.post("/keys", async (c) => c.json(await createKey(c.env, c.var.p, await body(c)), 201));
api.delete("/keys/:id", async (c) => c.json(await revokeKey(c.env, c.var.p, int(c.req.param("id")) ?? -1)));

api.get("/users", async (c) => c.json(await listUsers(c.env, c.var.p)));
api.post("/users", async (c) => c.json(await createUser(c.env, c.var.p, await body(c)), 201));
api.patch("/users/:id", async (c) => c.json(await updateUser(c.env, c.var.p, int(c.req.param("id")) ?? -1, await body(c))));

api.patch("/lines/:id", async (c) => c.json(await updateLine(c.env, c.executionCtx, c.var.p, lineParam(c.req.param("id")), await body(c))));

api.get("/devices", async (c) => c.json(await listDevices(c.env, c.var.p)));
api.delete("/devices/:id", async (c) => c.json(await removeDevice(c.env, c.executionCtx, c.var.p, c.req.param("id"))));
