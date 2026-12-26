import { cocoSecureHeaders, jsonErrorHandler, jsonNotFound, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { logger } from "hono/logger";
import { api } from "./api";
import type { AppEnv } from "./lib";
import { mcp } from "./mcp";
import { wakePhones } from "./push";
import { runCron } from "./refresh";
import { web } from "./web";

/** The Durable Object class behind PUSH_HUB (wrangler.jsonc). */
export { PushHub } from "@coco/push";
/** For Coco Mail, Coco Birthday and Coco Assistant, over their service bindings. */
export { CalendarService, McpService } from "./rpc";

const app = new Hono<{ Bindings: AppEnv }>();

app.use("*", logger());
app.use("*", cocoSecureHeaders());
app.use("/api/*", noStore());
app.use("/mcp", noStore());

app.get("/health", (c) => c.json({ status: "ok", env: c.env.APP_ENV, time: new Date().toISOString() }));

app.route("/api/v1", api);
app.route("/mcp", mcp);
app.route("/", web);

app.notFound(jsonNotFound);
app.onError(jsonErrorHandler());

export default {
	fetch: app.fetch,
	/** The crons of wrangler.jsonc: every minute the alarms, every 5 minutes the external calendars. */
	async scheduled({ cron }, env) {
		if (cron === "* * * * *") return wakePhones(env);
		console.log("calendar refresh", JSON.stringify(await runCron(env)));
	},
} satisfies ExportedHandler<AppEnv>;
