// The lab for the next Coco Assistant (docs/assistant/LAB.md): one page behind a Coco sign-in.
import { cocoAuth } from "@coco/auth-sdk";
import { CONTENT_SECURITY_POLICY, UI_PATH } from "@coco/web-ui/pages";
import { cocoSecureHeaders, jsonErrorHandler, jsonNotFound, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { csrf } from "hono/csrf";
import { logger } from "hono/logger";
import { api } from "./api";
import { LIVE_HOST } from "./services";
import { APP, type HonoEnv } from "./lib";
import { LabPage, sessionPages, ui } from "./web";

export { Lab } from "./lab";

const app = new Hono<HonoEnv>();
app.use("*", logger());
app.use("*", cocoSecureHeaders({ contentSecurityPolicy: { ...CONTENT_SECURITY_POLICY, connectSrc: ["'self'", LIVE_HOST] }, crossOriginEmbedderPolicy: true, permissionsPolicy: { microphone: ["self"] } }));
app.get("/health", (c) => c.json({ status: "ok", env: c.env.APP_ENV, time: new Date().toISOString() }));
app.get(UI_PATH, ui.serve);
app.use("*", noStore());

app.use("/api/*", cocoAuth({ app: APP }));
app.route("/api", api);
app.all("/api/*", jsonNotFound);

app.use("*", csrf());
app.use("*", cocoAuth({ app: APP, optional: true }));
sessionPages(app);
app.get("/", (c) => (c.get("identity") ? c.html(<LabPage />) : c.redirect("/login")));
app.notFound(jsonNotFound);
app.onError(jsonErrorHandler());

export default app;
