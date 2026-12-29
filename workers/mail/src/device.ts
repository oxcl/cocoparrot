// The phone's own endpoints (docs/mail/API.md §6b). A device is one Coco Auth session of the app; the caller is already
// authenticated and permitted by the app's middleware. The same contract as messenger's /api/device.
import type { Identity } from "@coco/auth-sdk";
import { connectSocket, parsePushRegistration, TRANSPORTS } from "@coco/push";
import { readJsonObject } from "@coco/worker-kit";
import { saveSettings } from "@coco/worker-kit/settings";
import { Hono } from "hono";
import type { AppVars } from "./keys";
import { discardStale, newSince, previewOf, setPush, transportOf } from "./push";
import type { Env } from "./types";

type DeviceVars = AppVars & { session: { sessionId: string; userId: number } };

export const deviceApi = new Hono<{ Bindings: Env; Variables: DeviceVars }>();

// Only a signed-in phone, with its access token: no cookies (which keeps CSRF off the table), no API keys, no agents.
deviceApi.use("*", async (c, next) => {
  const identity: Identity = c.var.identity;
  if (!/^Bearer\s+\S/i.test(c.req.header("Authorization") ?? "") || identity.via !== "session" || identity.kind === "agent" || !identity.sessionId) {
    return c.json({ error: "session_required", message: "Only a signed-in phone can use the device API." }, 403);
  }
  c.set("session", { sessionId: identity.sessionId, userId: identity.userId });
  await next();
});

/** How this phone gets its pushes from now on. "none" is also how it lets go before signing out. */
deviceApi.put("/push", async (c) => {
  const body = await readJsonObject(c);
  const push = parsePushRegistration(body);
  if (body.preview !== undefined && typeof body.preview !== "boolean") return c.json({ error: "preview must be true or false" }, 400);
  await setPush(c.env, c.var.session, push, body.preview !== false);
  return c.json({ ok: true, pushTransports: TRANSPORTS });
});

/** The phone's own push connection (transport "socket"), held by its PushHub object. */
deviceApi.get("/push/socket", async (c) => {
  if (c.req.header("Upgrade")?.toLowerCase() !== "websocket") return c.json({ error: "Expected a WebSocket upgrade" }, 426);
  const { sessionId } = c.var.session;
  // Nothing would ever arrive here: the phone has to say first that it uses the socket.
  if ((await transportOf(c.env, sessionId)) !== "socket") {
    return c.json({ error: "push_not_registered", message: 'Choose this connection first: PUT /api/device/push {"transport":"socket"}.' }, 409);
  }
  await discardStale(c.env, sessionId, c.var.p);
  return connectSocket(c.env, { id: sessionId, sessionId });
});

/** What the person changed on this phone: { settings: [{ name, value, at }] } (none is fine) → all of theirs, from every phone. */
deviceApi.put("/settings", async (c) => {
  const { settings } = await readJsonObject<{ settings?: unknown }>(c);
  return c.json({ settings: (await saveSettings(c.env.DB, "mail_settings", c.var.session.userId, settings)).settings });
});

/** New mail for a phone that checks by itself (transport "none"). */
deviceApi.get("/new", async (c) => {
  const raw = c.req.query("since");
  if (raw !== undefined && !/^\d{1,15}$/.test(raw)) return c.json({ error: "since must be a time in milliseconds" }, 400);
  const preview = await previewOf(c.env, c.var.session.sessionId);
  return c.json(await newSince(c.env, c.var.p, preview, raw === undefined ? null : Number(raw)));
});
