// Signing in and out. Coco Auth does the throttling and never says whether a username exists.
import { isAuthError, isMfaChallenge, webCompleteMfa, webLogin, webLogout, type WebLoginResult } from "@coco/auth-sdk";
import { Line, readForm, SignIn, textOf } from "@coco/web-ui/pages";
import type { ContentfulStatusCode } from "hono/utils/http-status";
import { APP } from "../lib";
import { AUTHORIZE_PATH } from "../oauth";
import { ui, type Ctx, type Web } from "./view";

/** Where to go after signing in. Only approving an assistant is worth coming back to; nothing else is taken from the address. */
const nextOf = (c: Ctx): string => {
	const next = c.req.query("next") ?? "";
	return next.startsWith(`${AUTHORIZE_PATH}?`) ? next : "/";
};
const withNext = (path: string, next: string) => (next === "/" ? path : `${path}?next=${encodeURIComponent(next)}`);

/** The sign-in page for who wanted to see this one. */
export function loginFor(c: Ctx): string {
	const { pathname, search } = new URL(c.req.url);
	return withNext("/login", pathname === AUTHORIZE_PATH ? pathname + search : "/");
}

const LoginPage = ({ error, next }: { error?: string; next: string }) => (
	<SignIn ui={ui} title="Coco Jobs" action={withNext("/login", next)} about="Sign in with your Coco account" error={error} button="Sign in">
		<Line name="username" label="Username" autocomplete="username" autocapitalize="none" required />
		<Line name="password" label="Password" type="password" autocomplete="current-password" required />
	</SignIn>
);

const MfaPage = ({ mfaToken, error, next }: { mfaToken: string; error?: string; next: string }) => (
	<SignIn ui={ui} title="Two-step verification" action={withNext("/login/mfa", next)} about="Enter the 6-digit code from your authenticator app, or a recovery code." error={error} button="Verify">
		<input type="hidden" name="mfaToken" value={mfaToken} />
		<Line name="code" label="Code" autocomplete="one-time-code" autocapitalize="none" required autofocus />
	</SignIn>
);

function afterLogin(c: Ctx, r: WebLoginResult) {
	if (isMfaChallenge(r)) return c.html(<MfaPage mfaToken={r.mfaToken} next={nextOf(c)} />);
	if (!isAuthError(r)) return c.redirect(nextOf(c), 303);
	const again = (status: ContentfulStatusCode, error: string) => c.html(<LoginPage error={error} next={nextOf(c)} />, status);
	switch (r.error) {
		case "rate_limited":
			return again(429, `Too many attempts. Try again in ${Math.ceil((r.retryAfter ?? 60) / 60)} minute(s).`);
		case "app_not_allowed":
			return again(403, "This account may not use Coco Jobs.");
		case "mfa_enrollment_required":
			return again(403, "Turn on two-step verification in the Coco Auth console first.");
		case "mfa_expired":
			return again(401, "That took too long. Sign in again.");
		default:
			return again(401, "Wrong username or password");
	}
}

export function sessionPages(web: Web): void {
	web.get("/login", (c) => (c.get("identity") ? c.redirect(nextOf(c)) : c.html(<LoginPage next={nextOf(c)} />)));

	web.post("/login", async (c) => {
		const form = await readForm(c);
		return afterLogin(c, await webLogin(c, { username: textOf(form, "username").trim(), password: textOf(form, "password"), app: APP }));
	});

	web.post("/login/mfa", async (c) => {
		const form = await readForm(c);
		const mfaToken = textOf(form, "mfaToken");
		const r = await webCompleteMfa(c, { mfaToken, code: textOf(form, "code") });
		if (isAuthError(r) && r.error === "invalid_code") return c.html(<MfaPage mfaToken={mfaToken} error="Wrong code. Try again." next={nextOf(c)} />, 401);
		return afterLogin(c, r);
	});

	web.post("/logout", async (c) => {
		await webLogout(c);
		return c.redirect("/login", 303);
	});
}
