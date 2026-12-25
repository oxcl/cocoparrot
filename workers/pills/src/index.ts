import { CONTENT_SECURITY_POLICY } from "@coco/web-ui/pages";
import { cocoSecureHeaders, jsonErrorHandler, jsonNotFound, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { logger } from "hono/logger";
import { api } from "./api";
import type { AppEnv } from "./lib";
import { web } from "./web";

/** The Durable Object class behind PUSH_HUB (wrangler.jsonc). */
export { PushHub } from "@coco/push";
export { PillsService } from "./rpc";

const app = new Hono<{ Bindings: AppEnv }>();

app.use("*", logger());
app.use("*", cocoSecureHeaders({ contentSecurityPolicy: CONTENT_SECURITY_POLICY }));
app.use("/api/*", noStore());

app.get("/health", (c) => c.json({ status: "ok", env: c.env.APP_ENV, time: new Date().toISOString() }));

app.route("/api/v1", api);
// What no endpoint answered isn't a page.
app.all("/api/*", jsonNotFound);
app.route("/", web);

app.onError(jsonErrorHandler());

export default app;
