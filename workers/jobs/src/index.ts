import { CONTENT_SECURITY_POLICY } from "@coco/web-ui/pages";
import { cocoSecureHeaders, jsonErrorHandler, jsonNotFound, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { logger } from "hono/logger";
import { api } from "./api";
import { runTasks } from "./cron";
import type { AppEnv } from "./lib";
import { mcp } from "./mcp";
import { oauth } from "./oauth";
import { web } from "./web";
import { writeNext } from "./work/writer";

/** The Durable Object class behind PUSH_HUB (wrangler.jsonc). */
export { PushHub } from "@coco/push";

const app = new Hono<{ Bindings: AppEnv }>();

app.use("*", logger());
app.use(
	"*",
	cocoSecureHeaders({
		// Postings, addresses and texts come from strangers: even if one got through as markup, nothing in it would run or load.
		contentSecurityPolicy: CONTENT_SECURITY_POLICY,
	}),
);
app.use("/api/*", noStore());
app.use("/mcp", noStore());

app.get("/health", (c) => c.json({ status: "ok", env: c.env.APP_ENV, time: new Date().toISOString() }));

app.route("/api", api);
// What no endpoint answered isn't a page.
app.all("/api/*", jsonNotFound);
app.route("/mcp", mcp);
app.route("/", oauth);
app.route("/", web);

app.onError(jsonErrorHandler());

export default {
	fetch: app.fetch,
	scheduled: ({ cron }, env) => (cron === "* * * * *" ? writeNext(env) : runTasks(env)),
} satisfies ExportedHandler<AppEnv>;
