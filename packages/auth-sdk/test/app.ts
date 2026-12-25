// The product-shaped Hono app under test: protected API, an optional page, and web sign-in routes.
import { Hono } from "hono";
import { cocoAuth, webCompleteMfa, webLogin, webLogout, type CocoAuthEnv } from "../src";

type AppEnv = { Bindings: Env; Variables: CocoAuthEnv["Variables"] };

export const app = new Hono<AppEnv>();

app.post("/login", async (c) => {
	const b = await c.req.json<{ username: string; password: string }>();
	return c.json(await webLogin(c, { username: b.username, password: b.password, app: "mail" }));
});
app.post("/login/mfa", async (c) => {
	const b = await c.req.json<{ mfaToken: string; code: string }>();
	return c.json(await webCompleteMfa(c, b));
});
app.post("/logout", async (c) => {
	await webLogout(c);
	return c.body(null, 204);
});

app.use("/api/*", cocoAuth({ app: "mail" }));
app.get("/api/whoami", (c) => c.json(c.var.identity));
app.post("/api/things", (c) => c.json({ created: true, by: c.var.identity.username }));

app.use("/page", cocoAuth({ app: "mail", optional: true }));
app.get("/page", (c) => c.json({ signedIn: c.var.identity?.username ?? null }));
