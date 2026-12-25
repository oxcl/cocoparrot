// Public HTTP API of Coco Auth (https://auth.cocoparrot.com). Thin adapter over AuthCore. See docs/auth/API.md.
import { Hono, type Context } from "hono";
import type { Identity } from "@coco/auth-sdk";
import { ACCENTS, webAssets } from "@coco/web-ui";
import { AuthFailure, badRequest, unauthenticated } from "./errors";
import { AuthCore } from "./service";

type HonoEnv = { Bindings: Env; Variables: { core: AuthCore } };
type C = Context<HonoEnv>;

export const app = new Hono<HonoEnv>();

// The console's stylesheet, script and icon, shared with every Coco web page; its own files are in public/.
// Before the rule below, as these may be kept by the browser.
app.route("/", webAssets(ACCENTS.blue, "key"));

app.use("*", async (c, next) => {
	c.set("core", new AuthCore(c.env, (p) => c.executionCtx.waitUntil(p)));
	await next();
	// Every response: never cache, never sniff, never frame. No CORS: the apps are native and the console is same-origin.
	c.header("Cache-Control", "no-store");
	c.header("Pragma", "no-cache");
	c.header("X-Content-Type-Options", "nosniff");
	c.header("Referrer-Policy", "no-referrer");
	if (!c.res.headers.has("Content-Security-Policy")) c.header("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'");
});

app.onError((err, c) => {
	if (err instanceof AuthFailure) {
		const body: Record<string, unknown> = { error: err.code, ...err.extra };
		if (err.hasMessage) body.message = err.message;
		if (err.status === 429 && typeof err.extra.retryAfter === "number") c.header("Retry-After", String(err.extra.retryAfter));
		return c.json(body, err.status as 400);
	}
	console.error("unhandled", c.req.method, c.req.path, err);
	return c.json({ error: "internal_error" }, 500);
});

app.notFound((c) => c.json({ error: "not_found" }, 404));

const ip = (c: C) => c.req.header("CF-Connecting-IP") ?? undefined;

async function body<T = Record<string, unknown>>(c: C): Promise<Partial<T>> {
	const type = c.req.header("Content-Type") ?? "";
	if (!type.toLowerCase().startsWith("application/json")) throw badRequest("Send a JSON body (Content-Type: application/json).");
	const text = await c.req.text();
	if (text.length > 16_384) throw badRequest("Body too large.");
	try {
		const v = JSON.parse(text || "{}");
		if (!v || typeof v !== "object" || Array.isArray(v)) throw new Error();
		return v as Partial<T>;
	} catch {
		throw badRequest("The body is not a JSON object.");
	}
}

const bearer = (c: C) => c.req.header("Authorization")?.match(/^Bearer\s+(\S+)\s*$/i)?.[1];

/** The caller (access JWT or ck_ key). `session`: the endpoint needs a real sign-in session, not an API key. */
async function caller(c: C, opts: { session?: boolean } = {}): Promise<Identity> {
	const token = bearer(c);
	const id = token ? await c.var.core.authenticate(token) : null;
	if (!id) {
		c.header("WWW-Authenticate", 'Bearer realm="coco"');
		throw unauthenticated();
	}
	if (opts.session && id.via !== "session") throw new AuthFailure(403, "session_required", "This needs a signed-in session; API keys can't do it.");
	return id;
}

const intParam = (v: string | undefined) => (v !== undefined && /^\d{1,15}$/.test(v) ? Number(v) : NaN);

// ------------------------------------------------------------------ public

app.get("/health", (c) => c.json({ ok: true }));

app.get("/.well-known/jwks.json", async (c) => c.json((await c.var.core.keyRing()).jwks));

app.post("/v1/setup", async (c) => {
	const user = await c.var.core.setup(await body(c), ip(c));
	return c.json({ user }, 201);
});

app.post("/v1/login", async (c) => {
	const b = await body<{ username: string; password: string; app: string; client: Record<string, unknown> }>(c);
	const client = { ...(b.client ?? {}), ip: ip(c), userAgent: c.req.header("User-Agent") };
	return c.json(await c.var.core.login({ username: b.username, password: b.password, app: b.app, client: client as never }));
});

app.post("/v1/login/mfa", async (c) => {
	const b = await body<{ mfaToken: string; code: string }>(c);
	return c.json(await c.var.core.completeMfa({ mfaToken: b.mfaToken, code: b.code }, ip(c)));
});

// Signing in another Coco app on the same phone: the signed-in app asks for a code, the new one signs in with it.
app.post("/v1/app-codes", async (c) => c.json(await c.var.core.createAppCode(await body(c)), 201));

app.post("/v1/login/app-code", async (c) => {
	const b = await body<{ code: string; app: string; client: Record<string, unknown> }>(c);
	const client = { ...(b.client ?? {}), ip: ip(c), userAgent: c.req.header("User-Agent") };
	return c.json(await c.var.core.loginWithAppCode({ code: b.code, app: b.app, client: client as never }));
});

app.post("/v1/token", async (c) => {
	const b = await body<{ refreshToken: string }>(c);
	return c.json(await c.var.core.refresh(b.refreshToken, { ip: ip(c) }));
});

app.post("/v1/logout", async (c) => {
	// Bearer access token: that session. Body {refreshToken}: that token's session. Either or both; always 204.
	const token = bearer(c);
	if (token) {
		const id = await c.var.core.authenticate(token);
		if (id?.sessionId) await c.var.core.logout(id.sessionId);
	}
	if (!token || (c.req.header("Content-Type") ?? "").toLowerCase().startsWith("application/json")) {
		const b = await body<{ refreshToken: string }>(c);
		// Only a real refresh token here: a bare session id (visible in /v1/sessions and in every access token's `sid`)
		// must not be enough to end someone's session over the public API.
		await c.var.core.logoutRefreshToken(b.refreshToken);
	}
	return c.body(null, 204);
});

// ------------------------------------------------------------------ self-service

app.get("/v1/me", async (c) => c.json(await c.var.core.me(await caller(c))));

app.get("/v1/sessions", async (c) => c.json({ sessions: await c.var.core.listSessions(await caller(c, { session: true })) }));

app.delete("/v1/sessions/:id", async (c) => {
	await c.var.core.revokeSession(await caller(c, { session: true }), c.req.param("id"));
	return c.body(null, 204);
});

app.post("/v1/password", async (c) => {
	const actor = await caller(c, { session: true });
	await c.var.core.changePassword(actor, await body(c));
	return c.body(null, 204);
});

app.post("/v1/mfa/totp/setup", async (c) => c.json(await c.var.core.totpSetup(await caller(c, { session: true }))));

app.post("/v1/mfa/totp/confirm", async (c) => {
	const actor = await caller(c, { session: true });
	return c.json(await c.var.core.totpConfirm(actor, await body(c)));
});

app.post("/v1/mfa/totp/disable", async (c) => {
	const actor = await caller(c, { session: true });
	await c.var.core.totpDisable(actor, await body(c));
	return c.body(null, 204);
});

// ------------------------------------------------------------------ administration

app.get("/v1/users", async (c) => c.json({ users: await c.var.core.listUsers(await caller(c)) }));

app.post("/v1/users", async (c) => {
	const actor = await caller(c);
	return c.json(await c.var.core.createUser(actor, await body(c)), 201);
});

app.patch("/v1/users/:id", async (c) => {
	const actor = await caller(c);
	const user = await c.var.core.updateUser(actor, intParam(c.req.param("id")), await body(c));
	return c.json({ user });
});

// ------------------------------------------------------------------ API keys

app.get("/v1/keys", async (c) => {
	const actor = await caller(c);
	const q = c.req.query("userId");
	const userId = q === undefined || q === "" ? undefined : intParam(q);
	if (Number.isNaN(userId)) throw badRequest("userId must be an integer.");
	return c.json({ keys: await c.var.core.listKeys(actor, userId) });
});

app.post("/v1/keys", async (c) => {
	const actor = await caller(c);
	return c.json(await c.var.core.createKey(actor, await body(c)), 201);
});

app.delete("/v1/keys/:id", async (c) => {
	await c.var.core.revokeKey(await caller(c), intParam(c.req.param("id")));
	return c.body(null, 204);
});
