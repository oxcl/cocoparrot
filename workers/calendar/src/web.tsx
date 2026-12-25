// The web app: sign-in through Coco Auth and the page that public/js fills from /api/v1 with the same cookies.
import { cocoAuth, isAuthError, isMfaChallenge, webCompleteMfa, webLogin, webLogout, type Identity, type WebLoginResult } from "@coco/auth-sdk";
import { ACCENTS, MfaPage, pageHeaders, SignInPage, webAssets } from "@coco/web-ui";
import { noStore } from "@coco/worker-kit";
import { Hono, type Context } from "hono";
import { csrf } from "hono/csrf";
import { APP, type AppEnv } from "./lib";

type WebEnv = { Bindings: AppEnv; Variables: { identity: Identity } };

export const web = new Hono<WebEnv>();

web.route("/", webAssets(ACCENTS.blue, "calendar"));
web.use("*", noStore(), pageHeaders());
web.use("*", csrf());
// The browser's Coco Auth session (HttpOnly cookies set by /login, refreshed transparently). Optional here so the
// sign-in pages work without it.
web.use("*", cocoAuth({ app: APP, optional: true }));

// The tab shows the app's own icon.
const NAME = "Coco Calendar";
const LOOK = { app: NAME, mark: "calendar", icon: "/favicon.png" } as const;

web.get("/", (c) => {
	const identity = c.get("identity");
	if (!identity) return c.redirect("/login");
	return c.html(
		<html lang="en">
			<head>
				<meta charset="utf-8" />
				<meta name="viewport" content="width=device-width, initial-scale=1" />
				<title>{NAME}</title>
				<link rel="icon" href={LOOK.icon} />
				<link rel="stylesheet" href="/coco.css" />
				<link rel="stylesheet" href="/app.css" />
				<script src="/coco.js" defer></script>
				<script type="module" src="/js/main.js"></script>
			</head>
			<body>
				<div id="app" class="shell" data-user={identity.username}>
					<noscript>Coco Calendar needs JavaScript.</noscript>
				</div>
			</body>
		</html>,
	);
});

// ---------- Auth ----------

web.get("/login", (c) => (c.get("identity") ? c.redirect("/") : c.html(<LoginPage />)));

const LoginPage = ({ error }: { error?: string }) => <SignInPage {...LOOK} error={error} />;

/** Sign-in outcome → page. Coco Auth does the throttling and never says whether a username exists. */
function afterLogin(c: Context<WebEnv>, r: WebLoginResult) {
	if (isMfaChallenge(r)) return c.html(<MfaPage {...LOOK} mfaToken={r.mfaToken} />);
	if (!isAuthError(r)) return c.redirect("/");
	switch (r.error) {
		case "rate_limited":
			return c.html(<LoginPage error={`Too many attempts. Try again in ${Math.ceil((r.retryAfter ?? 60) / 60)} minute(s).`} />, 429);
		case "app_not_allowed":
			return c.html(<LoginPage error="This account may not use Coco Calendar." />, 403);
		case "mfa_enrollment_required":
			return c.html(<LoginPage error="Turn on two-step verification in the Coco Auth console first." />, 403);
		case "mfa_expired":
			return c.html(<LoginPage error="That took too long. Sign in again." />, 401);
		default:
			return c.html(<LoginPage error="Wrong username or password" />, 401);
	}
}

web.post("/login", async (c) => {
	const form = await c.req.parseBody();
	return afterLogin(c, await webLogin(c, { username: String(form.username ?? "").trim(), password: String(form.password ?? ""), app: APP }));
});

web.post("/login/mfa", async (c) => {
	const form = await c.req.parseBody();
	const mfaToken = String(form.mfaToken ?? "");
	const r = await webCompleteMfa(c, { mfaToken, code: String(form.code ?? "") });
	if (isAuthError(r) && r.error === "invalid_code") return c.html(<MfaPage {...LOOK} mfaToken={mfaToken} error="Wrong code. Try again." />, 401);
	return afterLogin(c, r);
});

web.post("/logout", async (c) => {
	await webLogout(c);
	return c.redirect("/login");
});
