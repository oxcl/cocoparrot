# One server for all of Coco

> **Status, 28 December 2026: the server is built and passes its tests, and runs nowhere yet.** It is on the branch `claude/epic-carson-eoezzy`,
> not on `main`: `main` is what is live, and other sessions and CI deploy from it. Merge `main` in often; a migration made there is carried by
> hand into `workers/coco/migrations`. What the owner decided is marked **decided**; the rest is the Master Chief's design. Moving live data needs
> the owner's own yes, apart from this plan. When it is all done, what is still true here moves into `ARCHITECTURE.md` and `OPEN.md` and this file goes.

## What is decided

1. **One server** instead of ten, Mail included from the start. It holds the code of every app; an app is turned on or off. Nextcloud
   is the model.
2. **One database**, and lean: the Cloudflare account has other projects in it, so its limits aren't Coco's to use up.
3. **No server code in the apps.** Coco Cloud downloads the server, so that a server update needs no app release.
4. **Coco Cloud** (done, `com.cocoparrot.cloud`) is the control panel of one's running server. It is one way to install it; a script or an agent are others, and
   it manages those servers too.
5. Mail's sending and queue are set up from there as well.
6. A feature that lacks something (cloud, AI, Cloudflare's paid plan) says so where it is touched, signed in or not, in every app.
7. The server can tell an app that it is too old, and the app then asks for an update.

## The server

- `workers/coco` is the one worker: `fetch`, `scheduled`, `queue`, `email` and the Durable Objects. The apps stay in `workers/<app>`, each with its own tests, and
  are its parts (`src/env.ts`). Nothing in them is deployed by itself any more.
- **Addresses**: `<server>/<app>`, or a domain of the app's own (`HOSTS`). An app's code knows nothing of the path: `src/mount.ts` takes it off
  the request and puts it in front of links, redirects and cookies. Scripts use addresses relative to the page, or `data-root` of `<html>`.
  An app that tells others its address takes it from `env.BASE_URL`, never from the request.
- **Between parts**: `envOf` gives each part only its own secrets and bindings. Others are called through their RPC classes, as they were over service
  bindings; one that is off isn't there. Nothing reads another part's tables.
- **Signed in once is signed in everywhere** (the phone apps, through Coco Cloud), but `auth_user_apps` still decides what an account may use, and a token or an API
  key still reaches only its app. Below one address the web apps are one site to a browser: a script smuggled into one of them could act in the
  others. Their content policy allows only our own files; who wants more puts the apps on domains of their own.
- **Turned off** (`coco_apps`): the app answers `app_off`, its scheduled work doesn't run, its data stays. Off is the start for all but Auth, AI and Push.
- **Coco Cloud's own web pages** (`src/web`, at `<server>/cloud` or a domain, like `cloud.example.com`) come with the server, like every app's: apps on and off, who does the AI,
  what the server is. The phone app does the same over `/cloud/api/v1` and asks Auth for the app `cloud`; the sessions of today's `push` become `cloud` when the data moves.
  What needs the Cloudflare account (updates, files, Mail's domain, signing in to ChatGPT) is only in the phone app: the server holds no Cloudflare login.
- **Settings of the whole server** (`coco_settings`, encrypted with `SETTINGS_KEY`): the AI choice, which counts before what the server was installed with.
- **Size**: 1.3 MB compressed.
- To try it: `workers/coco/.dev.vars` with the secrets that `wrangler.jsonc` lists, `npx wrangler d1 migrations apply coco --local`, `npm run dev`.

## The database

- One D1 database, `coco`. Every table carries its app's name (`mail_messages`, `messenger_messages`): ten names are used by more than one app
  today (`users`, `events`, `people`, `settings`, `devices`, `accounts`, `contacts`, `counters`, `messages`, `drafts`).
- One list of migrations, starting with one file that makes the present shape. No table is made for an app that is off only if that stays simple;
  empty tables cost nothing.
- **Limits of our own**, shown in Coco Cloud and enforced by the server: storage per app, and caches (translations, images, search text) that are
  cleaned by age and size. The Free plan has 500 MB per database, 5 million rows read and 100,000 written a day *for the whole account*.
  All of Coco is about 11 MB today, but Jobs alone reads 2.2 million rows a day: that is fixed first.

## Scheduled work

One cron trigger, every minute, in place of five. A run has 10 ms of CPU time and 50 calls on the Free plan, so it only starts what is due
(`src/cron.ts`), each app's work in a Durable Object of its own (`Runner`), whose run has limits of its own.

## Getting it onto an account

- CI builds the server as one release, `server-v<code>`: the manifest `bundle-server.mjs` makes, the files, and a signature. The signing key is a
  GitHub secret of its own, never the app's; its public half is in Coco Cloud, which refuses anything else, and anything older than what runs.
- Coco Cloud asks before the first download and says what it is. Updating by itself is a switch, off at first.
- `scripts/deploy` does the same from a computer, with the same release. Whatever installed it, the server says its version and how it was installed.
- A failed update puts back the worker and the database, as `ServerSetup` does now.
- **To find out first**: whether our Cloudflare sign-in may ask for "Queues Edit" and "Email Sending Edit". API tokens have these permissions,
  but the docs don't list what an OAuth client gets. If it can't, Mail does its queue with a Durable Object, and sending from a domain is set up in the dashboard.

## App and server of different ages

- `GET /info`, without signing in: the server's version and the oldest app version it still speaks with, per app. Signed in also: which apps are on, whether there is AI,
  whether the plan is paid. `core:cloud` reads it; the sheets of `rememberFeature` ask it what is missing.
- Every request carries the app's version (`Coco-App: birthday/974759`; built in the server, not yet in the apps). Too old: `426 app_too_old`, and the app shows one shared page, "Update to go on with Coco Cloud". The data
  on the phone stays usable and unsent changes are kept.
- Proposed rule, to replace "old versions may break" in `CLAUDE.md` once this server is live: the API only grows; something is removed when no app
  version of the last three months uses it. This is for the API alone; inside the code there is still one way of doing each thing.

## Moving the owner's servers over

Secrets can't be read back from Cloudflare, only by the worker that has them. Two matter: `PASSWORD_PEPPER` (without it no password
works) and Mail's `TOKEN_ENC_KEY` (without it every mailbox has to be connected again). How they move without ever being shown or logged is worked out
and tried with made-up ones first.

1. The new server runs beside the old ones under an address of its own, with made-up data, until every app works against it.
2. *With the owner's yes*: note every database's restore point; copy; compare the number of rows and a checksum per table.
3. The switch, at a quiet moment: old servers stop writing, the last changes are copied and compared, then the domains point to the new server.
   `mail.cocoparrot.com` and the others stay as addresses of the same server, so API keys, webhooks and connected agents go on.
   Durable Objects: Mail's outbox is emptied first, the ChatGPT login moves, the push and live hubs start fresh.
4. The old databases stay untouched until the owner says they may go. Going back is pointing the domains at the old servers.

## Order

| Step | What | Who |
|---|---|---|
| 0 | Jobs reads far fewer rows | Jobs |
| 1 ✓ | The frame: `workers/coco`, base paths, one database, one cron, `/info`, `426`, Auth, AI and Push as its first modules | Master Chief |
| 2 ✓ | Every app as a part of it, with all its tests | Master Chief |
| 3 | The signed download, `core:cloud` for one server, Coco Cloud's pages and name | Master Chief |
| 4 | The sheets for AI and the paid plan in every app | each app's session |
| 5 | Moving the owner's servers over | Master Chief, with the owner's yes |
| 6 | The old workers, the bundles in the apps and `docs/OPEN.md` §2 go | Master Chief |

Until step 5 the old servers stay the product: fixes go there, and a module that is already moved gets them too, so steps 3 and 4 should be short.
