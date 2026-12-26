# Coco workers

Cloudflare Workers backends of the Coco suite: TypeScript, Hono, Wrangler, D1. One npm-workspaces install at the
repo root serves all of them (`npm install` from the root; there are no per-worker lockfiles).

```
workers/
├── auth/        @coco/auth-worker        Coco Auth (identity, sessions, API keys)       auth.cocoparrot.com
├── mail/        @coco/mail-worker        Coco Mail backend (worker "cocomail")          mail.cocoparrot.com
├── messenger/   @coco/messenger-worker   Coco Messenger backend ("coco-messenger-api")  messenger.cocoparrot.com
├── dialer/      @coco/dialer-worker      Coco Dialer backend ("coco-dialer-api")        dialer.cocoparrot.com
├── birthday/    @coco/birthday-worker    Coco Birthday backend ("coco-birthday-api")    birthday.cocoparrot.com
├── pills/       @coco/pills-worker       Coco Pills backend ("coco-pills-api")          pills.cocoparrot.com
├── calendar/    @coco/calendar-worker    Coco Calendar backend ("coco-calendar-api")    calendar.cocoparrot.com
├── assistant/   @coco/assistant-worker   Coco Lab ("coco-assistant-api")  assistant.cocoparrot.com
├── jobs/        @coco/jobs-worker        Coco Jobs backend ("coco-jobs-api")            jobs.cocoparrot.com
└── ai/          @coco/ai-worker          Coco AI ("coco-ai": translation, LLM cache)     no URL, service binding only
packages/
├── worker-kit/  @coco/worker-kit         code every worker shares (below)
├── items/       @coco/items              the shared engines' server side (docs/SHARED.md, below)
├── calendar/    @coco/calendar           Gregorian and Shamsi dates, conversion, yearly and repeating dates, .ics
├── calendar-sdk/ @coco/calendar-sdk      the RPC types between the calendar, Mail and Birthday workers
├── push/        @coco/push               how a data message reaches a phone (below)
├── web-ui/      @coco/web-ui             the look of every web page (below)
├── auth-sdk/    @coco/auth-sdk           how a product worker authenticates through Coco Auth
└── ai-sdk/      @coco/ai-sdk             how a product worker uses Coco AI (RPC types, routes, the agent loop)
```

Toolchain, the same everywhere: hono ^5, typescript ^7, vitest ^5 with `@cloudflare/vitest-plugin` (tests run inside
workerd with the worker's real `wrangler.jsonc` bindings), wrangler ^4.175. Runtime types come from `wrangler types`
(`worker-configuration.d.ts`, regenerate with `npm run cf-typegen -w <name>` after changing `wrangler.jsonc`).

## Running, testing, deploying

Every worker has the same scripts:

| Script | What it does |
|---|---|
| `dev` | `wrangler dev` (secrets from `.dev.vars`, see `.dev.vars.example`) |
| `deploy` | `wrangler deploy` |
| `typecheck` | `tsc` over `src/` and `test/` |
| `test` | `vitest run` (one pass, no watch) |
| `db:migrate:local` / `db:migrate:remote` | apply `migrations/` to the local / production D1 |

From the repo root:

```sh
npm install
npm run typecheck                         # every workspace that has the script
npm test
npm run dev:mail                          # or dev:messenger
npm test -w @coco/mail-worker             # one workspace
npm run db:migrate:remote -w @coco/messenger-worker
npm run deploy -w @coco/mail-worker
```

Worker names, routes, bindings, D1 ids, queues, crons and Durable Object migrations live in each `wrangler.jsonc`.
`npx wrangler deploy --dry-run --outdir /tmp/x` inside a worker folder checks that it still bundles.

**Deploy order: `coco-auth` first**, then the products. Mail and messenger reach it through the service binding
`AUTH` (`{"binding":"AUTH","service":"coco-auth","entrypoint":"AuthService"}`); a product deployed before the auth
worker exists fails to deploy. The same holds for every other service binding; `cocomail` and `coco-calendar-api` bind each
other, see "Calendar" in [`docs/DEPLOY.md`](../docs/DEPLOY.md). Product D1 migrations right before the product deploy. The full deploy, every secret
and how to generate it: [`docs/DEPLOY.md`](../docs/DEPLOY.md).

Secrets (`npx wrangler secret put NAME` inside the worker folder; locally in `.dev.vars`):

| Worker | Secrets |
|---|---|
| auth | `AUTH_SIGNING_KEYS`, `PASSWORD_PEPPER`; `SETUP_TOKEN` only until the owner exists (all three from `npm run keygen -w @coco/auth-worker`) |
| mail | `TOKEN_ENC_KEY`, `SESSION_SECRET` (OAuth state, connect tickets, `/img` links), `GOOGLE_CLIENT_SECRET`; optional `MS_CLIENT_ID`, `MS_CLIENT_SECRET`, `FCM_SERVICE_ACCOUNT` (Google push) |
| messenger | optional `FCM_SERVICE_ACCOUNT` |
| birthday | none |
| dialer | none |
| calendar | optional `FCM_SERVICE_ACCOUNT` (without it phones only sync when opened or every few hours) |
| pills | optional `FCM_SERVICE_ACCOUNT` (without it phones only sync when opened or every few hours) |
| assistant | none (each user gives their ElevenLabs and OpenRouter keys on the page) |
| jobs | optional `FCM_SERVICE_ACCOUNT` (without it phones use their own connection) |
| push | `SEALING_KEY` (32 random bytes, base64: seals the people's own Firebase keys) |
| ai | `OPENCODE_API_KEY` (OpenCode Go key; without it Workers AI answers, or what the app set in `AI_URL`, docs/ai/API.md) |

Local end-to-end (real Coco Auth + a product), one terminal each, with a shared state dir:

```sh
(cd workers/auth && npm run keygen -- --dev-vars > .dev.vars)
for w in auth:coco-auth messenger:coco-messenger mail:cocomail; do
  (cd workers/${w%%:*} && npx wrangler d1 migrations apply ${w#*:} --local --persist-to /tmp/coco-state); done
(cd workers/auth && npx wrangler dev --port 8911 --persist-to /tmp/coco-state)
(cd workers/messenger && npx wrangler dev --port 8912 --persist-to /tmp/coco-state)
(cd workers/mail && npx wrangler dev --port 8913 --persist-to /tmp/coco-state --var BASE_URL:http://localhost:8913)
```

The products find the auth worker through wrangler's dev registry (`env.AUTH … [connected]`). Then `POST /v1/setup`
on :8911 with the `SETUP_TOKEN`, `POST /v1/login` with `app:"messenger"` (or `"mail"`), and call the product with
`Authorization: Bearer <accessToken>`. (Mail needs the local `BASE_URL`, else it redirects to https.)

## What lives in `@coco/worker-kit`

Only what more than one product needs and that behaves identically everywhere. Product decisions stay in products.

- `encoding`: `base64` / `fromBase64`, `base64url` / `fromBase64url` (chunked, accept strings or bytes), `hex`,
  `pemToDer`, UTF-8 helpers.
- `crypto`: `sha256` / `sha256Hex`, `timingSafeEqual` (hashes both sides, then constant-time compare), `randomToken`
  (base64url) / `randomHex` / `randomBytes`, HMAC-SHA256, `signToken` / `verifyToken` (short-lived signed payloads:
  OAuth state, tickets, image links), `encryptString` / `decryptString` (AES-256-GCM; mail's provider refresh
  tokens). The formats are pinned by fixed test vectors, because mail stores these blobs.
- `fcm`: `createFcm(serviceAccountJson)` → `send(token, data, { priority, ttlSec, collapseKey })`, returning
  `{ ok }` or `{ ok: false, status, error, unregistered }`. It signs the service-account JWT (RS256), caches the
  access token per isolate (concurrent sends share one exchange). Who to notify, payloads and what to do with dead
  tokens stay in the product (`messenger/src/push.ts` and `mail/src/push.ts`, both through `@coco/push`).
- `hono`: `jsonErrorHandler()` (`HttpError` → `{ error }` + status, `HTTPException` passthrough, other errors logged
  and answered `500`), `jsonNotFound`, `cocoSecureHeaders()`, `noStore()`, `readJsonObject(c, { maxBytes })`
  (400 / 413), `intParam`, `clampLimit`.

The package ships TypeScript sources (`exports` point at `.ts`; wrangler's esbuild and vitest compile them). Its own
tests: `npm test -w @coco/worker-kit`.

## What lives in `@coco/items`

The server side of the engines every app shares ([`docs/SHARED.md`](../docs/SHARED.md)); a product plugs in its data.

- `CocoItem`, `SearchResponse`: the one item envelope (search hits, pushes).
- `normalize(s)`, `parse(raw, extraKeys?, { fold? })`: text folding and the query syntax. `fixtures/normalize.json` and
  `fixtures/query.json` are the contract, run by both this package's tests and `android/core/items`, so the server
  and the phone agree on what matches. `sqlFold(expr)`: the same folds as SQL, for an FTS index.
- `searchRoute(adapter)`: the `GET <base>/search` handler (validation, tiers, paging, answer shape); the product's
  adapter implements `index(query, ctx)` and optionally `upstream(query, ctx)`, paging with `encodeCursor` /
  `decodeCursor`. Errors are `HttpError`s, so mount it behind `jsonErrorHandler()`.
- `itemPush(item, { preview })`, `syncPush(app)`, `noticePush(app, notice, message)`: the push data payloads. Who to
  notify and dead-token handling stay in the product.
- `view`, `group`, `sidebar`: `GET <base>/views`.

Its own tests: `npm test -w @coco/items`.

## What lives in `@coco/push`

How a data message gets to a phone ([`docs/messenger/API.md`](../docs/messenger/API.md) §5). Messenger, Mail and Jobs use it.

- `parsePushRegistration(value)` (the `{ transport, token? }` a phone sends; `HttpError` 400), `supportedTransports(env)`,
  `isSupported(env, transport)`, `refuseUnsupported(env, push)` (the 409 answer).
- `deliver(env, targets, data, report?)`: sends to each phone through its transport and returns the ones whose registration
  is gone; `report` hears how each send went.
  `endPush(env, device)`: the registration ended, close and forget what is held for it.
  `keepContainers(env, device, containers)`: the user's access changed, forget the held items of every other container.
- `SENDERS`: one `PushSender` per transport. **Adding a transport** is one more entry here, with its
  token check and `send`, plus its `PushTransport` in the app.
- `PushHub` (Durable Object) and `connectSocket(env, device)` for the socket route. A worker that uses them exports the
  class and declares it: `"durable_objects": { "bindings": [{ "name": "PUSH_HUB", "class_name": "PushHub" }] }` and
  `"migrations": [{ "tag": "v1", "new_sqlite_classes": ["PushHub"] }]` (the next free tag where the worker
  has objects already). A product may also list and discard what waits for a phone (`waiting`, `discard` on `hubFor`).

Its own tests: `npm test -w @coco/push`.

## What lives in `@coco/web-ui`

The look of every web page ([`DESIGN.md`](../DESIGN.md)), for Hono JSX and for static pages. Mail, Messenger and the
auth console use it; a new page takes its components from here instead of styling its own.

- `webAssets(accent, mark)`: serves `/coco.css` (in the app's one accent from `ACCENTS`), `/coco.js`, `/icon.svg` (the
  app's line icon on its accent, for the browser's tab) and `/parrot.svg` (for "All done").
  Mount it at the root, before any sign-in middleware.
- `pageHeaders()`: the pages' Content-Security-Policy (only the app's own files, nothing inline) and related headers.
- Components: `Page`, `AppShell` (sidebar, search, account; its main button moves to the top bar between phone and
  desktop widths), `Panes`, `CardPage`, `ListRow`, `Card`, `Item`, `Field`,
  `Avatar`, `Pill`, `Dot`, `Time`, `Menu`, `Dialog`, `Toast`, `EmptyState`, and the sign-in pages (`Gate`, `SignInPage`,
  `MfaPage`).
- For pages that build themselves in the browser, `/coco.js` gives `coco.h` (text only, never markup), `coco.icon`,
  `coco.avatar`, `coco.dialog`, `coco.modal`, `coco.confirm` and `coco.toast`.

`@coco/web-ui/pages` is a second set for pages made of forms and cards that work without scripts; Coco Jobs uses it. It has
the same colours, font and icons.

- `webUi(…)`: the stylesheet, the script and the pictures under an address of the app's, with its accent.
- `show(c, ui, page, content, frame)`: a whole page (sidebar, tabs on a phone, the note about what was done, undo).
- `formHandler`: a form is a POST that changes something and redirects; a refused one shows its page again with the
  error and what was typed.
- Components: `PageHead`, `Section`, `Columns`, `Card`, `Tiles`, `OpenCard`, `Rows`, `Facts`, `Callout`, `FileLink`, `Prose`,
  `Copyable`, `Changes`, `Fold`, `Menu`; lists with `PickList` and `SelectionBar`; fields with `Form`, `Line`, `Area`, `Choice`,
  `Options`, `LinkFields`, `FileField`.

Its own tests: `npm test -w @coco/web-ui`.

## Starting a new app's worker

1. `workers/<app>/` with `package.json` named `@coco/<app>-worker`, depending on `"@coco/worker-kit": "*"`,
   `"@coco/items": "*"` and `hono`, dev-depending on the toolchain above, with the standard scripts. Copy `tsconfig.json`, `test/tsconfig.json`,
   `vitest.config.mts`, `test/apply-migrations.ts` and `test/env.d.ts` from `messenger/`. Tests run against a fake
   Coco Auth: `workers: [fakeAuthWorker({ sessionApp: "<app>" })]` from `@coco/auth-sdk/testing/vitest` (see
   `docs/auth/API.md`, "Testing a product").
2. `wrangler.jsonc` with its own D1 database (product data stays in the product's database, see
   `docs/ARCHITECTURE.md`), then `npm run cf-typegen -w @coco/<app>-worker`.
3. In `src/index.ts`: `app.use("*", cocoSecureHeaders())`, `app.use("/api/*", noStore())`,
   `app.notFound(jsonNotFound)`, `app.onError(jsonErrorHandler())`; throw `HttpError` for caller-facing errors.
4. Authentication: bind the `AUTH` service, add the app's name to the auth worker's `APPS` var, and use
   `cocoAuth({ app })` from `@coco/auth-sdk` (do not write password or session code in a product). Web sign-in is a
   product route calling `webLogin` / `webCompleteMfa` / `webLogout`. Keep a local row per Coco user keyed by
   `identity.userId` (see `messenger/src/auth.ts` `localUser`, `mail/src/keys.ts` `personFor`).
5. Search, push payloads and the sidebar: `searchRoute`, `itemPush` / `syncPush`, `view` / `group` / `sidebar` from
   `@coco/items`; push transport: `@coco/push` for a phone that may choose how it is reached, else
   `createFcm(env.FCM_SERVICE_ACCOUNT)` from the kit. Web pages: `@coco/web-ui`, no styles of their own.
6. `npm install` at the root, then `npm run typecheck` and `npm test`.
