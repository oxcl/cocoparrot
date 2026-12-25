// Signing in and out. Coco Auth does the throttling and never says whether a username exists.
import { isAuthError, isMfaChallenge, webCompleteMfa, webLogin, webLogout, type WebLoginResult } from "@coco/auth-sdk";
import { Line, readForm, SignIn, textOf } from "@coco/web-ui/pages";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { APP, APP_NAME } from "../lib";
import { ui, type Ctx, type Web } from "./view";

const LoginPage = ({ error, username }: { error?: string; username?: string }) => (
	<SignIn ui={ui} title={APP_NAME} action="/login" about="Sign in with your Coco account" error={error} button="Sign in">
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

function afterLogin(c: Ctx, r: WebLoginResult, username?: string) {
	if (isMfaChallenge(r)) return c.html(<MfaPage mfaToken={r.mfaToken} />);
	if (!isAuthError(r)) return c.redirect("/", 303);
	const again = (status: ContentfulStatusCode, error: string) => c.html(<LoginPage error={error} username={username} />, status);
	switch (r.error) {
		case "rate_limited":
			return again(429, `Too many attempts. Try again in ${Math.ceil((r.retryAfter ?? 60) / 60)} minute(s).`);
		case "app_not_allowed":
			return again(403, `This account may not use ${APP_NAME}.`);
		case "mfa_enrollment_required":
			return again(403, "Turn on two-step verification in the Coco Auth console first.");
		case "mfa_expired":
			return again(401, "That took too long. Sign in again.");
		default:
			return again(401, "Wrong username or password");
	}
}

export function sessionPages(web: Web): void {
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
