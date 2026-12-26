# Coco Messenger

SMS from your phones in one inbox, on the web and in the Android app. Backend: `workers/messenger` (Cloudflare Worker,
Hono, D1 `coco-messenger`). App: `android/apps/messenger`. API: [`API.md`](API.md).

## Backend (`workers/messenger`)

From the repo root:

```bash
npm install                    # npm workspaces
npm run dev:messenger          # wrangler dev (run `npm run dev:auth` too: sign-in goes through Coco Auth)
npm test -w @coco/messenger-worker
npm run typecheck -w @coco/messenger-worker
npm run deploy -w @coco/messenger-worker   # coco-auth must be deployed first (service binding AUTH)
```

Device API (Coco Auth access token of the phone's sign-in session, see `API.md`): `/api/device/register`, `/messages`,
`/messages/action`, `/outbox`, `/push`, `/push/socket`. Data lives in D1 (`workers/messenger/migrations/`); apply with
`npx wrangler d1 migrations apply coco-messenger --remote` in `workers/messenger`.

After adding bindings to `wrangler.jsonc` run `npm run cf-typegen -w @coco/messenger-worker`. Local secrets go in
`workers/messenger/.dev.vars` (see `.dev.vars.example`). The only secret is the optional `FCM_SERVICE_ACCOUNT`
(`npx wrangler secret put FCM_SERVICE_ACCOUNT < key.json` in `workers/messenger`, then delete the file). Full deploy:
[`docs/DEPLOY.md`](../DEPLOY.md); on a Cloudflare account of your own: the same page, "Your own server".

Push has two ways to a phone ([`API.md`](API.md) §5, [`packages/push`](../../packages/push)): the phone's own WebSocket,
held by one `PushHub` Durable Object per phone and always available, and Google's push when `FCM_SERVICE_ACCOUNT` is set.

## Android (`android/apps/messenger`)

A minimal default-SMS app: conversation list, chat view, new message, and cloud sync. Build and module notes:
[`android/README.md`](../../android/README.md).

- **Names** come from the phone's own contacts (`data/Contacts.kt`) and stay on the phone: the server only knows numbers.
- **Sending**: a long text is sent once the radio confirmed every part (`sms/PartsLeft.kt`). Sending a failed one again
  is a new message; the failed one is no longer shown (`withoutResent`).
- **Two builds**, both in every release: `coco-messenger.apk` (Google push, and the owner's servers as defaults) and
  `coco-messenger-foss.apk` (no Google code at all and no default server: sign-in asks for yours).
- **Your own server**: the app sets it up on your Cloudflare account ([`OPEN.md`](../OPEN.md) §2). For one deployed by hand,
  "I have a server already" takes its addresses ([`DEPLOY.md`](../DEPLOY.md), "Your own server").
- **How notifications arrive**: asked once sync is on, changeable under Settings, account. Google push (the `full` build, on a
  server with a Firebase key), **Always connected** (the app's own WebSocket, with a permanent notification) or **Check
  now and then** (about every 15 minutes, nothing stays running).

- **First start** (`ui/FirstStart.kt`, the shared `core:onboarding`): slides, becoming the phone's SMS app (needed to receive SMS),
  permissions, sync, AI and notifications.
- **Without an account** it is a complete SMS app: stars, pins, archive, spam, trash, drafts and search work on this phone's
  own SMS. What Android's SMS database has no place for is in `data/PhoneState.kt` (the only copy, never started over);
  `data/PhoneInbox.kt` makes the drawer, lists and chats of it by the server's rules. The screens are the same as with an
  account: the phone's own SMS are line `0` (`PHONE`). Spam and trash hide an SMS; it stays in Android's database.
- **Sync** (Settings): a server of your own, or your **Coco account** (Coco Auth, shared with mail). The phone registers itself as a
  device (by its installation id, so signing in again keeps the same device), uploads its full SMS history and then
  what was done with it, then every incoming/outgoing SMS (WorkManager, retries offline).
- **What is done is written to the phone first** and shown at once, with an account too: `PhoneState.changes` holds what the
  server hasn't heard, also through a restart or when the server ended the session, and `cloud/Unsent.kt` sends it.
  Signing out asks whether what belongs to this phone's own conversations stays on it; another account that signs in is asked too.
- **Notifications**: Reply (inline), Mark as read, Delete as buttons; **Report spam** inside the expanded
  notification (Android shows at most 3 action buttons).
- **Send from web**: messages written on the web are queued; the phone picks them up at once when it has push
  (Google's or its own connection), otherwise every ~15 minutes / when the app opens.
- MMS isn't supported yet.

## Web app

https://messenger.cocoparrot.com: sign in with your Coco account (the Coco Auth owner, or a user the owner gave the
`messenger` app; TOTP second step if enabled). Passwords, TOTP, sessions and API keys are managed in Coco Auth
(https://auth.cocoparrot.com). Shows all conversations, a spam folder, and lets you send SMS through the phone.
