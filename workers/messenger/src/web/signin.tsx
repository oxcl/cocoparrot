import { isAuthError, isMfaChallenge, webCompleteMfa, webLogin, webLogout, type WebLoginResult } from "@coco/auth-sdk";
import { endLive } from "@coco/live";
import { MfaPage, SignInPage } from "@coco/web-ui";
import { Hono, type Context } from "hono";
import { APP, localUser } from "../auth";
import { ICON, MARK, NAME, signedIn, type WebEnv } from "./layout";

export const signIn = new Hono<WebEnv>();

const LoginPage = ({ error }: { error?: string }) => <SignInPage app={NAME} mark={MARK} icon={ICON} error={error} />;

/** Sign-in outcome → page. Coco Auth does the throttling and never says whether a username exists. */
function afterLogin(c: Context<WebEnv>, r: WebLoginResult) {
	if (isMfaChallenge(r)) return c.html(<MfaPage app={NAME} mark={MARK} icon={ICON} mfaToken={r.mfaToken} />);
	if (!isAuthError(r)) return c.redirect("/");
	switch (r.error) {
		case "rate_limited":
			return c.html(<LoginPage error={`Too many attempts. Try again in ${Math.ceil((r.retryAfter ?? 60) / 60)} minute(s).`} />, 429);
		case "app_not_allowed":
			return c.html(<LoginPage error="This account may not use Coco Messenger." />, 403);
		case "mfa_enrollment_required":
			return c.html(<LoginPage error="Turn on two-step verification in the Coco Auth console first." />, 403);
		case "mfa_expired":
			return c.html(<LoginPage error="That took too long. Sign in again." />, 401);
		default:
			return c.html(<LoginPage error="Wrong username or password" />, 401);
	}
}

signIn.get("/login", (c) => (signedIn(c) ? c.redirect("/") : c.html(<LoginPage />)));

signIn.post("/login", async (c) => {
	const form = await c.req.parseBody();
	return afterLogin(c, await webLogin(c, { username: String(form.username ?? "").trim(), password: String(form.password ?? ""), app: APP }));
});

signIn.post("/login/mfa", async (c) => {
	const form = await c.req.parseBody();
	const mfaToken = String(form.mfaToken ?? "");
	const r = await webCompleteMfa(c, { mfaToken, code: String(form.code ?? "") });
	if (isAuthError(r) && r.error === "invalid_code") return c.html(<MfaPage app={NAME} mark={MARK} icon={ICON} mfaToken={mfaToken} error="Wrong code. Try again." />, 401);
	return afterLogin(c, r);
});

signIn.post("/logout", async (c) => {
	const identity = signedIn(c);
	await webLogout(c);
	// Other tabs of this browser had the same sign-in.
	if (identity?.sessionId) await endLive(c.env, (await localUser(c.env, identity)).id, identity.sessionId);
	return c.redirect("/login");
});
