// The pages of Coco Cloud: what is on, who does the AI, and what the server is. Drawn with @coco/web-ui like every app's; everything
// works without scripts.
import { cocoAuth } from "@coco/auth-sdk";
import { Button, inBackground, readForm, UI_PATH } from "@coco/web-ui/pages";
import { HttpError, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { bodyLimit } from "hono/body-limit";
import { csrf } from "hono/csrf";
import { HTTPException } from "hono/http-exception";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { aiPages } from "./ai";
import { appsPages } from "./apps";
import { serverPages } from "./server";
import { sessionPages } from "./session";
import { APP, type CloudEnv, type Ctx, show, ui } from "./view";

export const web = new Hono<CloudEnv>();

// Before anything that asks who it is: the sign-in page needs them too.
web.get(UI_PATH, ui.serve);

web.use("*", noStore());
web.use("*", csrf());
web.use(
	"*",
	bodyLimit({
		maxSize: 64 * 1024,
		onError: () => {
			throw new HttpError(413, "That is too large");
		},
	}),
);
web.use("*", cocoAuth({ app: APP, optional: true }));

sessionPages(web);

web.use("*", async (c, next) => {
	const who = c.get("identity");
	if (!who) {
		if (c.req.method === "GET") return c.redirect("/login");
		c.set("typed", { action: "", values: await readForm(c), error: "", status: 401, placed: false });
		throw new HttpError(401, "You were signed out, so nothing was saved. Sign in and send it again.");
	}
	if (who.kind !== "owner" || who.via !== "session") throw new HttpError(403, "Only the owner can use Coco Cloud");
	await next();
});

appsPages(web);
aiPages(web);
serverPages(web);

function problem(c: Ctx, status: ContentfulStatusCode, message: string): Response | Promise<Response> {
	if (inBackground(c)) return c.json({ error: message }, status);
	// What was typed is not shown: there may be a key in it.
	c.set("typed", { action: "", values: new FormData(), error: message, status, placed: false });
	const signedIn = !!c.get("identity");
	return show(
		c,
		{ title: status === 404 ? "Not found" : "That didn't work", path: "/" },
		<Button href={signedIn ? "/" : "/login"} kind="primary">
			{signedIn ? "Go to Apps" : "Sign in"}
		</Button>,
	);
}

web.all("*", (c) => problem(c, 404, "There is no such page."));

web.onError((err, c) => {
	if (err instanceof HttpError) return problem(c, err.status, err.message);
	if (err instanceof HTTPException) return err.getResponse();
	console.error("unhandled", c.req.method, c.req.path, err);
	return problem(c, 500, "Something went wrong. Try again in a moment.");
});
