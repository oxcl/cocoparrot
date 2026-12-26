// The pages: signing in, and the lab, which public/lab.js fills.
import { isAuthError, isMfaChallenge, webCompleteMfa, webLogin, webLogout, type WebLoginResult } from "@coco/auth-sdk";
import { ACCENTS } from "@coco/web-ui";
import { Document, Line, LogoutForm, readForm, SignIn, textOf, webUi } from "@coco/web-ui/pages";
import type { Context, Hono } from "hono";
import { bodyLimit } from "hono/body-limit";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { APP, type HonoEnv } from "./lib";

export const ui = webUi({ name: "Coco Lab", accent: ACCENTS.green, mark: "chat", favicon: "/icon.svg", icon: "/icon.svg" });

const LoginPage = ({ error, username }: { error?: string; username?: string }) => (
	<SignIn ui={ui} title="Coco Lab" action="/login" about="Sign in with your Coco account" error={error} button="Sign in">
		<Line name="username" label="Username" value={username} autocomplete="username" autocapitalize="none" required />
		<Line name="password" label="Password" type="password" autocomplete="current-password" required />
	</SignIn>
);

const MfaPage = ({ mfaToken, error }: { mfaToken: string; error?: string }) => (
	<SignIn ui={ui} title="Two-step verification" action="/login/mfa" about="Enter the 6-digit code from your authenticator app, or a recovery code." error={error} button="Verify">
		<input type="hidden" name="mfaToken" value={mfaToken} />
		<Line name="code" label="Code" autocomplete="one-time-code" autocapitalize="none" required autofocus />
	</SignIn>
);

function afterLogin(c: Context<HonoEnv>, r: WebLoginResult, username?: string) {
	if (isMfaChallenge(r)) return c.html(<MfaPage mfaToken={r.mfaToken} />);
	if (!isAuthError(r)) return c.redirect("/", 303);
	const again = (status: ContentfulStatusCode, error: string) => c.html(<LoginPage error={error} username={username} />, status);
	switch (r.error) {
		case "rate_limited":
			return again(429, `Too many attempts. Try again in ${Math.ceil((r.retryAfter ?? 60) / 60)} minute(s).`);
		case "app_not_allowed":
			return again(403, "This account may not use Coco Lab.");
		case "mfa_enrollment_required":
			return again(403, "Turn on two-step verification in the Coco Auth console first.");
		case "mfa_expired":
			return again(401, "That took too long. Sign in again.");
		default:
			return again(401, "Wrong username or password");
	}
}

export function sessionPages(web: Hono<HonoEnv>): void {
	web.use("/login/*", bodyLimit({ maxSize: 16 * 1024 }));
	web.get("/login", (c) => (c.get("identity") ? c.redirect("/") : c.html(<LoginPage />)));
	web.post("/login", async (c) => {
		const form = await readForm(c);
		const username = textOf(form, "username").trim();
		return afterLogin(c, await webLogin(c, { username, password: textOf(form, "password"), app: APP }), username);
	});
	web.post("/login/mfa", async (c) => {
		const form = await readForm(c);
		const mfaToken = textOf(form, "mfaToken");
		const r = await webCompleteMfa(c, { mfaToken, code: textOf(form, "code").trim() });
		if (isAuthError(r) && r.error === "invalid_code") return c.html(<MfaPage mfaToken={mfaToken} error="Wrong code. Try again." />, 401);
		return afterLogin(c, r);
	});
	web.post("/logout", async (c) => {
		await webLogout(c);
		return c.redirect("/login", 303);
	});
}

export const LabPage = ({ name }: { name: string }) => (
	<Document ui={ui} title="Coco Lab">
		<body class="lab">
			<link rel="stylesheet" href="/lab.css" />
			<script src="/lab.js" type="module" />
			<header>
				<h1>Coco Lab</h1>
				<LogoutForm action="/logout" />
			</header>
			<main data-user={name}>
				<section class="talk" aria-label="Talk">
					<div class="bar">
						<button id="mic" class="button primary" type="button">
							Start listening
						</button>
						<div class="hearing">
							<p id="state" role="status">
								The microphone is off
							</p>
							<div class="level">
								<i id="level" />
							</div>
						</div>
					</div>
					<form id="typed">
						<input name="text" class="input" placeholder="Or type what you would say" aria-label="Or type what you would say" autocomplete="off" />
						<button class="button">Send</button>
					</form>
					<p id="problem" class="problem" role="alert" hidden />
					<div id="feed">
						<p class="nothing">Say something. Every setup you switched on gets the same sentence, and you see what each would do and how long it took. Nothing happens on a real phone.</p>
					</div>
				</section>
				<aside>
					<details open>
						<summary>Setups</summary>
						<p class="hint">Tick those to compare. Coco follows the one you choose on the right, and answers through it.</p>
						<div id="setups" />
					</details>
					<details open>
						<summary>Test sentences</summary>
						<p class="hint">Under each sentence, say what Coco should have done, and it is kept here. Then every ticked setup can be tried on all of them.</p>
						<div id="score" />
						<button id="run" class="button" type="button">
							Try them all
						</button>
						<div id="samples" />
					</details>
					<details id="settings">
						<summary>Settings</summary>
						<div id="knobs" />
					</details>
					<details id="chatgpt">
						<summary>ChatGPT</summary>
						<div id="login" />
					</details>
				</aside>
			</main>
		</body>
	</Document>
);
