# One server for all of Coco

> **Status: a plan, nothing of it is built.** What the owner decided on 28 December 2026 is marked **decided**; the rest is the Master
> Chief's design. Until a step is done, `ARCHITECTURE.md` and `OPEN.md` describe what is there. Moving live data needs the owner's own
> yes, apart from this plan. When it is all done, what is still true here moves into those two and this file goes.

## What is decided

1. **One server** instead of ten, Mail included from the start. It holds the code of every app; an app is turned on or off. Nextcloud
   is the model.
2. **One database**, and lean: the Cloudflare account has other projects in it, so its limits aren't Coco's to use up.
3. **No server code in the apps.** Coco Hub downloads the server, so that a server update needs no app release.
4. **Coco Hub becomes Coco Cloud**, the control panel of one's running server. It is one way to install it; a script or an agent are others, and
   it manages those servers too.
5. Mail's sending and queue are set up from there as well.
6. A feature that lacks something (cloud, AI, Cloudflare's paid plan) says so where it is touched, signed in or not, in every app.
7. The server can tell an app that it is too old, and the app then asks for an update.

## The server

- `workers/coco` is the one worker: `fetch`, `scheduled`, `queue` and the Durable Objects. Each app is a module, `workers/coco/src/<app>`, moved there with
  its tests. `packages/*` stay.
- **Addresses**: one origin, a path per app: `/auth`, `/mail`, `/messenger`, `/jobs`… Links in the web pages are absolute today (Mail has about 140), so
  each module gets its base path from one place.
- **Between modules**: plain function calls in place of service bindings. A module exports only what others may call (`AuthService`,
  `AiService`, `CalendarService`… as they are now); nothing reads another module's tables.
- **Signed in once is signed in everywhere**, but `user_apps` still decides what an account may use, and an API key still reaches only its app.
- **Turned off**: the module's routes answer `app_off`, its scheduled work doesn't run, its data stays. Off is the start for all but Auth.
- **Size**: the ten bundles are 2.2 MB compressed when simply added up, Jobs nearly half of it; much of that is the same code ten times. A worker has one second
  to start, so heavy parts (PDF, argon2, the mail parser) are loaded when they are needed.

## The database

- One D1 database, `coco`. Every table carries its app's name (`mail_messages`, `messenger_messages`): ten names are used by more than one app
  today (`users`, `events`, `people`, `settings`, `devices`, `accounts`, `contacts`, `counters`, `messages`, `drafts`).
- One list of migrations, starting with one file that makes the present shape. No table is made for an app that is off only if that stays simple;
  empty tables cost nothing.
- **Limits of our own**, shown in Coco Cloud and enforced by the server: storage per app, and caches (translations, images, search text) that are
  cleaned by age and size. The Free plan has 500 MB per database, 5 million rows read and 100,000 written a day *for the whole account*.
  All of Coco is about 11 MB today, but Jobs alone reads 2.2 million rows a day: that is fixed first.

## Scheduled work

One cron trigger, every minute, in place of five. A run has 10 ms of CPU time and 50 calls on the Free plan, so it only looks up what is due
and wakes one Durable Object per piece (one mailbox, one calendar, Jobs' queue), whose run has limits of its own. Nothing is due: one small read.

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
- Every request carries the app's version. Too old: `426 app_too_old`, and the app shows one shared page, "Update to go on with Coco Cloud". The data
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
| 1 | The frame: `workers/coco`, base paths, one database, one cron, `/info`, `426`, Auth, AI and Push as its first modules | Master Chief |
| 2 | Birthday as the example of a module, then one app at a time, each with all its tests | Master Chief, then each app's session |
| 3 | The signed download, `core:cloud` for one server, Coco Cloud's pages and name | Master Chief |
| 4 | The sheets for AI and the paid plan in every app | each app's session |
| 5 | Moving the owner's servers over | Master Chief, with the owner's yes |
| 6 | The old workers, the bundles in the apps and `docs/OPEN.md` §2 go | Master Chief |

Until step 5 the old servers stay the product: fixes go there, and a module that is already moved gets them too, so step 2 should be short.
