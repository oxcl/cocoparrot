import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { cocoSecureHeaders, HttpError, jsonErrorHandler, jsonNotFound, noStore, readJsonObject } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { APP, type AppEnv } from "./lib";
import { addAddress, openSocket, registerPhone, removeAddress, removeFirebase, removePhone, sendTest, setFirebase, setWake, type Session } from "./phones";
import { receive } from "./receive";

export { PushHub } from "./hub";

type Vars = { Bindings: AppEnv; Variables: { session: Session } };

// No request log: the addresses in the paths are secrets.
const app = new Hono<Vars>();
app.use("*", cocoSecureHeaders());
app.use("*", noStore());

app.get("/", (c) => c.text("Coco Cloud. Phones and servers talk here; there is nothing to see."));
app.get("/health", (c) => c.json({ status: "ok", env: c.env.APP_ENV, time: new Date().toISOString() }));

/** From other servers. docs/push/API.md */
app.post("/p/:id", (c) => receive(c.env, c.req.param("id"), c.req.raw));

// ---------- The phone: only an access token of a session, no cookies and no API keys ----------

const api = new Hono<Vars & { Variables: { identity: Identity; session: Session } }>();
api.use("*", cocoAuth({ app: APP }));
api.use("*", async (c: Context, next) => {
	const i = c.get("identity") as Identity;
	if (i.via !== "session" || !i.sessionId || !/^Bearer\s+\S+\s*$/i.test(c.req.header("authorization") ?? "")) throw new HttpError(403, "Only a signed-in phone can do this, with its access token");
	c.set("session", { userId: i.userId, sessionId: i.sessionId });
	await next();
});

api.post("/phone", async (c) => registerPhone(c.env, c.var.session, await readJsonObject(c)));
api.delete("/phone", async (c) => {
	await removePhone(c.env, c.var.session);
	return c.json({ ok: true });
});
api.put("/wake", async (c) => {
	await setWake(c.env, c.var.session, await readJsonObject(c));
	return c.json({ ok: true });
});
api.post("/test", async (c) => {
	await sendTest(c.env, c.var.session);
	return c.json({ ok: true });
});
api.get("/push/socket", (c) => openSocket(c.env, c.var.session));
api.post("/addresses", async (c) => c.json({ id: await addAddress(c.env, c.var.session) }, 201));
api.delete("/addresses/:id", async (c) => {
	await removeAddress(c.env, c.var.session, c.req.param("id"));
	return c.json({ ok: true });
});
api.put("/firebase", async (c) => c.json(await setFirebase(c.env, c.var.session.userId, await readJsonObject(c))));
api.delete("/firebase", async (c) => {
	await removeFirebase(c.env, c.var.session.userId);
	return c.json({ ok: true });
});

app.route("/api/v1", api);
app.notFound(jsonNotFound);
app.onError(jsonErrorHandler());

export default { fetch: app.fetch } satisfies ExportedHandler<AppEnv>;
