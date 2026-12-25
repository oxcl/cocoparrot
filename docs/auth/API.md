# Coco Auth — API reference

Coco Auth is the one identity service of the Coco suite: users, passwords, sessions, API keys and two-step
verification for every app. Worker `coco-auth` (`workers/auth`), public origin `https://auth.cocoparrot.com`,
database D1 `coco-auth`. The architecture decision is in [`docs/ARCHITECTURE.md`](../ARCHITECTURE.md) §2–4.

- Android apps, CLIs and the owner console talk to the **public HTTP API** below.
- Product workers (mail, messenger, …) talk to the **`AuthService` RPC entrypoint** over a service binding, through
  `@coco/auth-sdk` (`packages/auth-sdk`). RPC is not reachable over HTTP.

Conventions: JSON bodies (`Content-Type: application/json`, max 16 KB). Times are Unix epoch **milliseconds**; user
ids are integers. Errors are `{ "error": "<snake_case_code>", "message"?: "human text" }` (plus `retryAfter` for
`rate_limited`). Every response has `Cache-Control: no-store`, `X-Content-Type-Options: nosniff`,
`Referrer-Policy: no-referrer`. No CORS: apps are native and the console is same-origin.

## Security model

| Thing | Format | Lifetime | Stored as |
|---|---|---|---|
| Password | 12–256 characters, not in the embedded common-password list, at least 5 distinct characters, must not contain the username | until changed | argon2id (m = 19456 KiB, t = 2, p = 1, 32-byte tag, 16-byte salt) over HMAC-SHA256(pepper, password); PHC string `$argon2id$v=19$m=19456,t=2,p=1,pep=<pepperId>$<salt>$<tag>` |
| Access token | JWT, `alg: EdDSA` (Ed25519), header `kid`, `typ: JWT` | 10 minutes | not stored |
| Refresh token | `crt_<sessionId>.<32 random bytes base64url>` | 30 days idle, 180 days absolute; rotated on every use | SHA-256 hex of the secret |
| API key | `ck_<32 random bytes base64url>` | until revoked | SHA-256 hex of the whole key |
| MFA challenge | `mfa_<32 random bytes base64url>` | 5 minutes, 5 tries | SHA-256 hex |
| App code | `hop_<32 random bytes base64url>` | 60 seconds, single use, for one app | SHA-256 hex |
| TOTP seed | 160-bit, base32 | until turned off | AES-256-GCM, key = HKDF-SHA256(pepper secret, "coco-auth", "totp-secret-v1"), user id as associated data; `v1.<pepperId>.<iv>.<ct>` |
| Recovery codes | 10 × 80-bit, shown as `xxxx-xxxx-xxxx-xxxx` (base32) | single use | SHA-256 hex |

Access-token claims: `iss` (= `ISSUER`), `sub` (user id as string), `sid` (session id), `usr` (username), `knd`
(`owner|member|agent`), `app` (the app the session was opened for), `iat`, `exp`, `jti`. Verification keys:
`GET /.well-known/jwks.json`. A valid signature is not enough: `authenticate` also checks that the session is live
and the user enabled, so revocation is immediate for products (which always ask Coco Auth).

- **Users.** `username` is unique and case-insensitive (`^[a-z0-9][a-z0-9._-]{2,63}$` for new users; sign-in
  lower-cases the input). `kind` = `owner | member | agent`. Exactly one owner (a partial unique index enforces it).
  Agents never sign in with a password, only with API keys.
- **App access.** `user_apps` rows say which apps a member or agent may use; the owner may use every app listed in
  the `APPS` var. The pseudo-app `console` (the owner console at `/`) is open to every user who can sign in.
- **Password hashing.** argon2id from the openpgpjs `argon2id` package; its `.wasm` files are imported as modules
  (Workers forbid compiling WebAssembly from bytes). Measured in workerd (vitest-pool-workers, this container):
  55–75 ms per hash at the OWASP minimum parameters; a full `/v1/login` under `wrangler dev` takes 75–95 ms. For
  comparison: pure-JS argon2id (`@noble/hashes`) 150–180 ms, PBKDF2-SHA256 100k 15 ms. The wasm module reserves a
  65 MB linear memory per isolate (within the 128 MB limit). A hash whose parameters or pepper id are not the current
  ones is re-hashed after the next successful sign-in.
- **Timing.** Unknown usernames, agents and disabled users run the same argon2id work against a dummy salt, and get
  the same `401 invalid_credentials` body. Error bodies never say whether a username exists.
- **Throttling.** Failed password sign-ins, failed second steps, failed `/v1/password` and `/v1/mfa/totp/disable`
  checks and bad setup tokens are recorded in `auth_attempts`. Over a sliding 15 minutes: 10 failures per IP or 20 per
  username → `429 {error:"rate_limited", retryAfter}` (+ `Retry-After` header), even for the right password. A
  successful sign-in clears that username's failures. The IP is `CF-Connecting-IP` (HTTP) or `ClientInfo.ip` (RPC;
  without it only the username limit applies).
- **Refresh rotation and reuse detection.** Using a refresh token returns a new pair and invalidates the old secret.
  The previous secret presented again within 30 s → `409 refresh_superseded` (a racing duplicate; the session lives).
  An older secret this session already rotated away from (after the grace period) means the token was copied: the
  session is revoked and the caller gets `401 invalid_grant`. A secret that was never issued only gets
  `401 invalid_grant` and revokes nothing, so knowing a session id (the `sid` claim) is not enough to end a session.
  For the same reason `POST /v1/logout` with a body accepts only a real refresh token, never a bare session id.
- **Signing in another app on the same phone.** A phone app that is signed in can get a one-time code for another Coco
  app; that app opens its own session with it, without a password or second step. The code is given only for a *refresh
  token*, which nothing but Coco Auth ever sees: with an access token, any product server could open sessions for the
  other products. Only `android` sessions can ask, never the console's, and never for the console. The app access and
  `REQUIRE_OWNER_MFA` rules of a password sign-in apply. The new session ends when the first one would have (180 days
  after the password was typed), so codes can't keep an account signed in for ever; apart from that the two are
  independent. On the phone, `PhoneSignIn.kt` (`android/core/auth`) hands the code over: both apps check that the other is
  signed with the same key, and the person confirms with "Continue as …".
- **Two-step verification.** TOTP (RFC 6238: SHA-1, 6 digits, 30 s, ±1 step; each step accepted once per user) plus
  10 single-use recovery codes. Optional; `REQUIRE_OWNER_MFA="true"` makes the owner turn it on before signing in to
  any app but `console`, and forbids turning it off.
- **Revocation.** Changing your password revokes your other sessions. An owner password reset of a member revokes all
  of that member's sessions. Disabling a user revokes their sessions and API keys (re-enabling does not bring keys
  back).

## HTTP API

Authenticated endpoints take `Authorization: Bearer <access JWT | ck_ key>`. Endpoints marked **(session)** need an
access token of a real sign-in session; an API key gets `403 session_required`. Missing/invalid credentials:
`401 {error:"unauthenticated"}` with `WWW-Authenticate: Bearer realm="coco"`.

```
TokenResponse = {accessToken, refreshToken, tokenType:"Bearer", expiresIn, session:{id}, user:User}
User          = {id, username, kind, apps:[...], mfa:boolean, disabled:boolean, createdAt}
Session       = {id, app, clientKind, clientName, createdAt, lastUsedAt}
Key           = {id, userId, name, createdAt, lastUsedAt|null, revokedAt|null}
```

| Method & path | Auth | Body | Success | Errors |
|---|---|---|---|---|
| `GET /health` | – | – | `{ok:true}` | |
| `GET /.well-known/jwks.json` | – | – | `{keys:[{kty:"OKP",crv:"Ed25519",x,kid,alg:"EdDSA",use:"sig"}]}` | |
| `POST /v1/setup` | – | `{setupToken, username, password}` | `201 {user}` | `403 invalid_setup_token`, `403 setup_disabled`, `409 already_set_up`, `400 invalid_username`/`weak_password`, `429` |
| `POST /v1/login` | – | `{username, password, app, client:{kind:"android"\|"web"\|"cli", name}}` | `200 TokenResponse` or `200 {mfaRequired:true, mfaToken, methods:["totp","recovery"]}` | `401 invalid_credentials`, `403 app_not_allowed`, `403 mfa_enrollment_required`, `429 rate_limited`, `400 invalid_request` |
| `POST /v1/login/mfa` | – | `{mfaToken, code}` (6 digits or a recovery code, dashes/case ignored) | `200 TokenResponse` | `401 invalid_code`, `401 mfa_expired` (expired, used, unknown, or 5 wrong codes), `429` |
| `POST /v1/app-codes` | – | `{refreshToken, app}` | `201 {code, expiresIn}` (the refresh token stays valid) | `401 invalid_grant`, `409 refresh_superseded`, `403 forbidden` (not a phone app's session), `403 app_not_allowed`, `403 mfa_enrollment_required` |
| `POST /v1/login/app-code` | – | `{code, app, client}` | `200 TokenResponse` | `401 code_expired` (expired, used, unknown, for another app, or the first session has ended), `403 app_not_allowed` |
| `POST /v1/token` | – | `{refreshToken}` | `200 {accessToken, refreshToken, tokenType, expiresIn}` | `401 invalid_grant`, `409 refresh_superseded` |
| `POST /v1/logout` | Bearer access token and/or body | `{refreshToken}` (when no Bearer, or JSON alongside it) | `204` (always) | |
| `GET /v1/me` | Bearer | – | `{user, session: Session\|null}` (null for API keys) | |
| `GET /v1/sessions` | (session) | – | `{sessions:[Session & {current}]}` (live sessions of the caller) | |
| `DELETE /v1/sessions/:id` | (session) | – | `204` (own sessions; the owner: any) | `404 not_found` |
| `POST /v1/password` | (session) | `{currentPassword, newPassword}` | `204`, other sessions revoked | `403 wrong_password`, `400 weak_password`, `400 agents_have_no_password`, `429` |
| `POST /v1/mfa/totp/setup` | (session) | – | `{secret, otpauthUri}` (replaces an unconfirmed enrolment) | `409 mfa_already_enabled` |
| `POST /v1/mfa/totp/confirm` | (session) | `{code}` | `{recoveryCodes:[10]}` | `400 invalid_code`, `400 mfa_not_started`, `409 mfa_already_enabled` |
| `POST /v1/mfa/totp/disable` | (session) | `{password, code}` | `204` | `403 wrong_password`, `400 invalid_code`, `400 mfa_not_enabled`, `403 mfa_required_for_owner`, `429` |
| `GET /v1/users` | owner | – | `{users:[User]}` | `403 forbidden` |
| `POST /v1/users` | owner | `{username, kind:"member"\|"agent", password?, apps:[...]}` | `201 {user, password?}` (`password` = generated, members created without one, shown once) | `409 username_taken`, `400 invalid_username`/`unknown_app`/`weak_password`/`agents_have_no_password` |
| `PATCH /v1/users/:id` | owner | `{disabled?, password?, apps?}` (`apps` replaces the set) | `{user}` | `404`, `400 cannot_change_owner` (the owner can't be disabled, always has every app, changes their password with `/v1/password`) |
| `GET /v1/keys?userId=` | Bearer | – | `{keys:[Key]}`: own keys; the owner: all keys, or `userId`'s | `403` for another user's id |
| `POST /v1/keys` | Bearer | `{name, userId?}` (another user: owner) | `201 {id, userId, name, key}` (key shown once) | `403`, `404`, `400` (disabled user) |
| `DELETE /v1/keys/:id` | Bearer | – | `204` (own key or owner) | `404` |

`client.kind` also accepts `"agent"` for completeness, but agents can't sign in with a password. The access token's
`app` and the session's `app` are the app named at sign-in.

The **owner console** (`/`, static files in `workers/auth/public`; its `/coco.css`, `/coco.js` and `/icon.svg` come from
`packages/web-ui` through the Worker) uses exactly this API with app `console`: sign in
(+ second step), change password, turn TOTP on (secret and `otpauth://` URI shown as text) or off, list/revoke
sessions and API keys, and for the owner create/disable users, set apps and create keys for agents. Tokens are held in
memory only. Strict CSP (`script-src 'self'`, no inline script, `frame-ancestors 'none'`) via `public/_headers`.

## RPC: `AuthService`

Entrypoint `AuthService` of worker `coco-auth`. Types: `@coco/auth-sdk` (`AuthServiceMethods`, `AuthServiceRpc`).
Expected failures are **returned** as `AuthError = {error, message?, status, retryAfter?}` (`status` = the HTTP
status the public API would use); use `isAuthError(x)` / `isMfaChallenge(x)`.

```ts
authenticate(token: string): Promise<Identity | null>          // access JWT or ck_ key; live session/key, enabled user
login(req: { username; password; app; client: ClientInfo }): Promise<LoginResult>       // TokenResponse | MfaChallenge | AuthError
completeMfa(req: { mfaToken; code; client: ClientInfo }): Promise<LoginResult>
refresh(refreshToken: string, client: ClientInfo): Promise<TokenPair | AuthError>
logout(sessionIdOrRefreshToken: string): Promise<void>
getUsers(ids: number[]): Promise<PublicUser[]>                  // unknown ids left out; max 500
liveCredentials(req: { sessionIds?: string[]; keyIds?: number[] }): Promise<{ sessionIds: string[]; keyIds: number[] }>
                                                                // the ones still usable (not revoked/expired/idle, user enabled), in the order asked; max 500 each
createUser(actor: Identity, req: CreateUserRequest): Promise<CreateUserResult | AuthError>
updateUser(actor: Identity, id: number, patch: UpdateUserPatch): Promise<{ user: PublicUser } | AuthError>
createApiKey(actor: Identity, req: { name; userId? }): Promise<CreatedApiKey | AuthError>
revokeApiKey(actor: Identity, id: number): Promise<{ ok: true } | AuthError>
listApiKeys(actor: Identity, userId?: number): Promise<{ keys: ApiKeyInfo[] } | AuthError>
```

`ClientInfo = { kind: "android"|"web"|"cli"|"agent", name, ip?, userAgent? }` — pass the real client IP for
throttling. `Identity = { userId, username, kind, apps, via: "session"|"key", sessionId?, keyId?, clientName, app? }`.
Admin methods re-check the `actor` inside Coco Auth (its session or key must still be live, the user enabled, and the
owner where required); a stale or forged actor gets `401 unauthenticated`.

## Integrating a product worker

`wrangler.jsonc`:

```jsonc
"services": [{ "binding": "AUTH", "service": "coco-auth", "entrypoint": "AuthService" }]
```

Types (on top of `wrangler types`, which only knows "a Service"), e.g. `src/env.d.ts`:

```ts
interface Env { AUTH: import("@coco/auth-sdk").AuthBinding }   // = Service<AuthServiceRpc>
```

Hono:

```ts
import { cocoAuth, webLogin, webCompleteMfa, webLogout, type CocoAuthEnv } from "@coco/auth-sdk";

const app = new Hono<{ Bindings: Env; Variables: CocoAuthEnv["Variables"] }>();
app.use("/api/*", cocoAuth({ app: "mail" }));          // c.var.identity is set below this line
app.post("/login", async (c) => c.json(await webLogin(c, { ...(await c.req.json()), app: "mail" })));
app.post("/login/mfa", async (c) => c.json(await webCompleteMfa(c, await c.req.json())));
app.post("/logout", async (c) => { await webLogout(c); return c.body(null, 204); });
```

`cocoAuth({ app, optional? })` reads `Authorization: Bearer …` (apps, agents) or the cookies `coco_at` (access token,
`Max-Age` = 600) and `coco_rt` (refresh token, `Max-Age` = 30 days), both `HttpOnly; Secure; SameSite=Lax; Path=/`.
An expired or missing access cookie is refreshed through `env.AUTH.refresh` and both cookies are re-set. Results:
`401 {error:"unauthenticated"}`, `403 {error:"app_not_allowed"}` when `identity.apps` lacks `app`, else
`c.var.identity`. **Sessions are app-bound:** a session identity whose `app` (the app named at sign-in) is not the
middleware's `app` is refused with `401 {error:"unauthenticated", message}` (`WWW-Authenticate: Bearer realm="coco",
error="invalid_token"`), so a token from the owner console or from Coco Mail does not work against the messenger API
even for a user who may use both; sign in to each app separately. `ck_` API keys (`via: "key"`) are not app-bound; they
still need the app in the user's `apps`. Product web sign-ins open their session with the product's app, so the web keeps
working. A dead refresh token clears the cookies; `refresh_superseded` (a parallel request rotated them a
moment ago) answers 401 without touching the cookies, so the client can retry. `optional: true` lets requests without
credentials (or without the app) through with no `identity`; a present but invalid Bearer token still gets 401.

**CSRF.** For cookie-authenticated `POST/PUT/PATCH/DELETE`: a request that announces another site
(`Sec-Fetch-Site` other than `same-origin`, or an `Origin` different from the request's origin) is refused with
`403 {error:"csrf_rejected"}`; otherwise it needs `Sec-Fetch-Site: same-origin`, a same-origin `Origin`, or
`Content-Type: application/json`. Bearer requests are exempt (browsers never attach them on their own).

`webLogin(c, {username, password, app})` / `webCompleteMfa(c, {mfaToken, code})` call `env.AUTH.login/completeMfa`
with `ClientInfo {kind:"web", name: "<browser> on <OS>", ip: CF-Connecting-IP, userAgent}` and return
`{ok:true, user, session} | MfaChallenge | AuthError`, setting the cookies on success. `webLogout(c)` revokes the
session and clears the cookies.

Products store people by `auth_user_id` (see ARCHITECTURE §4) and resolve display names with `getUsers`.

### Testing a product against a fake Coco Auth

`@coco/auth-sdk/testing` ships a fake `AuthService` worker (plain JS) with predictable users and tokens:

```ts
// vitest.config.mts — the product's wrangler.jsonc already binds AUTH → coco-auth / AuthService
import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { fakeAuthWorker } from "@coco/auth-sdk/testing/vitest";
export default defineConfig({ plugins: [cloudflareTest({ wrangler: { configPath: "./wrangler.jsonc" }, miniflare: { workers: [fakeAuthWorker()] } })] });
```

Default users (`FAKE_USERS`): 1 `owner`, 2 `alice` (mail+messenger), 3 `bob` (messenger), 4 `robot` (agent),
5 `mallory` (no apps), 6 `dora` (disabled), 7 `tina` (two-step, code `123456`); password `password`. Tokens:
`test-token-<id>` (session), `test-expired-<id>` (authenticate → null), `test-key-<id>` (API key),
`test-refresh-<id>`, `test-refresh-superseded-<id>`, `test-mfa-<id>`. Sessions are opened for
`fakeAuthWorker({ sessionApp })` (a product passes its own app; default: the user's first app);
`test-token-<id>.<name>@<app>` is a separate named session (`fakeSessionToken(id, name?, app?)`, session id
`fakeSessionId(…)`, refresh token `fakeSessionRefreshToken(…)`) that `logout` can revoke (the unnamed default sessions
are never revoked, so tests don't disturb each other). `createUser`/`updateUser`/`createApiKey`/`revokeApiKey`/
`listApiKeys` keep their effects in memory: created users can sign in (`test-token-<newId>`), keys come back as
`test-key-<userId>.<keyId>` and stop working when revoked, disabled users stop authenticating. Helpers:
`fakeBearer(id)`, `fakeAccessToken(id)`, `fakeApiKey(id)`, … Custom users: `fakeAuthWorker({ users: [...], apps: [...] })`.
`env.AUTH.fetch("https://x/calls")` returns the RPC calls made so far (`POST /reset` clears them).

## Deploying

The full from-zero deploy of the suite (all three workers, every secret) is [`docs/DEPLOY.md`](../DEPLOY.md). For
Coco Auth alone:

```sh
cd workers/auth
npx wrangler d1 create coco-auth                 # paste the id into wrangler.jsonc (database_id placeholder)
npx wrangler d1 migrations apply coco-auth --remote
npm run keygen                                   # prints a signing JWK, a pepper and a SETUP_TOKEN
npx wrangler secret put AUTH_SIGNING_KEYS        # [ <the JWK> ]
npx wrangler secret put PASSWORD_PEPPER          # {"current":"p…","keys":{"p…":"<secret>"}}
npx wrangler secret put SETUP_TOKEN
npx wrangler deploy                              # custom domain auth.cocoparrot.com
curl -X POST https://auth.cocoparrot.com/v1/setup -H 'Content-Type: application/json' \
  -d '{"setupToken":"…","username":"you","password":"a long passphrase"}'
npx wrangler secret delete SETUP_TOKEN           # the owner exists; /v1/setup now answers 403 setup_disabled
```

Then deploy the product workers with the `AUTH` service binding. Vars: `ISSUER`, `REQUIRE_OWNER_MFA` (`"false"`),
`APPS` (`"mail,messenger,birthday,pills,calendar,assistant,jobs,dialer,push"`; add new apps here). A daily cron cleans old throttling rows, used TOTP steps, finished
challenges and long-dead sessions. Local development: `npm run keygen -- --dev-vars > .dev.vars`,
`npm run db:migrate:local`, `npm run dev`.

**Signing-key rotation.** `npm run keygen`, put the new JWK **first** in `AUTH_SIGNING_KEYS` (it signs from then
on), keep the old one after it for at least 10 minutes (access-token lifetime), then remove it.

**Pepper rotation.** Add a new id to `PASSWORD_PEPPER.keys` and make it `current`. Keep old ids: hashes and TOTP seeds
that reference them keep working, and passwords move to the new pepper at each user's next sign-in. Only remove an
old id once no `users.pw_hash` contains `pep=<id>` and no `mfa_totp.secret_sealed` starts with `v1.<id>.`
(users still on it would have to reset their password / re-enrol TOTP).
