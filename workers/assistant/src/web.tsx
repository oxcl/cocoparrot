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

const Drawn = ({ d }: { d: string }) => (
	<svg viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
		<path d={d} />
	</svg>
);
const MIC = "M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3ZM5 11v1a7 7 0 0 0 14 0v-1M12 19v3";
const SETTINGS = "M4 7h9M19 7h1M4 17h1M11 17h9M16 4.5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5ZM8 14.5a2.5 2.5 0 1 1 0 5 2.5 2.5 0 0 1 0-5Z";
const NEW = "M12 5v14M5 12h14";
const CLOSE = "M6 6l12 12M18 6L6 18";

/** A conversation, with the microphone under it. Everything one sets once is behind the button at the top. */
export const LabPage = () => (
	<Document ui={ui} title="Coco Lab">
		<body class="lab">
			<link rel="stylesheet" href="/lab.css" />
			<script src="/lab.js" type="module" />
			<header>
				<select id="answerer" class="input" aria-label="Who answers" />
				<button id="forget" class="round" type="button" aria-label="New conversation" title="New conversation">
					<Drawn d={NEW} />
				</button>
				<button id="open" class="round" type="button" aria-label="Settings" title="Settings">
					<Drawn d={SETTINGS} />
				</button>
			</header>
			<main>
				<div id="start" />
				<div id="feed" />
			</main>
			<footer>
				<p id="problem" role="alert" hidden />
				<div class="talk">
					<p id="state" role="status">
						Tap to talk
					</p>
					<button id="mic" type="button" aria-label="Start listening" aria-pressed="false">
						<Drawn d={MIC} />
					</button>
				</div>
			</footer>
			<dialog id="sheet" aria-labelledby="settings-title">
				<div class="top">
					<h2 id="settings-title">Settings</h2>
					<button id="close" class="round" type="button" aria-label="Close">
						<Drawn d={CLOSE} />
					</button>
				</div>
				<p id="wrong" class="failed" role="alert" />
				<details name="settings" id="accounts">
					<summary>Accounts</summary>
					<div class="fields">
						<p>
							Cloudflare: connected<small>Its daily free use pays for Clef and for DeepSeek on Cloudflare.</small>
						</p>
						<div id="chatgpt" />
						<div id="keys" />
					</div>
				</details>
				<details name="settings" id="voice">
					<summary>Your voice</summary>
					<div class="fields">
						<div id="teach" />
						<div id="knowing" />
					</div>
				</details>
				<details name="settings">
					<summary>The assistant</summary>
					<div class="fields">
						<label class="knob">
							<span>Its name</span>
							<input id="name" class="input" maxlength={40} autocomplete="off" />
						</label>
						<label class="knob">
							<span>Thinks before it answers</span>
							<select id="thinking" class="input">
								<option value="none">No, fastest</option>
								<option value="low">A little</option>
							</select>
						</label>
						<label class="knob">
							<span>Who decides if it is spoken to</span>
							<select id="gate" class="input" />
						</label>
						<label class="knob">
							<span>
								Answers when this sure<small>Higher answers less often by mistake, and misses more.</small>
							</span>
							<span class="range">
								<input id="enough" type="range" min="0.05" max="0.95" step="0.05" />
								<output id="enoughs" />
							</span>
						</label>
						<label class="check">
							<input id="early" type="checkbox" />
							<span>
								Answers without waiting for Scribe<small>Clef says at each pause whether you have finished. If you go on, the answer is dropped.</small>
							</span>
						</label>
						<label class="knob">
							<span>
								You have finished when this sure<small>Lower is faster, and answers more often before you are done. After half a second of silence it answers anyway.</small>
							</span>
							<span class="range">
								<input id="finished" type="range" min="0.05" max="0.95" step="0.05" />
								<output id="finisheds" />
							</span>
						</label>
					</div>
				</details>
				<details name="settings">
					<summary>Listening</summary>
					<div class="fields">
						<label class="knob">
							<span>Language</span>
							<select id="language" class="input" />
						</label>
						<div id="settings" class="fields" />
					</div>
				</details>
				<LogoutForm action="/logout" />
			</dialog>
		</body>
	</Document>
);
