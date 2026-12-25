import { cocoAuth } from "@coco/auth-sdk";
import { ACCENTS, Gate, Page, pageHeaders, webAssets } from "@coco/web-ui";
import { HttpError } from "@coco/worker-kit";
import { Hono } from "hono";
import { csrf } from "hono/csrf";
import { APP } from "../auth";
import { ICON, MARK, NAME, type WebEnv } from "./layout";
import { mailbox } from "./mailbox";
import { settings } from "./settings";
import { signIn } from "./signin";

/** The web app: plain forms and links, rendered here with the suite's components (@coco/web-ui). */
export const web = new Hono<WebEnv>();

web.route("/", webAssets(ACCENTS.red, "chat", "paper"));
web.use("*", pageHeaders());
web.use("*", csrf());
// The browser's Coco Auth session (HttpOnly cookies set by /login, refreshed transparently). Optional here so the
// sign-in pages work without it; requireLogin sends signed-out visitors to /login.
web.use("*", cocoAuth({ app: APP, optional: true }));

web.route("/", signIn);
web.route("/", mailbox);
web.route("/", settings);

web.onError((err, c) => {
	// Ours (ApiError) and Coco Auth's refusals (a taken username, a password it won't have) alike.
	if (!(err instanceof HttpError)) throw err;
	return c.html(
		<Page title="Error" app={NAME} icon={ICON}>
			<Gate app={NAME} mark={MARK} lead={err.message}>
				<a class="btn" href="/">
					Back to messages
				</a>
			</Gate>
		</Page>,
		err.status,
	);
});
