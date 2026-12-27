import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { HttpError, jsonErrorHandler, readJsonObject } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { changePush, listDevices, openSocket, parseRegistration, registerDevice, removeDevice } from "./devices";
import { APP, type AppEnv } from "./lib";
import { parseSyncRequest } from "./model";
import { pushToUser, testPush } from "./push";
import { commit, pillStates, reconcileMissed } from "./service";
import { getSettings, updateSettings, validTimeZone } from "./settings";
import { pullSince } from "./store";

type Env = { Bindings: AppEnv; Variables: { identity: Identity } };

/** The public API (docs/pills/API.md): the phones, the web app's own calls, CLIs and agents all use it. */
export const api = new Hono<Env>();

// Coco Auth: a Bearer access token (phones, CLIs), an API key (agents) or the web's cookies. Sessions must have been
// opened for pills.
api.use("*", cocoAuth({ app: APP }));
api.onError(jsonErrorHandler());

const userId = (c: { var: { identity: Identity } }) => c.var.identity.userId;

api.get("/me", async (c) => {
	const i = c.var.identity;
	return c.json({ user: { id: i.userId, username: i.username, kind: i.kind }, settings: await getSettings(c.env, i.userId) });
});

api.get("/settings", async (c) => c.json(await getSettings(c.env, userId(c))));
api.put("/settings", async (c) => c.json(await updateSettings(c.env, userId(c), await readJsonObject(c))));

/** Both ways in one call: writes what this device changed, answers with what changed elsewhere. docs/pills/API.md "Sync". */
api.post("/sync", async (c) => {
	const i = c.var.identity;
	const req = parseSyncRequest(await readJsonObject(c));
	await commit(c.env, i.userId, req, i.sessionId);
	return c.json(await pullSince(c.env, i.userId, req.cursor));
});

/** The pills with their stock and next dose (the phones use /sync; this is for agents and the web). */
api.get("/pills", async (c) => {
	const { timeZone } = await getSettings(c.env, userId(c));
	await reconcileMissed(c.env, userId(c), timeZone);
	const states = await pillStates(c.env, userId(c), timeZone);
	return c.json({ pills: states.map((s) => ({ ...s.pill, stock: s.stock, status: s.active ? "active" : "archived", low: s.low, next: s.next?.dueAt ?? null })) });
});

// ---------- Phones ----------

/**
 * Only a signed-in phone, with its access token. Cookies would let another site's page connect the socket as the person
 * (browsers don't apply the same-origin rule to WebSockets), and an API key is not a phone.
 */
function phoneSession(c: Context<Env>): string {
	const i = c.var.identity;
	if (i.via !== "session" || !i.sessionId || !/^Bearer\s+\S+\s*$/i.test(c.req.header("authorization") ?? "")) throw new HttpError(403, "Only a signed-in phone can do this, with its access token");
	return i.sessionId;
}

api.get("/devices", async (c) => c.json({ devices: await listDevices(c.env, userId(c)) }));

/** A phone signing in: { installationId, name, timeZone?, push? } → { deviceId, pushTransports }. */
api.post("/devices", async (c) => {
	const sessionId = phoneSession(c);
	const b = await readJsonObject<{ installationId?: unknown; name?: unknown; timeZone?: unknown; push?: unknown }>(c);
	const registration = parseRegistration(c.var.identity.clientName, b);
	if (b.timeZone !== undefined && !validTimeZone(b.timeZone)) throw new HttpError(400, "Bad timeZone");
	const res = await registerDevice(c.env, userId(c), sessionId, registration);
	if (res.ok && b.timeZone !== undefined && (await getSettings(c.env, userId(c))).timeZone !== b.timeZone) await updateSettings(c.env, userId(c), { timeZone: b.timeZone });
	return res;
});

api.delete("/devices/:id", async (c) => {
	await removeDevice(c.env, userId(c), c.req.param("id"));
	return c.json({ ok: true });
});

/** How this phone gets its pushes from now on: { transport: "socket" | "unified" | "none", token? } → { ok, pushTransports }. */
api.put("/push", async (c) => changePush(c.env, userId(c), phoneSession(c), await readJsonObject(c)));

/** The phone's own push connection (transport "socket"). */
api.get("/push/socket", async (c) => {
	const sessionId = phoneSession(c);
	if (c.req.header("upgrade")?.toLowerCase() !== "websocket") throw new HttpError(426, "Expected a WebSocket upgrade");
	return openSocket(c.env, userId(c), sessionId);
});

/** Sends a notification to the caller's phones now: the way to find out that push works. */
api.post("/test-push", async (c) => {
	await getSettings(c.env, userId(c));
	return c.json(await pushToUser(c.env, userId(c), testPush));
});
