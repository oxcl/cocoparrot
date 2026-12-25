# Cocomail

Webmail client on Cloudflare Workers, backed by the Gmail API with push (Gmail `users.watch` -> Cloud Pub/Sub -> Worker `/pubsub`).

Backend: `workers/mail` (worker `cocomail`, D1 `cocomail`). App: `android/apps/mail`. API: [`API.md`](API.md).

## Layout (`workers/mail`)
- `src/index.ts` routes: OAuth login/callback, `/pubsub` push receiver, `/api/*`, `/ws`, cron
- `src/google.ts` OAuth + Gmail client, `src/sync.ts` history-based sync into D1
- `src/drafts.ts` drafts, their files (R2) and the `Outbox` Durable Object that sends them when their time has come
- `src/hub.ts` Durable Object that pushes "mailbox changed" to open browser tabs
- `public/` the webmail UI: static ES modules (no framework, no build) on `@coco/web-ui`'s `/coco.css` and `/coco.js`,
  under the policy of `public/_headers`. `app.js` starts it; `state`, `api`, `shell`, `nav`, `list`, `reader`, `compose`,
  `drafts` (saving, the outbox), `suggest` (addresses),
  `connect`, `settings`, `access` (keys and people), `search`, `filters` (the search's chips) and `agent` (Search with
  AI) are one concern each. `translate/` and `calendar.js` link to the shared browser modules in `packages/`; `shared/`
  is generated from them (`npx vitest run -u` in `packages/web-ui`)
- `test/web-app/` boots those modules in a DOM (happy-dom) against a server answering from memory; the other tests run
  in workerd

## Local dev
    npm install                               # at the repo root (npm workspaces)
    cd workers/mail && cp .dev.vars.example .dev.vars   # fill in secrets
    npm run db:migrate:local && npm run dev   # run workers/auth too: sign-in goes through Coco Auth

## Google Cloud setup (once)
1. Project; enable Gmail API + Pub/Sub API.
2. Topic `gmail-push`; grant `gmail-api-push@system.gserviceaccount.com` Pub/Sub Publisher on it.
3. Service account (e.g. `pubsub-push`); push subscription -> `$BASE_URL/pubsub` with OIDC auth using that service account and audience = `PUBSUB_AUDIENCE`.
4. OAuth consent screen (External), publish to *In production* (unverified is fine for personal use; avoids 7-day token expiry). Web OAuth client with redirect `$BASE_URL/auth/callback`.
5. Set `BASE_URL` and `PUBSUB_AUDIENCE` in `wrangler.jsonc`; secrets via `wrangler secret put` for `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `PUBSUB_TOPIC`, `PUBSUB_SA_EMAIL`, `TOKEN_ENC_KEY`, `SESSION_SECRET` (OAuth state, connect tickets, `/img` links), optionally `MS_CLIENT_ID`/`MS_CLIENT_SECRET` and `FCM_SERVICE_ACCOUNT`.

## Cloudflare setup
    npm run db:migrate:remote && npm run deploy   # in workers/mail, after coco-auth is deployed

Full deploy with every secret: [`docs/DEPLOY.md`](../DEPLOY.md).

## Sign-in (Coco Auth)
Accounts, passwords, TOTP, sessions and API keys live in Coco Auth (`workers/auth`, `docs/auth/API.md`), reached
through the `AUTH` service binding; deploy `coco-auth` first. Mail keeps only its grants (`people`: scopes, accounts,
perspective).

## API
See [API.md](API.md) for the HTTP API (auth, API keys & permissions, endpoints, live events).
