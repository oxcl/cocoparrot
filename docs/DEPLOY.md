# Deploying the Coco backends

The whole backend, from zero, on the Cloudflare account that serves `cocoparrot.com`: Coco Auth (`coco-auth`), Coco AI (`coco-ai`), then
Mail (`cocomail`) and Messenger (`coco-messenger-api`). Commands run from the repo root unless a step says otherwise.

Coco Auth starts empty: nobody's old password or key is carried over. You create the owner once with `POST /v1/setup`
and then sign in on every app and phone with that account. Mail and Messenger map the Coco Auth owner to their own
owner (messenger: local user 1; mail: the owner needs no row), so the mail accounts, SMS lines and messages stay
yours.

## Order: servers first, then the apps

The APKs are released by CI on every push to `main` (GitHub releases), the workers are deployed by Claude (`CLAUDE.md`, "Shipping"), and new apps
don't work with old workers: a messenger phone can't sign in or register for notifications, and the sign-in screen's
"Server" check needs mail's `GET /health`. So, **before installing the new APKs**:

1. Coco AI, when it changed: apply its migrations and deploy it (§1a);
2. messenger: apply its migrations and deploy it (§3);
3. mail: apply its migrations and deploy it (§2);
4. then install the new APKs.

An older messenger app gets no notifications from the new server until it is updated, so update the phones right after.

## 0. Before you start

- `npm install`, then `npx wrangler login` (or `CLOUDFLARE_API_TOKEN` + `CLOUDFLARE_ACCOUNT_ID`); check with
  `npx wrangler whoami`.
- `npm run typecheck && npm test` is green.
- Have the Android builds that go with this backend ready (both apps sign in with Coco Auth; Messenger sends its
  `installationId`).
- Note a restore point of each product database (D1 Time Travel keeps 30 days), and export what can be exported
  (`cocomail` has an FTS5 table, which `d1 export` refuses, so export its plain tables by name):
  ```sh
  npx wrangler d1 time-travel info coco-messenger      # prints the current bookmark
  npx wrangler d1 time-travel info cocomail
  npx wrangler d1 export coco-messenger --remote --output backup-messenger.sql
  npx wrangler d1 export cocomail --remote --table accounts --table messages --table devices … --output backup-mail.sql
  ```
  Keep the exports off the repo (they hold mail provider tokens).

## 1. Coco Auth (always first)

```sh
cd workers/auth
npx wrangler d1 create coco-auth
```

Put the printed `database_id` into `workers/auth/wrangler.jsonc` (done for this account: `coco-auth` is `8d89fbf9-…`), then:

```sh
npx wrangler d1 migrations apply coco-auth --remote
npm run keygen
```

`npm run keygen` (`scripts/keygen.mjs`) prints fresh values for the three secrets:

| Secret | What it is | Value to store |
|---|---|---|
| `AUTH_SIGNING_KEYS` | Ed25519 private JWKs that sign access tokens; the first one signs, all verify | a JSON **array** around the printed JWK: `[{"kty":"OKP",…}]` |
| `PASSWORD_PEPPER` | HMAC key mixed into every password hash and the TOTP seal key | the printed `{"current":"p…","keys":{"p…":"…"}}` as is |
| `SETUP_TOKEN` | one-time secret for `POST /v1/setup` | the printed random string |

Store them (each command prompts for the value; piping works too, e.g. `echo '[…]' | npx wrangler secret put …`):

```sh
npx wrangler secret put AUTH_SIGNING_KEYS
npx wrangler secret put PASSWORD_PEPPER
npx wrangler secret put SETUP_TOKEN
npx wrangler deploy
cd ../..
curl https://auth.cocoparrot.com/health          # {"ok":true}
```

`wrangler deploy` attaches the custom domain `auth.cocoparrot.com` (the `routes` entry with `custom_domain: true`
creates its DNS record and certificate; it can take a minute to answer). Keep a copy of `PASSWORD_PEPPER` somewhere
safe: without it no password and no TOTP seed can be checked.

Create the owner (username: `^[a-z0-9][a-z0-9._-]{2,63}$`; password: 12+ characters, not containing the username):
open `https://auth.cocoparrot.com/#setup=<SETUP_TOKEN>` and fill in the form (the fragment never reaches the
server; the console signs you in afterwards). Or with curl:

```sh
curl -X POST https://auth.cocoparrot.com/v1/setup -H 'Content-Type: application/json' \
  -d '{"setupToken":"<SETUP_TOKEN>","username":"<you>","password":"<a long passphrase>"}'
```

Once the owner exists `/v1/setup` answers `409 already_set_up` whatever the token, so the token is spent; delete it
anyway with `(cd workers/auth && npx wrangler secret delete SETUP_TOKEN)`.

Sign in to the console at https://auth.cocoparrot.com and turn on two-step verification. To make it mandatory for the
owner, set `REQUIRE_OWNER_MFA` to `"true"` in `workers/auth/wrangler.jsonc` and deploy again.

## 1a. Coco AI (before Mail and Messenger, they bind it)

Translation and agentic search. No domain: it is reachable only through service bindings. OpenCode Go is meant for
coding-agent traffic, so this is for the owner's low-volume use: results are cached hard and calls identify as
`coco-ai/1.0`.

```sh
cd workers/ai
npx wrangler d1 create coco-ai               # done for this account (`93dd0baa-…` in wrangler.jsonc)
npx wrangler d1 migrations apply coco-ai --remote   # before every deploy that brings new ones
npx wrangler secret put OPENCODE_API_KEY     # the owner's OpenCode Go key; never commit it
npx wrangler deploy
cd ../..
```

Mail and Messenger fail to deploy while `coco-ai` does not exist, and must be deployed after a `coco-ai` that has every
method they call (`/translate/document` needs `translateDocument`, `/search/agent` needs `step`). So the order is always
`coco-ai` (migration, then deploy), then Mail and Messenger, then the apps. Never set `DEV_LLM_URL` here: it is for local
development and ignored unless it points at the machine itself. Details: [`docs/ai/API.md`](ai/API.md).

## 2. Mail

Secrets of `cocomail` (`npx wrangler secret list` in `workers/mail` shows what is set):

| Secret | Needed | How to get it |
|---|---|---|
| `TOKEN_ENC_KEY` | yes | already set: **keep it**. It encrypts the stored provider tokens of every connected mail account; a new value makes all of them unreadable. (Only a brand-new install generates one: `openssl rand -base64 32`.) |
| `SESSION_SECRET` | yes | already set: keep it. Signs OAuth state, connect tickets and `/img` links. New value: `openssl rand -base64 32` (only invalidates open links and flows). |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | yes | Google Cloud console → APIs & Services → Credentials → the web OAuth client of your project. |
| `PUBSUB_TOPIC`, `PUBSUB_SA_EMAIL` | optional (Gmail push; without them Gmail is polled) | `projects/<project>/topics/gmail-push` and the push subscription's service account, `pubsub-push@<project>.iam.gserviceaccount.com` (`docs/mail/README.md`, Google Cloud setup). |
| `MS_CLIENT_ID`, `MS_CLIENT_SECRET` | optional (Outlook) | already set if Outlook accounts are connected. Azure portal → App registrations → the app (client id; Certificates & secrets). |
| `FCM_SERVICE_ACCOUNT` | optional (Google push for the phones that choose it; the phones' own connection needs no secret) | already set if push works. Firebase console of the mail app → Project settings → Service accounts → Generate new private key; `npx wrangler secret put FCM_SERVICE_ACCOUNT < key.json`, then delete the file. |
| `API_TOKEN`, `SETUP_TOKEN` | **delete** | the old shared bearer token and the old owner setup; nothing reads them. |

Migrate and deploy right after each other (between the two the running code and the schema don't match):

```sh
cd workers/mail
npx wrangler d1 migrations apply cocomail --remote     # 0020_coco_auth … 0025_drafts
npx wrangler deploy                                    # also creates the PushHub Durable Object (tag v2) and Outbox (v3)
npx wrangler secret delete API_TOKEN
npx wrangler secret delete SETUP_TOKEN
cd ../..
```

`0020_coco_auth` creates `people` (per-user grants) and `person_seen`, recreates `devices` (owned by a Coco Auth
user; the rows of the old logins go, the app registers again after signing in) and drops the old login tables
(`users`, `members`, `api_keys`, `agent_seen`, `login_attempts`). Mail accounts and messages are untouched.

`0022_push_transports` recreates `devices` (one Coco Auth session of the app, with its push transport), so every phone
registers again at its next start, and records when each message was stored (`GET /api/device/new`). The `PushHub`
Durable Object (one per phone with its own connection) comes with the deploy (`wrangler.jsonc` migration `v2`, free
plan). The code before it can't use the new `devices` table, so deploy right after migrating, and update the mail app
together with it: an older app registers at `/api/devices`, which no longer exists, and gets no notifications.

## 3. Messenger

Secrets of `coco-messenger-api`:

| Secret | Needed | How to get it |
|---|---|---|
| `FCM_SERVICE_ACCOUNT` | optional (Google push for the phones that choose it; the phones' own connection needs no secret) | already set if push works. Firebase console of the messenger app (`com.cocoparrot.messenger`) → Project settings → Service accounts → Generate new private key; `npx wrangler secret put FCM_SERVICE_ACCOUNT < key.json`, then delete the file. |
| `WEB_PASSWORD`, `SESSION_SECRET` (and `WEB_USERNAME` if it is listed) | **delete** | the old web login; nothing reads them. |

```sh
cd workers/messenger
npx wrangler d1 migrations apply coco-messenger --remote
npx wrangler deploy
npx wrangler secret delete WEB_PASSWORD
npx wrangler secret delete SESSION_SECRET
cd ../..
```

`0007_coco_auth` links local users to Coco Auth (`users.auth_user_id`; the Coco Auth owner always maps to user 1),
drops the password columns and `api_keys`, rebuilds `devices` (now: one phone installation of one user, with
`installation_id` and `session_id`; no device token) and rebuilds `outbox` (every item has a line and a user). Phones
paired with the old device tokens go, with everything they synced (lines, messages, read state, drafts, outbox, crash
reports): a phone uploads its whole SMS store again after signing in, so nothing is lost or doubled.

`0009_push_transport` turns the Firebase token of a device into a push registration (`push_transport`, `push_token`);
phones with a token keep getting Google's push. The code before it doesn't know the new columns, so deploy right after
migrating. The deploy also creates the `PushHub` Durable Object class (the phones' own connections); it needs nothing set
up by hand.

## 4. Birthday

It sends nothing itself: Coco Calendar (step 8) reminds of the dates. The two bind each other, so the very first deploy is there.

```sh
cd workers/birthday
npx wrangler d1 create coco-birthday        # done for this account: 444a528d-… (already in wrangler.jsonc)
npx wrangler d1 migrations apply coco-birthday --remote
npx wrangler deploy
cd ../..
```

Coco Auth must list the app (`APPS` in `workers/auth/wrangler.jsonc` now has `birthday`): deploy `coco-auth` again
first, then give each user the app in the console (the owner has it already).

## 5. Pills

Coco Calendar rings the reminders on the phone, so the worker only stores and syncs. A push tells a phone to sync, so that
an alarm answered on another device stops: over the phone's own connection (the `PushHub` Durable Object, created by the
deploy) or, with the Firebase key, over Google's push.

```sh
cd workers/pills
npx wrangler d1 create coco-pills            # done for this account (`93dd0baa-…` in wrangler.jsonc)
npx wrangler d1 migrations apply coco-pills --remote
npx wrangler secret put FCM_SERVICE_ACCOUNT < key.json    # same service account as the others
npx wrangler deploy
cd ../..
```

It and the calendar worker bind each other (`CalendarService.pillsChanged`, `PillsService.doses`): when both exist, deploy Pills first;
for the very first time see "Calendar" below. Deploy `coco-auth` first (its `APPS` has `pills`), then give users the app in the console. Firebase: add an Android app
with the id `com.cocoparrot.pills`, put its `google-services.json` into the repo secret `GOOGLE_SERVICES_PILLS`.

## 6. Coco Lab

The experiments for the next Coco Assistant (`docs/assistant/LAB.md`). A database for recordings of tests (`coco-assistant`, migrations as for the others) and no secret: the user gives their own keys
(ElevenLabs, DeepSeek) or their ChatGPT login on the page. One small model runs on Workers AI, on the account's daily free neurons, and costs money beyond them.

```sh
cd workers/assistant && npx wrangler d1 migrations apply coco-assistant --remote && npx wrangler deploy && cd ../..
```

Deploy `coco-auth` first (its `APPS` has `assistant`).

## 7. Jobs

Deploy `coco-auth` (its `APPS` has `jobs`) and `coco-ai` first: this worker binds both.

```sh
npm run deploy -w @coco/auth-worker

cd workers/jobs
npx wrangler d1 create coco-jobs             # done for this account (`5e0bc6b0-…` in wrangler.jsonc)
npx wrangler d1 migrations apply coco-jobs --remote
npx wrangler r2 bucket create coco-jobs      # documents, the photo and CV files; keep it private, no public address
npx wrangler secret put FCM_SERVICE_ACCOUNT < key.json    # same service account as the others
npx wrangler deploy
cd ../..
```

`FCM_SERVICE_ACCOUNT` is the only secret, and optional: without it phones use their own connection. A cron every 10 minutes
does what time alone brings about (follow-ups due, agents that went quiet, claims that ran out).

Firebase: add an Android app with the id `com.cocoparrot.jobs`, put its `google-services.json` into the repo secret
`GOOGLE_SERVICES_JOBS`. Without it the app builds, but Google push isn't offered.

Agents get their own keys: in the app, Control → Agents → Add. The key is shown once; "Share it with instructions" also
says where the agent finds its guide.

Cloudflare's Browser Integrity Check answers `403 error code: 1010` to some libraries by the `User-Agent` they send by
themselves (Python's urllib), before the Worker runs. The agents' guide tells them to send one of their own. To let the
others in too, turn the check off for the API alone, in the dashboard (wrangler can't): Rules, Configuration Rule,
`http.host eq "jobs.cocoparrot.com" and (starts_with(http.request.uri.path, "/api/") or http.request.uri.path eq "/mcp")`, Browser Integrity Check off.

## 8. Calendar

Events, copies of the Google and Outlook calendars of the accounts connected in Mail, Coco Birthday's dates and Coco Pills' doses.
It binds `AUTH`, `MAIL` (`cocomail`, entrypoint `MailAccounts`), `BIRTHDAY` (`coco-birthday-api`, entrypoint
`BirthdayService`) and `PILLS` (`coco-pills-api`, entrypoint `PillsService`); all three products bind it back as `CALENDAR`. One cron runs every minute (it wakes phones whose alarm is due), one every five minutes (the
other calendars).

```sh
cd workers/calendar
npx wrangler d1 create coco-calendar        # done for this account: 7e836cdc-… (already in wrangler.jsonc)
npx wrangler d1 migrations apply coco-calendar --remote
npx wrangler secret put FCM_SERVICE_ACCOUNT < key.json    # same service account as the others; after the first deploy is fine
cd ../..
```

### The very first deploy

A service binding to a worker that doesn't exist fails the deploy, and `coco-calendar-api` needs `cocomail`,
`coco-birthday-api` and `coco-pills-api`, which need it. So those three go out twice, the first time without their `CALENDAR`
binding (until the last step, mails simply don't say whether an invitation is in the calendar):

```sh
npm run deploy -w @coco/auth-worker         # APPS has `calendar`
for w in birthday pills mail; do            # their new migrations first, if any
  cd workers/$w
  grep -v '"binding": "CALENDAR"' wrangler.jsonc > wrangler.first.jsonc
  npx wrangler deploy -c wrangler.first.jsonc # has BirthdayService, PillsService, MailAccounts
  rm wrangler.first.jsonc
  cd ../..
done
npm run deploy -w @coco/calendar-worker     # binds all three; attaches calendar.cocoparrot.com
npm run deploy -w @coco/birthday-worker     # now with CALENDAR
npm run deploy -w @coco/pills-worker
npm run deploy -w @coco/mail-worker
```

Later deploys are ordinary ones, in either order unless the RPC contract changed (then the answering worker first).

Then give users the app in the console. The calendar APIs must be on for the OAuth clients Mail uses: enable the
**Google Calendar API** in the Google Cloud project, and add the Graph permissions `Calendars.ReadWrite` and
`Calendars.ReadWrite.Shared` to the Azure app. An account connected before its sign-in covered calendars has to be
connected again in Mail. Phones are told to sync over Coco, over their own connection (the `PushHub` Durable Object,
created by the deploy) or, with the Firebase key, over Google's push. Firebase: add an Android app with the id `com.cocoparrot.calendar`, put its
`google-services.json` into the repo secret `GOOGLE_SERVICES_CALENDAR`.

## 9. Coco Dialer

The contacts, synced with the phone. No secrets, no push.

```sh
npm run deploy -w @coco/auth-worker         # APPS has `dialer`
cd workers/dialer
npx wrangler d1 create coco-dialer          # its id is in wrangler.jsonc
npx wrangler d1 migrations apply coco-dialer --remote
npx wrangler deploy
cd ../..
```

Then give users the app in the console (the owner has it already).

## 10. Notifications (the server of the app Coco)

After `coco-auth` (its `APPS` has `push`), before the products that send to it.

```sh
cd workers/push
npx wrangler d1 create coco-push             # done for this account (id in wrangler.jsonc)
npx wrangler d1 migrations apply coco-push --remote
npx wrangler deploy
openssl rand -base64 32 | npx wrangler secret put SEALING_KEY   # once; a new one makes the stored Firebase keys unreadable
cd ../..
```

A worker that sends to it needs `global_fetch_strictly_public` among its compatibility flags: without it Cloudflare refuses
a call to another worker of the same account by its public address.

## 11. Check

```sh
curl -s -X POST https://auth.cocoparrot.com/v1/login -H 'Content-Type: application/json' \
  -d '{"username":"<you>","password":"…","app":"messenger","client":{"kind":"cli","name":"smoke"}}'
curl -s https://messenger.cocoparrot.com/api/v1/me -H "Authorization: Bearer <accessToken>"
# the same with "app":"mail" and https://mail.cocoparrot.com/api/me
```

(With two-step verification on, `/v1/login` answers `{mfaRequired:true, mfaToken}`: finish with
`POST /v1/login/mfa {"mfaToken":"…","code":"123456"}`.) Then sign in to https://mail.cocoparrot.com and
https://messenger.cocoparrot.com with the same account: the mail accounts and the SMS history are there.

## 12. Phones

- **Mail**: install the new build and sign in with the Coco account. The app registers its push token again.
- **Messenger**: install the new build and sign in under Settings. The phone registers as a device by its
  installation id and uploads its SMS store. Signing in again later on the same phone keeps that device, its lines
  and its messages. At first start (an updated install too, once) it asks how notifications should arrive: Google push,
  the app's own connection ("Always connected") or only checking now and then. It can be changed in Settings.
- **Coco Dialer**: install the APK, choose it as the phone app, go through what Settings says about calls, sign in.
- **Birthday**: install the APK and sign in; its reminders come from Calendar, below.
- **Jobs**: install the APK, sign in, choose how notifications arrive and send the test from Control → Settings → Phones.
- **Calendar**: install the APK, sign in, allow notifications (and full-screen alarms in Settings); the Google and
  Outlook calendars appear a few minutes after the first sync.
- **Pills**: install Calendar (above) and go through what it asks the phone for, then install the APK, sign in, add a pill.

## Your own server

What someone else needs to run Coco Messenger on their own Cloudflare account, without the owner's domain, Firebase or
Coco AI. Two workers, two D1 databases, nothing else.

**Cloudflare plan.** Durable Objects with SQLite storage, D1 and Workers all exist on the Free plan, with two
catches the Workers Paid plan doesn't have:

- 10 ms CPU per request. Checking a password (argon2id, on purpose slow) takes longer, and Cloudflare tolerates that only
  now and then, so sign-in may fail with error 1102.
- 100,000 D1 rows written per day, for the whole account. A phone uploads all of its SMS after the first sign-in, and each
  message counts as 7 rows (the table and its indexes): about 14,000 messages use up the day. From then until midnight UTC
  D1 refuses queries in both databases, so signing in and staying signed in fail too. With more SMS than that on the
  phones, start on Paid (you can go back to Free after the first upload). Everyday use stays far below the limit.

Messenger's AI search fits into the Free plan's 50 calls per request. Mail's asks every account's provider too, which takes
more, so it needs Workers Paid.

1. `npm install`, `npx wrangler login`. `npx wrangler d1 create coco-auth` and `npx wrangler d1 create coco-messenger`.
2. Edit `workers/auth/wrangler.jsonc`:
   - `database_id`: yours.
   - `ISSUER`: the address auth will have, e.g. `https://coco-auth.<your-subdomain>.workers.dev`.
   - `APPS`: `"messenger"`.
   - Without a domain on Cloudflare: remove `routes` and set `"workers_dev": true`. With one: put your host name into
     `routes` and into `ISSUER`.
3. Edit `workers/messenger/wrangler.jsonc`:
   - `database_id`: yours. `AUTH_CONSOLE_URL`: the same address as `ISSUER`. `routes` / `workers_dev`: as above.
   - Remove the `AI` line from `services`. Translation is then off (the server answers `501 ai_off`, the app says so);
     everything else works. To have it, deploy `workers/ai` first (step 1a, with an OpenCode key of your own).
4. Deploy auth as in step 1 (migrations, `npm run keygen`, the three secrets, `wrangler deploy`) and create the owner at
   `<ISSUER>/#setup=<SETUP_TOKEN>`.
5. In `workers/messenger`: `npx wrangler d1 migrations apply coco-messenger --remote`, then `npx wrangler deploy`. It has no
   required secret.
6. Check: `<auth address>/health` and `<messenger address>/health` both answer 200.
7. In the app's sign-in screen open **Server**, enter the two addresses and sign in as the owner. For notifications choose
   the app's own connection. Google push needs a Firebase project of your own *and* an app built with its
   `google-services.json`; the F-Droid build has no Google push at all.

More people: add them in messenger's web settings or the auth console. Each `git pull` afterwards: apply the migrations,
then deploy, auth first.

### Coco Jobs on your own server

The same with `workers/jobs` in place of `workers/messenger`, or beside it (`APPS`: `"jobs"` or `"messenger,jobs"`):

- Tracking jobs works on Cloudflare's Free plan. For documents, the photo and PDFs of CVs turn **R2** on in the dashboard (it asks for a
  card), and for the PDFs also take **Workers Paid**: making one takes more CPU time than the Free plan allows. Without R2 remove
  `r2_buckets` from `workers/jobs/wrangler.jsonc` and leave out the bucket below.
- In `workers/jobs/wrangler.jsonc`: your `database_id` (`npx wrangler d1 create coco-jobs`), `AUTH_CONSOLE_URL` and `routes` /
  `workers_dev`. Remove the `AI` line of `services`, or deploy `workers/ai` first (step 1a, with an OpenCode key of your own):
  with it Coco answers what you write on a job. The applications are written by the assistant you connect.
- In `workers/jobs`: `npx wrangler r2 bucket create coco-jobs` (keep it private), `npx wrangler d1 migrations apply coco-jobs
  --remote`, `npx wrangler deploy`. No secret is needed.
- Coco Jobs is for one person: only the owner of that Coco Auth can sign in to it. Agents get their keys under Control.
- Backups: `npx wrangler d1 export coco-jobs --remote --output jobs.sql`, the same for `coco-auth`; files in R2 are separate.

### Coco Dialer on your own server

The same with `workers/dialer` (`APPS` with `dialer`): your `database_id`, `AUTH_CONSOLE_URL` and route in `wrangler.jsonc`,
`npx wrangler d1 migrations apply coco-dialer --remote`, `npx wrangler deploy`. No secret is needed. The app is complete without
it: it then only has the phone's own contacts.

### Coco Birthday on your own server

The same with `workers/birthday` in place of `workers/messenger`, or beside it (`APPS`: `"birthday"`, or with the others, such
as `"messenger,birthday"`). The Free plan is enough, but for the sign-in catch above.

- In `workers/birthday/wrangler.jsonc`: your `database_id` (`npx wrangler d1 create coco-birthday`), `AUTH_CONSOLE_URL` and
  `routes` / `workers_dev`. Remove the `CALENDAR` line of `services`, unless you run `workers/calendar` too.
- In `workers/birthday`: `npx wrangler d1 migrations apply coco-birthday --remote`, `npx wrangler deploy`. No secret is needed.
- In the app enter the two addresses under **Server**. The birthday address in a browser is the web app.
- **Reminders come from Coco Calendar**: without its worker and its app Coco Birthday is a list of who is next.

### Coco Pills on your own server

Its reminders are rung by the Coco Calendar app, and the worker binds `coco-calendar-api`, so it needs that too (above, "Calendar"). Then the same with
`workers/pills` (`APPS` gets `pills`): in its `wrangler.jsonc` your `database_id`
(`npx wrangler d1 create coco-pills`), `AUTH_CONSOLE_URL` and `routes` / `workers_dev`; then
`npx wrangler d1 migrations apply coco-pills --remote` and `npx wrangler deploy`. No secret is needed. Backup:
`npx wrangler d1 export coco-pills --remote --output pills.sql`.

## Later deploys

`npm run deploy -w @coco/auth-worker` (then the products if the RPC contract changed); new product migrations with
`npm run db:migrate:remote -w <workspace>` right before that product's deploy. Key rotation (signing keys, pepper):
[`docs/auth/API.md`](auth/API.md), "Deploying".

## Rolling back

Coco Auth can stay deployed either way. To undo a product: deploy its previous commit and restore its database with
D1 Time Travel (`npx wrangler d1 time-travel restore <db> --timestamp <before the migration>`) or from the step 0
export. The old secrets you deleted must be put back for the old code.
