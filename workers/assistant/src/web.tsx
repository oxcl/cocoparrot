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

export const LabPage = () => (
	<Document ui={ui} title="Coco Lab">
		<body class="lab">
			<link rel="stylesheet" href="/lab.css" />
			<script src="/lab.js" type="module" />
			<header>
				<h1>Coco Lab</h1>
				<LogoutForm action="/logout" />
			</header>
			<main>
				<section aria-label="Talk">
					<div class="modes" role="radiogroup" aria-label="What to try">
						<label>
							<input type="radio" name="mode" value="live" />
							<span>Live</span>
						</label>
						<label>
							<input type="radio" name="mode" value="compare" />
							<span>Compare models</span>
						</label>
					</div>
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
					<div class="knobs">
						<label class="knob">
							<span>Language</span>
							<select id="language" class="input" />
						</label>
						<label class="knob">
							<span id="pausing" />
							<span class="range">
								<input id="pause" type="range" step="50" />
								<output id="paused" />
							</span>
						</label>
					</div>
					<p id="problem" class="problem" role="alert" hidden />
				</section>
				<aside>
					<section class="card">
						<h2>Keys</h2>
						<div id="keys" />
					</section>
					<section class="card" id="assistant">
						<h2>Assistant</h2>
						<label class="knob">
							<span>Its name</span>
							<input id="name" class="input" maxlength={40} autocomplete="off" />
						</label>
						<label class="knob">
							<span>Who decides if it is spoken to</span>
							<select id="gate" class="input" />
						</label>
						<label class="knob">
							<span>Counts as spoken to from</span>
							<span class="range">
								<input id="enough" type="range" min="0.05" max="0.95" step="0.05" />
								<output id="enoughs" />
							</span>
						</label>
						<label class="knob">
							<span>Who answers</span>
							<select id="answerer" class="input" />
						</label>
						<div id="chatgpt" />
						<label class="knob">
							<span>Thinks before it answers</span>
							<select id="thinking" class="input">
								<option value="none">No, fastest</option>
								<option value="low">A little</option>
							</select>
						</label>
						<button id="forget" class="button small" type="button">
							Start a new conversation
						</button>
					</section>
					<details class="card" id="scribe">
						<summary>Scribe settings</summary>
						<div id="settings" />
					</details>
					<section class="card" id="voice">
						<h2>Your voice</h2>
						<div id="teach" />
					</section>
					<details class="card" id="list">
						<summary>
							Models <small id="ticked" />
						</summary>
						<input id="find" class="input" type="search" placeholder="Find a model" aria-label="Find a model" autocomplete="off" />
						<div id="models" />
					</details>
				</aside>
				<div id="feed">
					<p class="nothing" id="intro" />
				</div>
			</main>
		</body>
	</Document>
);
