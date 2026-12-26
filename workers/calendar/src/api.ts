import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { HttpError, jsonErrorHandler, readJsonObject } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { changePush, listDevices, openSocket, parseRegistration, registerDevice, removeDevice, setWake } from "./devices";
import { exportEvent, importEvents, readIcs } from "./ics";
import { APP, type AppEnv } from "./lib";
import { parseSyncRequest } from "./model";
import { refreshProducts } from "./products";
import { pushToUser, syncPush, testPush } from "./push";
import { refreshNow } from "./refresh";
import { respondToEvent } from "./respond";
import { createEvent, deleteEvent, eventsInRange, getEvent, getEventAlerts, listCalendars, createCalendar, updateCalendar, deleteCalendar, setEventAlerts, SCOPES, updateEvent, type Scope, type Where } from "./service";
import { getSettings, updateSettings, validTimeZone } from "./settings";
import { sync } from "./sync";

type Env = { Bindings: AppEnv; Variables: { identity: Identity } };

/** 500 rows, or a file of 1 MB with everything in it escaped. */
const MAX_BODY = 8 * 1024 * 1024;

/** The public API (docs/calendar/API.md): the phones, the web app's own calls, CLIs and agents all use it. */
export const api = new Hono<Env>();

// Coco Auth: a Bearer access token (phones, CLIs), an API key (agents) or the web's cookies. Sessions must have been
// opened for the calendar.
api.use("*", cocoAuth({ app: APP }));
api.onError(jsonErrorHandler());

const userId = (c: { var: { identity: Identity } }) => c.var.identity.userId;

/** The user's phones have to sync, except the one that made the change. */
const tellPhones = (c: Context<Env>) =>
	pushToUser(c.env, userId(c), syncPush, { except: c.var.identity.sessionId }).catch((err) => console.error("sync push failed", String(err)));

api.get("/me", async (c) => {
	const i = c.var.identity;
	return c.json({ user: { id: i.userId, username: i.username, kind: i.kind }, settings: await getSettings(c.env, i.userId) });
});

api.get("/settings", async (c) => c.json(await getSettings(c.env, userId(c))));
api.put("/settings", async (c) => c.json(await updateSettings(c.env, userId(c), await readJsonObject(c))));

/** Both ways in one call: writes what this device changed, answers with what changed elsewhere. */
api.post("/sync", async (c) => {
	const req = parseSyncRequest(await readJsonObject(c, { maxBytes: MAX_BODY }));
	const settings = await getSettings(c.env, userId(c));
	const products = await refreshProducts(c.env, userId(c));
	const { changed, ...answer } = await sync(c.env, userId(c), req);
	if (changed || products) await tellPhones(c);
	return c.json({ ...answer, settings });
});

api.get("/calendars", async (c) => {
	await getSettings(c.env, userId(c));
	return c.json({ calendars: await listCalendars(c.env, userId(c)) });
});

api.post("/calendars", async (c) => {
	const input = await readJsonObject(c);
	await getSettings(c.env, userId(c));
	const calendar = await createCalendar(c.env, userId(c), input);
	await tellPhones(c);
	return c.json(calendar);
});

api.put("/calendars/:id", async (c) => {
	const calendar = await updateCalendar(c.env, userId(c), c.req.param("id"), await readJsonObject(c));
	await tellPhones(c);
	return c.json(calendar);
});

api.delete("/calendars/:id", async (c) => {
	await deleteCalendar(c.env, userId(c), c.req.param("id"));
	await tellPhones(c);
	return c.json({ ok: true });
});

/** Polls the external calendars, the birthdays and the pills now. */
api.post("/refresh", async (c) => {
	await getSettings(c.env, userId(c));
	const products = await refreshProducts(c.env, userId(c), true);
	const external = await refreshNow(c.env, userId(c));
	if (products || external) await tellPhones(c);
	return c.json({ calendars: await listCalendars(c.env, userId(c)) });
});

// ---------- Events ----------

/** `?scope=this|following|all&occurrence=<start>` */
function whereOf(c: Context<Env>): Where {
	const scope = c.req.query("scope");
	if (scope !== undefined && !(SCOPES as readonly string[]).includes(scope)) throw new HttpError(400, `scope must be one of ${SCOPES.join(", ")}`);
	return { scope: scope as Scope | undefined, occurrence: c.req.query("occurrence") };
}

api.get("/events", async (c) => {
	const { timeZone } = await getSettings(c.env, userId(c));
	if (await refreshProducts(c.env, userId(c))) await tellPhones(c);
	const { from = "", to = "", q } = c.req.query();
	return c.json({ events: await eventsInRange(c.env, userId(c), timeZone, { from, to, q }) });
});

api.post("/events", async (c) => {
	const input = await readJsonObject(c);
	await getSettings(c.env, userId(c));
	const event = await createEvent(c.env, userId(c), input);
	await tellPhones(c);
	return c.json(event);
});

api.get("/events/:id", async (c) => c.json(await getEvent(c.env, userId(c), c.req.param("id"))));

api.put("/events/:id", async (c) => {
	const event = await updateEvent(c.env, userId(c), c.req.param("id"), await readJsonObject(c), whereOf(c));
	await tellPhones(c);
	return c.json(event);
});

api.delete("/events/:id", async (c) => {
	await deleteEvent(c.env, userId(c), c.req.param("id"), whereOf(c));
	await tellPhones(c);
	return c.json({ ok: true });
});

/** Answers an invitation in a Google or Outlook calendar; the provider tells the organizer. */
api.post("/events/:id/respond", async (c) => {
	const { response } = await readJsonObject(c);
	const event = await respondToEvent(c.env, userId(c), c.req.param("id"), response);
	await tellPhones(c);
	return c.json(event);
});

/** The user's own alerts on an external or birthday event (its whole series). */
api.get("/events/:id/alerts", async (c) => {
	const event = await getEvent(c.env, userId(c), c.req.param("id"));
	return c.json({ alerts: await getEventAlerts(c.env, userId(c), event) });
});

api.put("/events/:id/alerts", async (c) => {
	const { alerts = null } = await readJsonObject(c);
	const saved = await setEventAlerts(c.env, userId(c), c.req.param("id"), alerts);
	await tellPhones(c);
	return c.json(saved);
});

api.get("/events/:id/ics", async (c) => {
	const ics = await exportEvent(c.env, userId(c), c.req.param("id"));
	return c.body(ics, 200, { "content-type": "text/calendar; charset=utf-8", "content-disposition": 'attachment; filename="event.ics"' });
});

// ---------- .ics files ----------

/** What is in a file; stores nothing. */
api.post("/ics/parse", async (c) => {
	const { ics } = await readJsonObject(c, { maxBytes: MAX_BODY });
	return c.json(readIcs(ics, (await getSettings(c.env, userId(c))).timeZone));
});

api.post("/ics/import", async (c) => {
	const { ics, calendarId } = await readJsonObject(c, { maxBytes: MAX_BODY });
	const file = readIcs(ics, (await getSettings(c.env, userId(c))).timeZone);
	const done = await importEvents(c.env, userId(c), file, { calendarId });
	if (done.created || done.updated || done.removed) await tellPhones(c);
	return c.json(done);
});

// ---------- Phones ----------

/** The session of a phone that calls with its access token: a browser's cookie or an API key is not a phone. */
function phoneSession(c: Context<Env>): string {
	const i = c.var.identity;
	if (i.via !== "session" || !i.sessionId || !/^Bearer\s+\S+\s*$/i.test(c.req.header("authorization") ?? "")) throw new HttpError(403, "Only a signed-in phone can do this, with its access token");
	return i.sessionId;
}

/** Sends a notification to the caller's phones now: the way to find out that push works. */
api.post("/test-push", async (c) => c.json(await pushToUser(c.env, userId(c), testPush)));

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

/** How this phone gets its pushes from now on: { transport: "fcm" | "socket" | "unified" | "none", token? } → { ok, pushTransports }. */
api.put("/push", async (c) => changePush(c.env, userId(c), phoneSession(c), await readJsonObject(c)));

/** The phone's own push connection (transport "socket"). */
api.get("/push/socket", async (c) => {
	const sessionId = phoneSession(c);
	if (c.req.header("upgrade")?.toLowerCase() !== "websocket") throw new HttpError(426, "Expected a WebSocket upgrade");
	return openSocket(c.env, userId(c), sessionId);
});

/** When this phone's next alarm is due: { at } (null: none is coming). The server pushes then, in case the phone dropped it. */
api.put("/wake", async (c) => c.json(await setWake(c.env, userId(c), c.var.identity.sessionId, await readJsonObject(c))));

api.delete("/devices/:id", async (c) => {
	await removeDevice(c.env, userId(c), c.req.param("id"));
	return c.json({ ok: true });
});
