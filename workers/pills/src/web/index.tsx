// The web app: plain server-rendered pages over the same code as the API (@coco/web-ui/pages). Sign-in goes through
// Coco Auth.
import { cocoAuth } from "@coco/auth-sdk";
import { Button, LogoutForm, readForm, UI_PATH } from "@coco/web-ui/pages";
import { HttpError, noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { bodyLimit } from "hono/body-limit";
import { csrf } from "hono/csrf";
import { HTTPException } from "hono/http-exception";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { APP } from "../lib";
import { historyPages } from "./history";
import { pillPages } from "./pills";
import { sessionPages } from "./session";
import { settingsPages } from "./settings";
import { todayPages } from "./today";
import { show, ui, type Ctx, type WebEnv } from "./view";

export const web = new Hono<WebEnv>();

// Before anything that asks who it is: the sign-in page needs them too.
web.get(UI_PATH, ui.serve);

web.use("*", noStore());
web.use("*", csrf());
web.use(
	"*",
	bodyLimit({
		maxSize: 64 * 1024,
		onError: () => {
			throw new HttpError(413, "That is too much text for one form");
		},
	}),
);
web.use("*", cocoAuth({ app: APP, optional: true }));

sessionPages(web);

web.use("*", async (c, next) => {
	if (c.get("identity")) return next();
	if (c.req.method === "GET") return c.redirect("/login");
	// What was written is shown, so that it can be copied and isn't lost with the session.
	c.set("typed", { action: "", values: await readForm(c), error: "", status: 401, placed: false });
	throw new HttpError(401, "You were signed out, so nothing was saved. Sign in and send it again.");
});

for (const pages of [todayPages, pillPages, historyPages, settingsPages]) pages(web);

function problem(c: Ctx, status: ContentfulStatusCode, message: string): Promise<Response> {
	const typed = c.get("typed");
	c.set("typed", { action: "", values: typed?.values ?? new FormData(), error: message, status, placed: false });
	const signedIn = !!c.get("identity");
	return show(
		c,
		{ title: status === 404 ? "Not found" : "That didn't work", path: "/" },
		<div class="actions">
			{signedIn ? (
				<Button href="/" icon="today">
					Go to Today
				</Button>
			) : (
				<Button href="/login" kind="primary">
					Sign in
				</Button>
			)}
			{signedIn && <LogoutForm action="/logout" />}
		</div>,
	);
}

web.all("*", (c) => problem(c, 404, "There is no such page."));

web.onError((err, c) => {
	if (err instanceof HttpError) return problem(c, err.status, err.message);
	if (err instanceof HTTPException) return problem(c, err.status, "This form was sent from another site, so it was not accepted.");
	console.error(err);
	return problem(c, 500, "Something went wrong here. Try again.");
});
