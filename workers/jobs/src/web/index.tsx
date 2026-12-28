// The web app: plain server-rendered pages over the same code as the API. Everything but copying works
// without scripts. Sign-in goes through Coco Auth, and only the owner gets past it.
import { cocoAuth } from "@coco/auth-sdk";
import { Button, LogoutForm, readForm, UI_PATH } from "@coco/web-ui/pages";
import { noStore } from "@coco/worker-kit";
import { Hono } from "hono";
import { bodyLimit } from "hono/body-limit";
import { csrf } from "hono/csrf";
import { HTTPException } from "hono/http-exception";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { isAssisted } from "../agents";
import { callerOf, isOwner } from "../caller";
import { settleAfterChange } from "../jobs/settle";
import { APP, HttpError } from "../lib";
import { DOCUMENT_MAX } from "../profile/documents";
import { activityPages } from "./activity";
import { agentPages } from "./agents";
import { chatPages } from "./chat";
import { connectPages } from "./connect";
import { controlPages } from "./control";
import { searchPages } from "./search";
import { entryPages } from "./entry";
import { jobPages } from "./job";
import { jobListPages } from "./jobs";
import { resumePages } from "./resume";
import { profilePages } from "./profile";
import { loginFor, sessionPages } from "./session";
import { todayPages } from "./today";
import { show, ui, type Ctx, type WebEnv } from "./view";

export const web = new Hono<WebEnv>();

// Before anything that asks who it is: the sign-in page needs them too.
web.get(UI_PATH, ui.serve);

web.use("*", noStore());
web.use("*", csrf());

const tooLarge = (max: number) =>
	bodyLimit({
		maxSize: max * 1024 * 1024,
		onError: () => {
			throw new HttpError(413, `That is too large: at most ${max} MB`);
		},
	});
const [formLimit, fileLimit] = [tooLarge(2), tooLarge(DOCUMENT_MAX / 1024 / 1024 + 1)];
web.use("*", (c, next) => (c.req.path.endsWith("/documents") || c.req.path === "/profile/photo" ? fileLimit : formLimit)(c, next));

web.use("*", cocoAuth({ app: APP, optional: true }));

sessionPages(web);

web.use("*", async (c, next) => {
	const identity = c.get("identity");
	if (!identity) {
		if (c.req.method === "GET") return c.redirect(loginFor(c));
		// What was written is shown, so that it can be copied and isn't lost with the session.
		c.set("typed", { action: "", values: await readForm(c), error: "", status: 401, placed: false });
		throw new HttpError(401, "You were signed out, so nothing was saved. Sign in and send it again.");
	}
	const caller = await callerOf(c.env, identity);
	if (!caller || !isOwner(caller)) throw new HttpError(403, "Coco Jobs is only for its owner.");
	c.set("owner", caller);
	c.set("assisted", await isAssisted(c.env));
	await next();
	if (c.req.method !== "GET" && c.res.status < 400) await settleAfterChange(c.env);
});

for (const pages of [todayPages, chatPages, jobListPages, jobPages, profilePages, resumePages, entryPages, activityPages, agentPages, connectPages, controlPages, searchPages]) pages(web);

function problem(c: Ctx, status: ContentfulStatusCode, message: string): Promise<Response> {
	const typed = c.get("typed");
	c.set("typed", { action: "", values: typed?.values ?? new FormData(), error: message, status, placed: false });
	const owner = c.get("owner");
	return show(
		c,
		{ title: status === 404 ? "Not found" : "That didn't work", path: "/" },
		<div class="actions">
			{owner ? (
				<Button href="/" icon="today">
					Go to Today
				</Button>
			) : (
				<Button href="/login" kind="primary">
					Sign in
				</Button>
			)}
			{!owner && c.get("identity") && <LogoutForm action="/logout" />}
		</div>,
	);
}

web.all("*", (c) => problem(c, 404, "There is no such page."));

web.onError((err, c) => {
	if (err instanceof HttpError) return problem(c, err.status, err.message);
	if (err instanceof HTTPException) return err.getResponse();
	console.error("unhandled", c.req.method, c.req.path, err);
	return problem(c, 500, "Something went wrong. Try again in a moment.");
});
