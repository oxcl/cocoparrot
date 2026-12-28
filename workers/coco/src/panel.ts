// The server itself, for Coco Cloud and the apps: what it is, what is on, and turning apps on and off. docs/ONE_SERVER.md
import type { Identity } from "@coco/auth-sdk";
import { cocoSecureHeaders, HttpError, jsonErrorHandler, jsonNotFound, noStore, readJsonObject } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { createMiddleware } from "hono/factory";
import { appsOn, OLDEST, turn } from "./apps";
import { APPS, addressOf, aiOf, authOf, type CocoEnv, isApp } from "./env";

type Vars = { Bindings: CocoEnv; Variables: { identity: Identity } };

const app = new Hono<Vars>();
app.use("*", cocoSecureHeaders());
app.use("*", noStore());
app.onError(jsonErrorHandler());
app.notFound(jsonNotFound);

app.get("/", (c) => c.text("This is a Coco server. Its owner looks after it in Coco Cloud."));
app.get("/health", (c) => c.json({ status: "ok", time: new Date().toISOString() }));

/** Who asks, whichever Coco app they are signed in with. */
const signedIn = createMiddleware<Vars>(async (c, next) => {
	const token = c.req.header("Authorization")?.match(/^Bearer\s+(\S+)\s*$/i)?.[1];
	const identity = token ? await authOf(c.env, c.executionCtx).authenticate(token) : null;
	if (identity) c.set("identity", identity as Identity);
	await next();
});

const aiFor = async (c: Context<Vars>) => {
	const ai = aiOf(c.env, c.executionCtx);
	const [text, voice, search, decide] = await Promise.all([ai.writes(), ai.hears(), ai.searches(), ai.decides()]);
	return { text, voice, search, decide };
};

/** Before signing in: whether an app fits. Signed in: also what is on and set up, which is what a feature asks before it starts. */
app.get("/info", signedIn, async (c) => {
	const open = { server: Number(c.env.VERSION ?? 0), oldest: OLDEST };
	if (!c.get("identity")) return c.json(open);
	const on = await appsOn(c.env);
	return c.json({
		...open,
		installedBy: c.env.INSTALLED_BY ?? null,
		apps: Object.fromEntries(APPS.map((name) => [name, { on: on.has(name), address: addressOf(c.env, name) }])),
		ai: await aiFor(c),
		files: { jobs: !!c.env.JOBS_FILES, mail: !!c.env.MAIL_IMAGES },
	});
});

app.put("/apps/:app", signedIn, async (c) => {
	const who = c.get("identity");
	if (!who) throw new HttpError(401, "unauthenticated");
	if (who.kind !== "owner" || who.via !== "session") throw new HttpError(403, "Only the owner can turn apps on and off");
	const name = c.req.param("app");
	if (!isApp(name)) throw new HttpError(404, "There is no such app");
	const { on } = await readJsonObject(c);
	if (typeof on !== "boolean") throw new HttpError(400, "on must be true or false");
	await turn(c.env, name, on);
	return c.json({ app: name, on });
});

export const panel = app;
