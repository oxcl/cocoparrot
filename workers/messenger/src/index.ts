import { cocoSecureHeaders, jsonErrorHandler, jsonNotFound, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { logger } from "hono/logger";
import { api } from "./api";
import { deviceApi } from "./device";
import type { AppEnv } from "./lib";
import { web } from "./web";

/** The Durable Object classes behind LIVE_HUB and PUSH_HUB (wrangler.jsonc). */
export { LiveHub } from "@coco/live";
export { PushHub } from "@coco/push";

const app = new Hono<{ Bindings: AppEnv }>();

app.use("*", logger());
app.use("*", cocoSecureHeaders());
app.use("/api/*", noStore());

app.get("/health", (c) => c.json({ status: "ok", env: c.env.APP_ENV, time: new Date().toISOString() }));

app.route("/api/device", deviceApi);
app.route("/api/v1", api);
app.route("/", web);

app.notFound(jsonNotFound);
app.onError(jsonErrorHandler());

export default app;
