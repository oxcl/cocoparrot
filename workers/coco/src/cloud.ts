// The server itself: what it is, what is on and who does its AI. For the Coco Cloud app, the pages in web/ and what every app may know.
import { cocoAuth, type Identity } from "@coco/auth-sdk";
import { CONTENT_SECURITY_POLICY } from "@coco/web-ui/pages";
import { cocoSecureHeaders, HttpError, jsonErrorHandler, jsonNotFound, noStore, readJsonObject } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { aiChoices, aiWorks, type Asked, chooseAi, isAiPart, liveAccess } from "./ai";
import { knownOf, OLDEST, turn } from "./apps";
import { APPS, addressOf, authOf, type CocoEnv, isApp } from "./env";
import { web } from "./web";
import { APP, type CloudEnv } from "./web/view";

/** Agents and apps with a key of their own have no business here. */
const isOwner = (who: Identity) => who.kind === "owner" && who.via === "session";

type Vars = { Bindings: CocoEnv; Variables: { identity: Identity } };

const health = (c: Context) => c.json({ status: "ok", time: new Date().toISOString() });

// ---------- What every app may ask, at its own address too ----------

export const info = new Hono<Vars>();
info.use("*", cocoSecureHeaders());
info.use("*", noStore());
info.get("/health", health);

/** Before signing in: whether an app fits. Signed in to any app: also what is on and set up, which a feature asks before it starts. */
info.get("/info", async (c) => {
	const open = { server: Number(c.env.VERSION ?? 0), oldest: OLDEST };
	const token = c.req.header("Authorization")?.match(/^Bearer\s+(\S+)\s*$/i)?.[1];
	if (!token || !(await authOf(c.env, c.executionCtx).authenticate(token))) return c.json(open);
	const { on } = await knownOf(c.env);
	return c.json({
		...open,
		cloud: addressOf(c.env, "cloud"),
		apps: Object.fromEntries(APPS.map((name) => [name, { on: on.has(name), address: addressOf(c.env, name) }])),
		ai: await aiWorks(c.env, c.executionCtx),
		files: { jobs: !!c.env.JOBS_FILES, mail: !!c.env.MAIL_IMAGES },
	});
});
info.notFound(jsonNotFound);
info.onError(jsonErrorHandler());

// ---------- Coco Cloud: the owner's ----------

export const cloud = new Hono<CloudEnv>();
cloud.use("*", cocoSecureHeaders({ contentSecurityPolicy: CONTENT_SECURITY_POLICY }));
cloud.get("/health", health);

const api = new Hono<CloudEnv>();
api.use("*", noStore());
api.use("*", cocoAuth({ app: APP }));
api.use("*", async (c, next) => {
	if (!isOwner(c.get("identity"))) throw new HttpError(403, "Only the owner can do this, signed in to Coco Cloud");
	await next();
});

api.put("/apps/:app", async (c) => {
	const name = c.req.param("app");
	if (!isApp(name)) throw new HttpError(404, "There is no such app");
	const { on } = await readJsonObject(c);
	if (typeof on !== "boolean") throw new HttpError(400, "on must be true or false");
	await turn(c.env, name, on);
	return c.json({ app: name, on });
});

api.get("/ai", async (c) => c.json(await aiChoices(c.env)));
/** It opens the person's ChatGPT plan, so only their own Coco Cloud gets it, and never what renews it. */
api.post("/ai/live/access", async (c) => {
	const { refused } = await readJsonObject(c);
	if (refused !== undefined && typeof refused !== "string") throw new HttpError(400, "refused must be the access that wasn't taken");
	return c.json(await liveAccess(c.env, c.executionCtx, refused));
});
api.put("/ai/:part", async (c) => {
	const part = c.req.param("part");
	if (!isAiPart(part)) throw new HttpError(404, "There is no such part of AI");
	await chooseAi(c.env, c.executionCtx, c.get("identity").userId, part, await readJsonObject<Asked>(c));
	return c.json((await aiChoices(c.env))[part]);
});

cloud.route("/api/v1", api);
cloud.all("/api/*", jsonNotFound);
cloud.route("/", web);
cloud.onError(jsonErrorHandler());
