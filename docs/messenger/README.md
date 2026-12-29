# Coco Messenger

SMS from your phones in one inbox, on the web and in the Android app. Backend: `workers/messenger` (Cloudflare Worker,
Hono, D1 `coco-messenger`). App: `android/apps/messenger`. API: [`API.md`](API.md).

## Backend (`workers/messenger`)

From the repo root:

```bash
npm install                    # npm workspaces
npm run dev                    # the whole server with every app (docs/ONE_SERVER.md)
npm test -w @coco/messenger-worker
npm run typecheck -w @coco/messenger-worker
npm run deploy -w @coco/messenger-worker   # coco-auth must be deployed first (service binding AUTH)
```

Device API (Coco Auth access token of the phone's sign-in session, see `API.md`): `/api/device/register`, `/messages`,
`/outbox`, `/push`, `/push/socket`. Data lives in D1 (`workers/messenger/migrations/`); apply with
`npx wrangler d1 migrations apply coco-messenger --remote` in `workers/messenger`.

After adding bindings to `wrangler.jsonc` run `npm run cf-typegen -w @coco/messenger-worker`. It has no secrets. Full deploy:
[`docs/DEPLOY.md`](../DEPLOY.md); on a Cloudflare account of your own: the same page, "Your own server".

Push has two ways to a phone ([`API.md`](API.md) §5, [`packages/push`](../../packages/push)): the phone's own WebSocket,
held by one `PushHub` Durable Object per phone, and Coco Cloud or another UnifiedPush app.

## Android (`android/apps/messenger`)

A minimal default-SMS app: conversation list, chat view, new message, and cloud sync. Build and module notes:
[`android/README.md`](../../android/README.md).

- **Names** come from the phone's own contacts (`data/Contacts.kt`) and stay on the phone: the server only knows numbers.
- **Sending**: a long text is sent once the radio confirmed every part (`sms/PartsLeft.kt`). Sending a failed one again
  is a new message; the failed one is no longer shown (`withoutResent`).
- **Sent later** (`sms/Scheduled.kt`): holding Send schedules a text. This phone keeps it (`PhoneState`) and sends it at its time by an alarm, also
  through another phone's line; what is missed while the phone is off goes out when it is on again. One that couldn't be sent waits under Scheduled.
- **Your own server**: the app sets it up on your Cloudflare account ([`OPEN.md`](../OPEN.md) §2). For one deployed by hand,
  "I have a server already" takes its addresses ([`DEPLOY.md`](../DEPLOY.md), "Your own server").
- **How notifications arrive**: asked once Coco Cloud is on, changeable under Settings, account. Coco Cloud, **Always connected** (the app's own WebSocket, with a permanent notification) or **Check
  now and then** (about every 15 minutes, nothing stays running).

- **First start** (`ui/FirstStart.kt`, the shared `core:onboarding`): slides, becoming the phone's SMS app (needed to receive SMS),
  permissions, Coco Cloud and notifications.
- **Without an account** it is a complete SMS app: stars, pins, archive, spam, trash, drafts and search work on this phone's
  own SMS. What Android's SMS database has no place for is in `data/PhoneState.kt` (the only copy, never started over);
  `data/PhoneInbox.kt` makes the drawer, lists and chats of it by the server's rules. The screens are the same as with an
  account: the phone's own SMS are line `0` (`PHONE`). Spam and trash hide an SMS; it stays in Android's database.
  What was in the trash for 30 days is deleted there (`sms/Trash.kt`), and on the server (`core.ts`, `emptyTrash`).
- **How a chat looks and sounds** (`PhoneState.looks`, `ui/screens/ChatSheet.kt`: tap its name): colour, background, muting, SIM card, and a sound of
  its own, which is a notification channel (`chat:<key>`) that Android's settings change. What holds for every chat is in `data/Prefs.kt`.
- **Two SIM cards**: a new conversation asks which one, an answer goes from the one they wrote to (`Cloud.answerSim`); Settings can fix both.
- **Undo after sending**: the text waits as a scheduled one for these seconds (`Scheduled.sendNow`). **Reminders** share its alarm (`sms/Reminders.kt`).
- **Delivered**: two ticks once the network says so (`SmsDeliveredReceiver`); only the phone that sent it knows.
- **Blocked** numbers, and words in texts of people who aren't contacts, go to Spam without a sound, before the spam filter and without a server.
- **SIM cards** in the drawer: a SIM icon for one in this phone, a cloud for one on another phone. "Add a SIM card" explains how
  another phone is added (`ui/screens/AddPhoneScreen.kt`). Without a server it introduces that first, as translation and
  "Search with AI" do (`ui/Features.kt`; [`docs/OPEN.md`](../OPEN.md) §5).
- **Coco Cloud** (Settings): a server of your own, or your **Coco account** (Coco Auth, shared with mail). The phone registers itself as a
  device (by its installation id, so signing in again keeps the same device), uploads its full SMS history and then
  what was done with it, then every incoming/outgoing SMS (WorkManager, retries offline).
- **Settings are the same on all phones of a person** (`cloud/SavedSettings.kt`, `workers/messenger/src/settings.ts`): with a server, the look, colours, backgrounds
  (pictures too), how chats look, muting, what is blocked, translation and the switches are saved there, and a new phone gets them when it signs in.
  The latest change of each counts. SIM cards, the app lock and notification sounds are of one phone and stay on it. A new setting goes into `MessengerSettings`.
- **What is done is written to the phone first** and shown at once, with an account too: `PhoneState.changes` holds what the
  server hasn't heard, also through a restart or when the server ended the session, and `cloud/Unsent.kt` sends it.
  Signing out asks whether what belongs to this phone's own conversations stays on it; another account that signs in is asked too.
- **Spam filter** (`sms/SpamFilter.kt`; needs a server with AI): before the notification, the phone asks `POST /spam` about a text of
  a sender who isn't a contact, was never answered and was never taken out of Spam. From 0.8 on (`workers/messenger/src/spam.ts`) it goes to
  Spam without a sound, and is uploaded as such (`spam: true`), so no other phone notifies. After 7 s, or when anything fails, it
  arrives like any other. On by default; the switch is in Settings.
- **Notifications**: Reply (inline), Mark as read, Delete as buttons; **Report spam** inside the expanded
  notification (Android shows at most 3 action buttons).
- **Send from web**: messages written on the web are queued; the phone picks them up at once when it has push
  (Google's or its own connection), otherwise every ~15 minutes / when the app opens.
- **MMS** (`mms/`): pictures, other files and group messages are received, pictures are sent (the paperclip), and groups are
  answered, which always takes an MMS. The network only sends a notice; it is
  kept as a message at once (`MmsStore.keepNotice`), Android downloads the rest, and it is tried again for two days or when the
  person taps Download. They live in Android's MMS database and have negative ids. A group is a conversation of its own, whose
  address is its people with commas between.
  A picture to send is made small enough for the network and written anew, so its place isn't sent along (`MmsPictures`); one that
  failed keeps its pictures and is sent again in its own place (`MmsSender`). 
- **MMS elsewhere** (`workers/messenger/src/attachments.ts`): the phone uploads what an MMS consists of with the message, then the
  files the server asks for (`FilesWorker`: up to 10 MB each, newest first, those older than three days only on Wi-Fi). They are
  kept in the D1 database, in pieces, up to 250 MB together; then the oldest give way and are only on the phone. The web and
  other phones show them, and send pictures and to groups: the picture waits on the server until the phone of the line fetched
  and sent it. An MMS's `body` starts with a line that says what is in it ("2 pictures"), for lists, search and notifications.
- To test MMS on an emulator: `adb root`, turn MMS on (`cmd phone cc set-value enabledMMS true`), set the `mmsc` of its row in
  `telephony.db` (`carriers`) to a server on `10.0.2.2` that answers M-Send.conf, and to receive call `injectSmsPduForSubscriber`
  of the `isms` service with a class 1 WAP push whose location is on that server (the emulator drops binary SMS from its console).

**Store page** (F-Droid): `android/apps/messenger/fastlane/metadata/android/en-US/`: texts, icon, screenshots (of made-up people and
messages) and `changelogs/default.txt`, what is new in the current version.

## Web app

https://messenger.cocoparrot.com: sign in with your Coco account (the Coco Auth owner, or a user the owner gave the
`messenger` app; TOTP second step if enabled). Passwords, TOTP, sessions and API keys are managed in Coco Auth
(https://auth.cocoparrot.com). Shows all conversations, a spam folder, and lets you send SMS through the phone.
