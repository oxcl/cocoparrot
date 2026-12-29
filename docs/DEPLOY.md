# Deploying Coco's server

One worker, `coco`, with one D1 database, `coco`, for every app ([`ONE_SERVER.md`](ONE_SERVER.md)). Commands run in `workers/coco`.

## The owner's server

`wrangler.jsonc` is everybody's; [`live.json`](../workers/coco/live.json) adds what only the owner's has: its domains, the database, the
buckets, the queue and sending mail. `npm run deploy` puts the two together, applies the new migrations and replaces the worker;
`npm run live -- <command>` runs any other command of Wrangler's on it (`npm run live -- d1 execute coco --remote --command "…"`).

1. Be on the current `main` with a clean tree, and `npm run typecheck && npm test` green from the root.
2. Look at what is live, so nothing newer is overwritten: `curl -s https://cloud.cocoparrot.com/info` gives its version, and
   `npx wrangler deployments list --name coco` when it was deployed. Every app is in it: **a deploy ships what all sessions pushed to `main`.**
3. `npm run deploy`. It first says the database's restore point (the "bookmark"): note it.
4. Check it: `for a in cloud auth push mail messenger jobs calendar birthday pills dialer; do curl -s -o /dev/null -w "$a %{http_code}\n" https://$a.cocoparrot.com/health; done`
   answers 200 everywhere, and `npx wrangler tail coco` shows the scheduled work going through.

A migration is a new file in `workers/coco/migrations` with the next number and the app in its name (`0012_jobs_labels.sql`), and its tables have the
app's name in front (`jobs_labels`). What is deployed is never edited. The code before a migration has to work with the tables after it for the seconds
between the two; when it can't, say so in the commit.

Secrets (`npx wrangler secret list --name coco`): `AUTH_SIGNING_KEYS`, `PASSWORD_PEPPER`, `SEALING_KEY`, `SETTINGS_KEY`, `TOKEN_ENC_KEY`,
`SESSION_SECRET`, and for Mail's providers `GOOGLE_CLIENT_*`, `MS_CLIENT_*`, `PUBSUB_*` ([`mail/README.md`](mail/README.md)); for AI
`CHATGPT_LOGIN` and `OPENCODE_API_KEY`. They can't be read back. Without `PASSWORD_PEPPER` no password works, without `TOKEN_ENC_KEY` every
mailbox has to be connected again, without `SETTINGS_KEY` the AI has to be chosen again.

Rolling back: `npx wrangler rollback --name coco`; the data, if it has to be, with `npm run live -- d1 time-travel restore coco --bookmark <the one noted>`,
which takes back everything written since, for every app.

### What is left of the old servers

Until December 2026 every app had a worker and a database of its own. The workers are stopped (they answer nothing and do nothing on their own) and **must not be
deployed again**: they would take the addresses back. Two pass something on: `cocomail` takes in the mail to the owner's domains, because the zone's
Email Routing names it, and `coco-auth` tells the Assistant who someone is. The databases are untouched since the switch, and stay until the
owner says they may go.

## Someone else's server

Coco Cloud installs it from the phone and keeps it up to date ([`OPEN.md`](OPEN.md)). By hand, on any Cloudflare account:

1. `npm install`, `npx wrangler login`, `npx wrangler d1 create coco`.
2. Put your own values into `live.json`: `address` (a host name of yours on Cloudflare), `database_id`, and `hosts` empty (`{}`). Leave out the
   buckets, the queue and `send_email` you don't have: Jobs' files and Mail's pictures want R2, Mail for a domain of yours the others.
3. `npm run deploy`, then the secrets, once: `npm run keygen -w @coco/auth-worker` prints the two for sign-in (`AUTH_SIGNING_KEYS` is an array: put `[ ]` around the key); the other four are each
   `openssl rand -base64 32 | npx wrangler secret put <NAME> --name coco`.
4. Open the address: Coco Cloud's page turns the apps on and sets the AI.

The Free plan is enough for most of it. It allows 10 ms of computing per request, which checking a password goes over now and then, and
100,000 rows written per day for the whole account, which uploading a phone's first 14,000 messages uses up.

## The lab

`workers/assistant` is a worker of its own ([`assistant/LAB.md`](assistant/LAB.md)):
`npx wrangler d1 migrations apply coco-assistant --remote && npx wrangler deploy`.
