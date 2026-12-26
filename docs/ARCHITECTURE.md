# Coco suite architecture

Coco is a suite of apps (Mail, Messenger, and later more office or work apps) that share one identity, one
Android codebase and one backend toolkit. This document holds the decisions and the contracts between the parts.
Read it before changing anything that crosses a folder boundary.

## 1. Layout

```
.
├── android/                 ONE Gradle build for every Android app
│   ├── build-logic/         convention plugins (coco.android.application / library / compose, coco.firebase, coco.server)
│   ├── gradle/libs.versions.toml   the only version catalog
│   ├── core/
│   │   ├── common/          storage (KeyValueStore), time formatting, crash reporter, OTP-code detection, text helpers
│   │   ├── model/           DTOs every app shares (server-defined sidebar: views/groups)
│   │   ├── items/           CocoItem, text folding, query syntax and matching (shared with @coco/items)
│   │   ├── calendar/        Gregorian + Shamsi dates, conversion, yearly dates (shared with @coco/calendar)
│   │   ├── store/           the on-device cache: one SQLite + FTS4 database per app (lists, bodies, search hits)
│   │   ├── search/          the search tier ladder (device, index, upstream), agentic search and their HTTP clients
│   │   ├── network/         the Ktor HttpClient factory, JSON config, ApiException, WebSocket helper
│   │   ├── auth/            Coco Auth client: sign-in (+2-step), secure token storage, token refresh, account state
│   │   ├── ai/              translation: client, language detection, preferences, the translate bar
│   │   ├── ui/              CocoTheme (per-app brand colours), shared Compose components and screens
│   │   ├── reminders/       reminders in Coco Calendar for the other apps on the phone, offline
│   │   ├── push/            how notifications arrive (transports, the choice, registration), dispatch, notification helpers
│   │   ├── push-fcm/        transport: Google push, the only module with Google code
│   │   ├── onboarding/      the first start of every app: slides, permissions, sync, notifications
│   │   ├── push-unified/    transport: another app on the phone receives (UnifiedPush)
│   │   └── push-socket/     transport: the app's own, always open WebSocket
│   └── apps/
│       ├── mail/            Coco Mail       (applicationId com.cocoparrot.cocomail, kept so installs update)
│       ├── messenger/       Coco Messenger  (applicationId com.cocoparrot.messenger)
│       ├── dialer/          Coco Dialer     (applicationId com.cocoparrot.dialer)
│       ├── birthday/        Coco Birthday   (applicationId com.cocoparrot.birthday)
│       ├── pills/           Coco Pills      (applicationId com.cocoparrot.pills)
│       ├── calendar/        Coco Calendar   (applicationId com.cocoparrot.calendar)
│       ├── assistant/       Coco Assistant  (applicationId com.cocoparrot.assistant)
│       └── jobs/            Coco Jobs       (applicationId com.cocoparrot.jobs)
├── workers/                 Cloudflare Workers (TypeScript, Hono, Wrangler, D1)
│   ├── auth/                Coco Auth: identity, sessions, API keys, 2-step verification
│   ├── mail/                Coco Mail backend
│   ├── messenger/           Coco Messenger backend
│   ├── dialer/              Coco Dialer backend (the contacts, synced with the phone; web app)
│   ├── birthday/            Coco Birthday backend (people, dates, presents; Coco Calendar reminds of them)
│   ├── pills/               Coco Pills backend (pills, doses, stock; syncs the phone, web app)
│   ├── calendar/            Coco Calendar backend (events, Google/Outlook copies, birthdays, pills; syncs the phone, web app)
│   ├── assistant/           Coco Assistant backend (talking and a chat: Workers AI and OpenAI; conversations in a Durable Object, no D1)
│   ├── jobs/                Coco Jobs backend (the owner's profile, jobs, CVs; agents work through its API, web app)
│   └── ai/                  Coco AI: LLM features (translation first), cached in D1; RPC only, no public URL
├── packages/                TypeScript shared by the workers (npm workspaces)
│   ├── ai-sdk/              @coco/ai-sdk: AiService RPC types, the /translate and /search/agent routes, the agent loop,
│   │                        the web translate bar
│   ├── auth-sdk/            @coco/auth-sdk: how a product worker authenticates requests via Coco Auth
│   ├── items/               @coco/items: the shared engines' server side (items, folding, query, search route, push, sidebar)
│   ├── calendar/            @coco/calendar: Gregorian + Shamsi dates, conversion, yearly and repeating dates, .ics
│   ├── calendar-sdk/        @coco/calendar-sdk: the RPC types between the calendar, Mail, Birthday and Pills workers
│   ├── live/                @coco/live: a change shows on every open screen at once (SHARED.md §13), the LiveHub Durable Object
│   ├── push/                @coco/push: push transports to a phone (its own WebSocket, FCM), the PushHub Durable Object
│   ├── web-ui/              @coco/web-ui: the look of every web page (components, stylesheet, script)
│   └── worker-kit/          @coco/worker-kit: base64/crypto helpers, FCM sender, Hono error/security middleware
├── design/                  pictures of how the apps should look (the rules are in DESIGN.md)
└── docs/
```

A new app is: `android/apps/<app>` (applies the convention plugins, depends on `core:*`) + `workers/<app>` (depends
on `@coco/auth-sdk`, `@coco/items`, `@coco/worker-kit` and, for web pages, `@coco/web-ui`, binds the `AUTH` service). Nothing else needs to be copied.

**Shared engines.** Every app's items (an email, an SMS…) are modelled, folded, searched, cached, notified and drawn
in the sidebar by the same code: `@coco/items` on the servers, `core:*` on the phone. The design, the search contract
(`GET <base>/search`), the push payload and the sidebar shape are in [`docs/SHARED.md`](SHARED.md); an app only plugs
in where its items come from and what its actions do.

## 2. One database? The decision

Both products use Cloudflare D1. What they truly share is **identity**: users, passwords, API keys, sessions and
login throttling. That part lives in **one database, `coco-auth`**, owned by the Coco Auth worker. Product data stays in each product's own D1 (`cocomail`,
`coco-messenger`):

- D1 caps a database at 10 GB. Mail alone warns at 3 GB today; putting SMS, mail and future office documents in one
  database would run into the cap and make every product share one write queue.
- Both schemas use the same table names (`messages`, `devices`) with different meanings.
- A product bug or migration can only touch its own data. Auth data is reachable only through the auth worker.

Products refer to people by the **Coco Auth user id** (`auth_user_id`). Each product keeps a small local table for
its own per-user data (permissions, feed start, read state), created on a user's first request (just-in-time).

## 3. Coco Auth

Worker `coco-auth`, public origin `https://auth.cocoparrot.com`, D1 `coco-auth`. Full API: `docs/auth/API.md`.

### Identities
- **User**: `id`, `username` (unique, case-insensitive, `^[a-z0-9][a-z0-9._-]{2,63}$`), `kind` = `owner | member | agent`,
  `disabled_at`. Exactly one owner. Agents never sign in with a password, only with API keys.
- **App access**: which apps a user may use (`user_apps`: `mail`, `messenger`, …). The owner has every app.
  What a user may do *inside* an app (lines, accounts, scopes) is the app's business, kept in the app's database.

### Credentials and tokens
| Thing | Format | Lifetime | Stored as |
|---|---|---|---|
| Password | 12–256 chars, not a common password, not containing the username | until changed | `argon2id` (openpgpjs `argon2id`, its `.wasm` imported as a module: Workers can't compile wasm from bytes, so hash-wasm is out), PHC string, plus a server-side pepper (`PASSWORD_PEPPER` secret, HMAC-SHA256 before hashing); re-hashed at sign-in when the argon2 parameters or the pepper id change. |
| Access token | JWT, `alg: EdDSA` (Ed25519), header `kid` | 10 minutes | not stored |
| Refresh token | `crt_<sessionId>.<32 random bytes, base64url>` | 30 days idle, 180 days absolute; rotated on every use | SHA-256 of the secret |
| API key | `ck_<32 random bytes, base64url>` | until revoked | SHA-256 hex |
| MFA challenge | opaque `mfa_<random>` | 5 minutes, 5 tries | SHA-256 |

Access token claims: `iss` = `https://auth.cocoparrot.com`, `sub` = user id (string), `sid` = session id,
`usr` = username, `knd` = kind, `app` = the app the session was opened for, `iat`, `exp`, `jti`.
Public keys: `GET /.well-known/jwks.json` (several keys during rotation).

**Refresh rotation and reuse detection.** Each sign-in creates a *session* (one per phone, browser or CLI). Using a
refresh token returns a new one and invalidates the old. Presenting an old secret for a live session means the token
was copied: the session is revoked. (A 30-second grace period answers a racing duplicate refresh with
`409 refresh_superseded` instead of revoking.)

**Two-step verification.** TOTP (RFC 6238, SHA-1, 6 digits, 30 s, ±1 step, a code can't be reused) with 10 single-use
recovery codes. Optional for members, strongly recommended for the owner (`REQUIRE_OWNER_MFA` var turns it into a
requirement). Passkeys are the planned next factor.

**Throttling.** Failed sign-ins count per IP and per username (sliding 15 minutes, D1). Over the limit:
`429 {error:"rate_limited", retryAfter}`. Unknown usernames take the same time as known ones (a dummy hash is checked).

**Other rules.** Changing the password or disabling a user revokes their sessions and (when disabling) their keys.
All responses carry `Cache-Control: no-store`. Error bodies never say whether a username exists.

### How products talk to Coco Auth
Over a **service binding with RPC** (`WorkerEntrypoint` named `AuthService`), never over the public internet. RPC
methods are not reachable over HTTP at all. Product `wrangler.jsonc`:

```jsonc
"services": [{ "binding": "AUTH", "service": "coco-auth", "entrypoint": "AuthService" }]
```

`AuthService` (TypeScript types exported by `@coco/auth-sdk`):

```ts
authenticate(token: string): Promise<Identity | null>   // access JWT or ck_ key; checks the session/key is live and the user enabled
login(req: { username; password; app; client: ClientInfo }): Promise<LoginResult>   // web sign-in done by a product server
completeMfa(req: { mfaToken; code; client: ClientInfo }): Promise<LoginResult>
refresh(refreshToken: string, client: ClientInfo): Promise<TokenPair | AuthError>
logout(sessionIdOrRefreshToken: string): Promise<void>
getUsers(ids: number[]): Promise<PublicUser[]>                // display names for product admin screens
liveCredentials(req: { sessionIds?; keyIds? }): Promise<{ sessionIds; keyIds }> // which still work; products check before every push
// owner-only administration, the actor is re-checked inside auth:
createUser(actor: Identity, req): Promise<…>; updateUser(actor, id, patch); createApiKey(actor, req); revokeApiKey(actor, id); listApiKeys(actor, userId?)
```

`ClientInfo = { kind: "android" | "web" | "cli" | "agent", name: string, ip?: string, userAgent?: string }`.

```ts
interface Identity {
  userId: number; username: string; kind: "owner" | "member" | "agent";
  apps: string[];                                   // apps this user may use
  via: "session" | "key";
  sessionId?: string; keyId?: number; clientName: string; app?: string;
}
```

`@coco/auth-sdk` gives products:
- `cocoAuth({ app })`: Hono middleware. Reads `Authorization: Bearer …` (Android, agents) or the product's own
  HttpOnly cookies (web), calls `env.AUTH.authenticate`, refreshes the web cookie pair through `env.AUTH.refresh` when
  the access token has expired, rejects users without access to `app` (403), and sets `c.var.identity`.
- `webLogin` / `webLogout` helpers for a product's own `/login` form: they call `env.AUTH.login` with the real client IP
  (`CF-Connecting-IP`) and set the cookies `coco_at` (access token, `HttpOnly; Secure; SameSite=Lax; Path=/`) and
  `coco_rt` (refresh token, same flags, `Path=/`). The web never sees a token from JavaScript.

### Implementation notes (Coco Auth as built)
Details the contract above leaves open; the full reference is `docs/auth/API.md`.
- **Apps.** The suite's app list is the `APPS` var of `coco-auth` (`"mail,messenger,birthday,pills,calendar,assistant,jobs,dialer,push"`); the owner's `apps` is that
  list. The pseudo-app `console` (the owner console served by `coco-auth` itself) is open to everyone who can sign in.
- **Errors over RPC** are returned, not thrown: `AuthError = {error, message?, status, retryAfter?}`, so
  `createUser`/`updateUser`/`createApiKey`/`revokeApiKey`/`listApiKeys` return `T | AuthError` and `login`/`completeMfa`
  return `TokenResponse | MfaChallenge | AuthError` (`isAuthError`, `isMfaChallenge` in the SDK).
- **Timestamps** in every API are epoch milliseconds; user ids are integers.
- **`REQUIRE_OWNER_MFA`** blocks the owner's sign-in to every app except `console` until TOTP is on.
- **Setup.** `POST /v1/setup` (with the `SETUP_TOKEN` secret) creates the owner once; afterwards it answers
  `409 already_set_up`, and without the secret `403 setup_disabled`.
- **Web CSRF.** `cocoAuth` refuses cookie-authenticated unsafe requests that announce another site, and otherwise
  requires JSON or a same-origin `Origin`/`Sec-Fetch-Site`.

## 4. Products on Coco Auth

- **Local user row.** Each product keeps its table of people (`users` in messenger, `people` in mail) keyed by the Coco
  Auth user id (`auth_user_id UNIQUE`), created on the user's first request or when the owner grants them something.
  Product foreign keys point at the local id. The Coco Auth owner maps to the product's owner whatever its username:
  messenger's local user 1; in mail the owner needs no row (it may do everything). Products have no login code and
  store no passwords or keys.
- **Messenger devices = phone installations.** A phone signs in to Coco Auth (app `messenger`, client kind `android`),
  then calls `POST /api/device/register {installationId, name, push?}` with its access token. A device is one
  installation (`installation_id`, Android's `ANDROID_ID`) of one user; its row stores the current `session_id`.
  Signing in again on the same phone moves the row to the new session and ends the previous session in Coco Auth, so
  lines and messages stay on the same device. Revoking the session in Coco Auth unpairs the phone, and both products
  ask `liveCredentials` before every push, so a revoked phone gets no more notifications (its push
  registration is dropped).
  Phones use their access token everywhere; there are no device tokens.
- **Push transports.** How a push reaches a phone is separate from what is pushed (docs/SHARED.md §5) and from who may get
  it. In messenger, mail, jobs and pills the phone registers a transport: its own WebSocket (`socket`, always available), Google's FCM (`fcm`,
  only on servers with a Firebase key; F-Droid builds don't have it) or `none`. `@coco/push` has one sender per transport
  and the `PushHub` Durable Object, one per phone, that holds its hibernating WebSocket and keeps unconfirmed messages for
  3 days. The product checks the session with Coco Auth, then calls `deliver`; when a session ends it calls `endPush`, and
  when a user's access shrinks `keepContainers`. A message goes only to a socket of the session it was checked for.
  Contract: `docs/messenger/API.md` §5, `docs/mail/API.md` §6b, `docs/pills/API.md`.
- **Mail permissions.** Scopes, accounts and perspective are a per-user grant (`people`). An API key acts as its user
  (as in messenger). A mail push device is one Coco Auth session of the app (there is no installation id); access and
  unread are judged from its user's current grant at every push.
- **Deploy.** From zero, secrets included: [`docs/DEPLOY.md`](DEPLOY.md).

## 4b. Coco AI

`workers/ai` (`coco-ai`) is where the suite talks to LLMs, so the provider key, the cost controls and the cache live in
one place. It has **no route and no workers.dev URL**: products call its `AiService` entrypoint over a service binding
(`AI`, like `AUTH`), after they have authenticated the user themselves. The binding is optional: a server set up without
`coco-ai` answers `501 ai_off` to translation and agentic-search requests and works otherwise. It translates
(Messenger and Mail mount `@coco/ai-sdk`'s `translateRoutes()` at `/api/v1/translate` and `/api/translate`: lists of
texts, and whole mails with their formatting at `/document`) and answers single model turns for agentic search
(`agenticSearchRoute()`; the agent loop and its tools run in the product, under the caller's own permissions). Every LLM
call costs money, so translations are cached in its own D1 (`coco-ai`) by content and target language, shared by all
products, and an agentic search has a token limit. The model is DeepSeek on
OpenCode Go. Contract, limits
and how to add another LLM feature: [`docs/ai/API.md`](ai/API.md).

## 5. Android

Module guide, build commands and "add an app" steps: [`android/README.md`](../android/README.md).

- Toolchain: AGP 9.5 (built-in Kotlin), Kotlin 2.5, Gradle 9.9, compile/target SDK 37 (37.2), JDK 21 (bytecode 17).
  The convention plugins are `coco.android.application`, `coco.android.library`, `coco.android.compose` and
  `coco.firebase`. `coco.firebase` adds `core:push-fcm` and writes `google-services.json` into that module's string
  resources, and the module starts Firebase by hand, so there is no google-services Gradle plugin and a missing file
  only turns Google push off.
- Notifications: `core:push` holds no Google code. Each way of delivering is a `PushTransport` in its own module
  (`core:push-fcm`, `core:push-socket`, `core:push-unified`, docs/SHARED.md §5). Mail, Messenger, Jobs, Birthday, Pills and Coco Dialer have two flavors: `full` (Google push,
  the owner's servers as defaults) and `foss` (no Google code, no default servers, for F-Droid), and ask at first start
  how notifications should arrive; Birthday and Coco Dialer have no push and don't ask. The other apps use Google push only. Work that follows a notification (its
  translation) is `PushFollowUp`: it never holds up the next message.
- Networking: Ktor (OkHttp engine) with kotlinx.serialization everywhere. `core:network` builds the client: the base
  URL is re-read on each request, any non-2xx response becomes `ApiException`, and a 401 triggers one refresh and one
  retry. `core:auth` provides the bearer token through `BearerTokenProvider`. Refresh happens before expiry (60 s
  margin) or after a 401. One `Mutex` per process means one refresh at a time. A `409 refresh_superseded` re-reads
  storage and retries, and `invalid_grant` signs out.
- One sign-in per phone: every app is signed with the same key, so `core:auth` can recognise the others. A signed-in app
  answers `PhoneSignInProvider` calls from apps with that key only; the sign-in screen then offers "Continue as …" and
  signs in with a one-time code (docs/auth/API.md). No app ever gives another its tokens.
- Navigation: Navigation 3 in every app.
- Token storage: `SecureTokenStore` keeps one AES-256-GCM-encrypted blob in a private SharedPreferences file. The key
  lives in the Android Keystore (`KeystoreTokenCipher`). No security-crypto library is used, and the cipher sits behind
  `TokenCipher` so tests use a fake. A blob that can't be decrypted (for example, a restored backup) counts as signed
  out. The file is excluded from backups and device transfer (`coco_backup_rules` / `coco_data_extraction_rules`,
  merged from `core:auth`).
- Server URLs (Coco Auth and the product server, both behind the "Server" row of the sign-in screen, which asks each
  for `/health` before keeping them) must be `https`. Plain `http` is allowed only
  for `localhost` or `10.0.2.2`, and only in debug builds. The release network-security config forbids cleartext and
  trusts system CAs only.
- One identity across apps: the same Coco account signs in to each app (app id `mail` / `messenger`). Sharing a
  signed-in session between the installed apps (AccountManager) is a later step.
- UI: the look is described in [`DESIGN.md`](../DESIGN.md). Everything the apps draw the same way lives in `core:ui` / `core:auth` /
  `core:push` and is parameterised by a `CocoBrand`, not copied: the theme, the server-defined drawer, list
  rows, paged lists, search bars, settings scaffolds, sign-in, the account section, the crash dialog,
  the Peek card, and notification actions (reply, mark read, copy code).

### Android as built: deviations from the plan

- **Messenger pairing.** Pairing is "sign in with Coco Auth, then `POST /api/device/register`" with
  `installationId` = `Settings.Secure.ANDROID_ID`. Local SMS works before sign-in.
- **Mail login.** Mail signs in only through Coco Auth (Bearer on `/api/*` and on the `/ws` upgrade).
- **Shared sidebar model.** `SidebarView` keeps the messenger-only `line` field (null in mail), so both apps parse the
  same type.
- **Notifications and Peek** are one engine for both apps (docs/SHARED.md §5): `core:push` `CocoNotifier` builds
  them, `CocoActionReceiver` and Peek's buttons run every action through `CocoActions`, and each app only supplies
  its `ItemActions` and its Peek body (`core:ui` `CocoPeekActivity`). When a verification code is found, "Copy code"
  takes the place of "Reply" (Android shows three actions; Peek keeps every action).
- **Mail back stack** is a `mutableStateListOf<NavKey>` in the ViewModel. It survives rotation but is not restored
  after process death.
- **Crash reporting.** Both apps use `core:common`'s `CrashReporter`. Only messenger uploads reports (to its own
  backend); mail keeps them local and shows the dialog.
- **Search and cache** are one engine for both apps (docs/SHARED.md §3-4): `core:search` `CocoSearch` runs the tiers
  on `AppendOnlySearch` (a tier's `running` flag is set when its fetch starts, not during the debounce) and writes
  every server hit into `core:store`. The device tier's FTS4 finds candidates by word prefix, then every candidate is
  checked exactly (terms as substrings); digit-only terms (phone numbers) skip FTS and are checked exactly.
- **Tests.** Mail `CodesTest` moved to `core:common` `OneTimeCodeTest`. Mail `LoginTest` (cookie login) became
  `MailApiTest` (bearer, refresh, errors). Messenger `CloudApiTest` covers register/Bearer/refresh.
