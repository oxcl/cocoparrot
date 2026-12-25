// The web app: plain server-rendered pages over the same code as the API, drawn with @coco/web-ui. Everything works
// without scripts. Sign-in goes through Coco Auth.
import { cocoAuth } from "@coco/auth-sdk";
import { Button, inBackground, readForm, UI_PATH } from "@coco/web-ui/pages";
import { Hono } from "hono";
import { bodyLimit } from "hono/body-limit";
import { csrf } from "hono/csrf";
import { HTTPException } from "hono/http-exception";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { APP, HttpError } from "../lib";
import { noStore } from "@coco/worker-kit";
import { contactFormPages } from "./contact-form";
import { contactPages } from "./contacts";
import { sessionPages } from "./session";
import { settingsPages } from "./settings";
import { show, ui, type Ctx, type WebEnv } from "./view";

export const web = new Hono<WebEnv>();

// Before anything that asks who it is: the sign-in page needs them too.
web.get(UI_PATH, ui.serve);

web.use("*", noStore());
web.use("*", csrf());
web.use(
	"*",
	bodyLimit({
		maxSize: 256 * 1024,
		onError: () => {
			throw new HttpError(413, "That is too large");
		},
	}),
);
web.use("*", cocoAuth({ app: APP, optional: true }));

sessionPages(web);

web.use("*", async (c, next) => {
	if (!c.get("identity")) {
		if (c.req.method === "GET") return c.redirect("/login");
		// What was written is shown, so that it can be copied and isn't lost with the session.
		c.set("typed", { action: "", values: await readForm(c), error: "", status: 401, placed: false });
		throw new HttpError(401, "You were signed out, so nothing was saved. Sign in and send it again.");
	}
	await next();
});

// The form first: "new" is no one's id.
contactFormPages(web);
contactPages(web);
settingsPages(web);

function problem(c: Ctx, status: ContentfulStatusCode, message: string): Response | Promise<Response> {
	if (inBackground(c)) return c.json({ error: message }, status);
	c.set("typed", { action: "", values: c.get("typed")?.values ?? new FormData(), error: message, status, placed: false });
	const signedIn = !!c.get("identity");
	return show(
		c,
		{ title: status === 404 ? "Not found" : "That didn't work", path: "/" },
		<Button href={signedIn ? "/" : "/login"} kind="primary">
			{signedIn ? "Go to Contacts" : "Sign in"}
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
