import { voiceRoutes } from "@coco/ai-sdk";
import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { jsonErrorHandler, readJsonObject } from "@coco/worker-kit";
import { Hono } from "hono";
import { changeContact, changesSince, createContact, deleteContacts, getContact, listContacts, parseContact, parseWrites, upload } from "./contacts";
import { APP, HttpError, type AppEnv } from "./lib";

type Env = { Bindings: AppEnv; Variables: { identity: Identity } };

/** The public API (docs/dialer/API.md): the phones, CLIs and agents use it. */
export const api = new Hono<Env>();

// Coco Auth: a Bearer access token (phones, CLIs), an API key (agents) or the web's cookies. Sessions must have been
// opened for dialer.
api.use("*", cocoAuth({ app: APP }));
api.route("/transcribe", voiceRoutes());
api.onError(jsonErrorHandler());

/** What one value of a D1 statement can hold. */
const MAX_UPLOAD_BYTES = 2_000_000;

const userId = (c: { var: { identity: Identity } }) => c.var.identity.userId;

api.get("/me", (c) => {
	const i = c.var.identity;
	return c.json({ user: { id: i.userId, username: i.username, kind: i.kind } });
});

// ---------- What a phone syncs ----------

api.get("/changes", async (c) => {
	const since = Number(c.req.query("since") ?? "0");
	if (!Number.isSafeInteger(since) || since < 0) throw new HttpError(400, "since must be the rev of an earlier answer, or 0");
	return c.json(await changesSince(c.env, userId(c), since));
});

api.post("/changes", async (c) => c.json(await upload(c.env, userId(c), parseWrites((await readJsonObject<{ changes?: unknown }>(c, { maxBytes: MAX_UPLOAD_BYTES })).changes))));

// ---------- One by one ----------

api.get("/contacts", async (c) => c.json({ contacts: await listContacts(c.env, userId(c)) }));
api.post("/contacts", async (c) => c.json(await createContact(c.env, userId(c), parseContact(await readJsonObject(c))), 201));
api.get("/contacts/:id", async (c) => c.json(await getContact(c.env, userId(c), c.req.param("id"))));

/** Replaces the contact. */
api.put("/contacts/:id", async (c) => {
	const contact = parseContact(await readJsonObject(c));
	return c.json(await changeContact(c.env, userId(c), c.req.param("id"), () => contact));
});

api.delete("/contacts/:id", async (c) => {
	if (!(await deleteContacts(c.env, userId(c), [c.req.param("id")]))) throw new HttpError(404, "There is no such contact");
	return c.json({ ok: true });
});
