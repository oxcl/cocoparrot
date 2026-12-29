# Coco Messenger API

Base URL: `https://messenger.cocoparrot.com/api/v1` (`https://sms.cocoparrot.com` is the same Worker). JSON in, JSON out. Errors are `{"error": "message"}` with a normal
HTTP status (400 bad input, 401 not signed in / bad key, 403 not allowed, 404 not found *or not visible to you*, 409, 413, 415).
Authentication failures come from Coco Auth's middleware: `401 {"error":"unauthenticated"}` with
`WWW-Authenticate: Bearer realm="coco"`, `403 {"error":"app_not_allowed"}` (the user may not use messenger),
`403 {"error":"csrf_rejected"}` (cookie write from another site).

This is the same API the web app and the Android app use, so agents, CLIs and other apps get the same capabilities,
limited by the permissions of the user they act as.

## 1. Users, clients and permissions

**Users** are people *and* agents. Each user has its own **feed**: its own unread state, stars, archive, pins and drafts.
All **clients** of the same user (its phones, browser sessions and API keys) share that feed. If you read a conversation
on one phone, it is read on your other phone and in the browser. It is *not* read for another user or for an agent.

| Kind | Signs in with | Can do |
|---|---|---|
| `owner` | their Coco account (web or phone), or an API key | everything, on every line; manages users, keys, lines and phones |
| `member` (a person) | their Coco account; can pair their own phone | what the owner granted per line, plus full access to the lines of phones they paired themselves |
| `agent` | API keys only (`Authorization: Bearer ck_…`) | what the owner granted per line |

Accounts live in **Coco Auth** (`https://auth.cocoparrot.com`, see `docs/auth/API.md`), shared by every Coco app: one
username and password (plus optional TOTP) for mail, messenger and the apps to come. Messenger keeps its own **local
user** per Coco account (its id is the `user.id` this API returns, its feed, its grants). The local row is created on
the first request of a Coco user who may use messenger (`feedSince` = that moment). The Coco owner is always local
user 1.

**Lines** are the SIMs of the paired phones (`line.id`). With several phones paired, every line ends up in one unified
inbox, and you can send through any line you're allowed to. The phone that owns the line actually sends the SMS.

**Permissions** are per line (or `line: 0` = every line, now and future):
- `read`: see the line's conversations and messages and receive its events. A line you can't read is invisible to you
  (it isn't listed; its URLs answer 404).
- `send`: send SMS through that line.
- `organize`: mark conversations or messages as spam, delete them or restore them. **Spam and trash are shared** by
  everyone and reach the phone itself. Read, star, archive, pin and drafts are per user and need only `read`.

**Feeds start at creation.** A new agent's feed starts when it is created (`feed: "new"`, the default): older messages
count as read *for it*. Pass `feed: "all"` to start with everything unread.

### Authentication
Every `/api/v1/*` and `/api/device/*` request carries a Coco Auth credential; messenger has no credentials of its own.
- **Apps and phones**: `Authorization: Bearer <access token>` from Coco Auth `POST /v1/login` with `app: "messenger"`
  (10-minute JWT; renew with `POST /v1/token`). Tokens are **bound to the app**: a token from a sign-in for another app
  (mail, the Coco Auth console) gets `401 unauthenticated` here.
- **API keys**: `Authorization: Bearer ck_…`. Create them in **Settings → API keys**, with `POST /keys`, or in the Coco
  Auth console. A key acts as its user, works in every app that user may use, is shown once and can be revoked at any
  time.
- **Browser**: the messenger web app's `/login` form signs in through Coco Auth (second step `/login/mfa` when TOTP is
  on) and sets the HttpOnly `coco_at`/`coco_rt` cookies; `/logout` ends the session. Cookie-authenticated writes must
  be same-origin (`Origin`/`Sec-Fetch-Site`) **or** JSON, else `403 csrf_rejected`.

### `GET /me`
```
{ user: { id, username, kind, feedSince }, client: { kind: "session"|"device"|"key", id, name }, owner,
  lines: [{ id, name, number, device, online, read, send, organize }] }
```

## 2. Reading

### `GET /views`: the sidebar, defined by the server
The shared sidebar shape ([`docs/SHARED.md`](../SHARED.md) §6, built with `@coco/items`). Render it rather than
hard-coding the views; names and groups may change.
```
{ groups: [ { id, name, views: [ { id, name, icon, unread, count?, enabled?, line? } ] } ] }
```
Today:
- **(no title)**: Inbox · Unread (conversations with an unread incoming message) · Starred · All messages · Archive
- **Phone lines**: one view per line you can read (`id: "line:<lineId>"`)
- **(no title)**: Sent · Drafts · Spam · Trash

Settings is a client screen, not a view.

- `unread` is the number of *unread conversations in your feed*, or `null` where no count is shown.
- `count` holds a plain total (Drafts).
- Line views carry `line: { id, deviceName, number, online, lastSeenAt, canSend }` and `enabled = online`. An offline line
  is shown greyed out. Its history stays readable, and messages you send wait until the phone is back.

`icon` is one of `inbox star all archive sim sent drafts spam trash`.

### `GET /conversations?view=VIEW&q=TEXT&before=MS&limit=N`
`VIEW` is a view id from `/views` (default `inbox`):
- `inbox`: conversations you haven't archived. Pinned conversations come first, on the first page.
- `starred`: starred conversations.
- `all`: everything except spam and trash.
- `archive`: archived conversations. They return to the inbox by themselves when a new message arrives.
- `line:<id>`: one line. Pinned conversations come first.
- `sent`: conversations by their last message *you* sent.
- `drafts`: your drafts.
- `spam`, `trash`. What has been in the trash for 30 days is deleted for good.

`q` keeps conversations with a matching message, with the same query syntax, folding and `tz` as `GET /search` (below).
`limit` is at most 200 (default 50). To page, pass the response's `next` as
`before`.

Response:
```
{ view, hasMore, next,
  items: [{ id: "<lineId>:<addressKey>", lineId, line, address, addressKey, snippet, fromMe, status, lastDate,
            unread, starred, pinned, archived, draft }] }
```
`status` is that of the message in `snippet`, as in a conversation; a draft has none.

A **conversation** is identified by `(lineId, addressKey)`. The same contact texting two of your SIMs makes two
conversations. `addressKey` normalizes formatting: phone numbers keep their last 10 digits, so `+1 (555) 123-4567` and
`5551234567` are the same conversation. Sender names like `Google` are lower-cased. A **group** (an MMS to several people) has
their numbers with commas between as its `address` and, sorted, as its `addressKey`; a message to it goes out as an MMS.

### `GET /conversations/:lineId/:addressKey?before=MS&limit=N&view=trash`
```
{ conversation: { id, lineId, line, lineOnline, canSend, canOrganize, address, addressKey, unread, readUntil,
                  starred, pinned, archived, draft },
  messages: [{ id, date, body, sender?, type, fromMe, status: "received"|"sent"|"sending"|"failed", spam, trashed }],
  pending:  [{ id, body, status: "pending"|"sending"|"failed", error, createdAt }],   // queued sends not yet on the phone
  hasMore }
```
Messages are oldest first, up to `limit` (≤ 500, default 100). Page backwards with `before=<date of the first message>`.
**Reading does not mark anything read.** Call `state` with `{read: true}`. A message `id` is `"<deviceId>:<localId>"`.
An MMS has a negative `localId`; its `body` starts with a line that says what is in it ("Picture"),
and `attachments: [{ id, type, name, size, state }]` are the files: `GET /attachments/:id` when `state` is `stored`; `waiting` means that the
phone hasn't brought it yet, `gone` that only the phone has it. A message in `pending` has them too, and its `body` is only the text. `sender` is who wrote it, in a group.

### `GET /lines`
Lines you can read: `{ lines: [{ id, name, number, carrier, slot, subId, deviceId, deviceName, online, lastSeenAt, perms }] }`.
A line is `online` if its phone talked to the server in the last 30 minutes.

### `GET /search`: message search
The shared search contract ([`docs/SHARED.md`](../SHARED.md) §3, served by `@coco/items`):
```
GET /search?q=<raw query>&tier=index|upstream&cursor=<opaque>&limit=<1..100, default 30>&container=<line id>&tz=<IANA>
→ { q, tier, items: [CocoItem], next: <cursor> | null }
```
Searches every message on the lines you can read (spam and trash excluded), newest first. Messenger has only the
`index` tier (the synced messages); `tier=upstream` answers `items: []`.
- **Query syntax** (shared, §2): every word and `"phrase"` must occur in the text or the sender; `from:x` (an incoming
  message from x), `to:x` (a message you sent to x), `with:x` (either), `in:x` (lines whose name contains x),
  `is:unread`, `is:sent`, `is:received`, `after:YYYY-MM-DD`, `before:YYYY-MM-DD` (not including that day; days in `tz`,
  default UTC). Filters alone are a valid query, and so is `container` alone (that line, newest first). Case, accents
  (`cafe` finds `Café`), compatibility forms, Persian/Arabic letter variants (`ي`/`ی`, `ك`/`ک`, …), zero-width
  characters and Persian/Arabic digits don't matter.
- A word that looks like a phone number (`555-123`, `+1 (555) 987`) matches by its digits, however the sender's number
  is written.
- `container` limits the search to one line (`404` if you can't read it).
- **Append-only paging:** pass `next` as `cursor` for the following page. Pages never overlap and never reorder, even
  when messages share a timestamp or new messages arrive meanwhile.
- **Items:** `app: "sms"`, `id: "<deviceId>:<localId>"` (the message id), `container: "<lineId>"`, `containerName`:
  the line's name, `thread`: the conversation id, `date`, `title` and `who`: the other party's address, `snippet`: the
  whole body, `unread` (an incoming message newer than your read mark), `fromMe`. `data`:
  `{ lineId, addressKey, address, body, deviceId, localId, type }`.

The Android app shows its own phone's matches instantly (same matching rules, from memory) and appends the server's
results after them; a result never moves once shown.

### `POST /search/agent`: agentic search
`{ q, tz?, people?, container? }` → NDJSON progress, the results as they are found and one final result: an LLM searches your lines with the search above
([`docs/ai/API.md`](../ai/API.md), "Agentic search").

### `GET /changes?since=CURSOR`: what changed (for sync)
```
{ cursor,
  states:   [{ conversation, lineId, addressKey, readUntil, starred, archivedAt, pinned, updatedAt }],  // your feed
  messages: [{ id, deviceId, localId, lineId, addressKey, spam, trashed, updatedAt }] }              // spam/trash flags
```
Start with `since=0` and pass the returned `cursor` next time. Phones use this to apply read state and deletions made
elsewhere. `since=0` returns only what is flagged now; later calls also return flags that were cleared (restores,
unspam). The cursor trails the clock by a few seconds, so the last few seconds may be repeated: entries are snapshots,
so applying one twice is harmless. Every entry with the same `updatedAt` comes in one page. Agents can poll it (people's open screens use `GET /live`, below) or `GET /conversations?view=inbox` every few seconds. Webhooks are planned (§6).

### `GET /live`: a WebSocket that says when something changed
For open screens (the web, the app while it is on screen): sign-ins only, not API keys. It carries no content, only that
something the caller can see has changed: read it again. The frames and the rules are in
[`docs/SHARED.md`](../SHARED.md) §13.

Drafts that another SMS app left on a phone aren't messages: the app doesn't upload them and the server ignores them.

## 3. Changing things

| Call | Body | Needs |
|---|---|---|
| `POST /conversations/:lineId/:addressKey/state` | `{ read?, starred?, archived?, pinned? }` (booleans), `until?` (ms, with `read: true`) | `read` (affects only your feed) |
| `POST /conversations/:lineId/:addressKey/spam` | `{ spam: true \| false, until?: MS }`: only messages up to `until` | `organize` (shared) |
| `POST /conversations/:lineId/:addressKey/trash` | `{ trashed: true \| false, until?: MS }`: the same | `organize` (shared) |
| `POST /spam` | `{ from, text }` → `{ spam }`: whether a text that just arrived is spam, by the decision model of Coco AI. Nothing is marked or kept; `false` also when nobody can tell | signed in |
| `POST /messages/action` | `{ ids: ["<deviceId>:<localId>"], action: "spam" \| "unspam" \| "trash" \| "restore" }` | `organize` (shared) |
| `PUT /drafts` | `{ line?, to, body }`. An empty `body` deletes the draft. | `read` on `line` |
| `DELETE /drafts/:draftId` | – | your own drafts |

`read: true` marks everything up to the newest message the server has as read; with `until`, only up to that time
(a notification's "Mark as read" uses the notified message's date, so a newer message stays unread). Marks never move
backwards with `read: true`. `read: false` makes the newest incoming message unread again.
Unread state is a per-user watermark (`readUntil`), Telegram-style. A conversation is unread when it has incoming
messages newer than your mark.

Deleting moves a conversation to Trash and deletes it from the phone's SMS store. The cloud keeps a copy, so
**restore** brings it back in every client except the phone's own SMS database. After 30 days in the trash it is deleted
there too, with its files.

### Send
```
POST /send   { "line": 3, "to": "+15551234567", "body": "Hi", "clientId": "<optional, your own unique id>", "attachments": ["<optional, picture ids>"] }
→ 202 { id, status: "pending", lineId, conversation, lineOnline }
```
The message is queued for the phone that owns `line`, and that phone is woken by push. Poll `GET /outbox/:id` →
`{ id, lineId, to, body, status: "pending"|"sending"|"sent"|"failed", error, createdAt, updatedAt }`. Once the phone
has sent it, it also appears in the conversation as a normal message.

- **Retries are safe with `clientId`:** sending again with the same `clientId` returns the first item
  (`200 {…, duplicate: true}`) instead of queueing the message twice.
- If a phone claims an item but never confirms it, the item is handed out again after 10 minutes (the phone skips ids
  it already sent), and is marked `failed` after 4 tries.
- `line` may be omitted when you can send on exactly one line, or when exactly one of your sendable lines already has
  a conversation with `to`.
- Sending marks the conversation read for you and clears your draft.
- A sender name (`Google`, `Team`) can't be answered, and sending to one fails on the phone. The apps and the web show no
  composer and no Reply there.
- Plain text, ≤ 5000 characters; the phone splits it into SMS parts. It goes out as an MMS when `to` is a group (numbers with
  commas between) or there are pictures.
- **Pictures**: `POST /attachments` with the file as the body (JPEG, PNG, GIF or WebP, ≤ 10 MB) → `201 { id, type, size }`; then up to
  5 of those ids as `attachments`, with or without a `body`. The phone makes them as small as its network wants. A picture that
  isn't sent within a day is deleted.

## 4. Administration

| Call | Who | Notes |
|---|---|---|
| `GET /keys` | anyone | your keys (the owner sees all) |
| `POST /keys` `{ name, userId? }` → `{ id, name, userId, key }` | anyone; `userId` other than yours: owner | `key` is shown once |
| `DELETE /keys/:id` | owner of the key, or the owner | revokes immediately |
| `GET /users` | owner | messenger users with Coco profile (`authUserId`, `mfa`, `disabled`), grants, keys and phones |
| `POST /users` `{ username, kind: "member"\|"agent", password?, grants?, feed?: "new"\|"all", keyName? }` → `{ id, authUserId, username, kind, password?, key }` | owner | creates the Coco account (app `messenger`) and the local user. Members created without a password get a generated one, returned once as `password`. Agents get a key (`key.key`). `409` if the name is taken in Coco Auth. |
| `POST /users` `{ authUserId, grants?, feed? }` | owner | adds an existing Coco account (e.g. someone who only had mail) to messenger |
| `PATCH /users/:id` `{ password?, disabled?, grants? }` | owner | `grants` replaces all grants (local). `password` and `disabled` are forwarded to Coco Auth and apply to **every** Coco app. Your own password: the Coco Auth console (it needs the current one). |
| `PATCH /lines/:id` `{ label?, removed? }` | owner | rename or hide a line |
| `GET /devices`, `DELETE /devices/:id` | owner (all), others (their own) | `push` = `"unified"`, `"socket"` or `"none"` (§5); `paired: false` = the phone has no session here (sign in on it again). Removing a phone also ends its Coco Auth session and hides its lines. Its messages stay. |

`grants: [{ line: 0 | <lineId>, read: true, send: false, organize: false }]`. Disabling a user (in Coco Auth: here or in
the console) revokes its keys and sessions in every app and stops pushes to its phones (so does a new
password, which ends the sessions but not the keys). Keys are Coco Auth keys:
`GET /keys` lists the ones of messenger users, `POST /keys` and `DELETE /keys/:id` create and revoke them in Coco Auth.

**Example: an agent that reads one SIM and can reply from it**
```
POST /users { "username": "support-bot", "kind": "agent",
              "grants": [{ "line": 3, "read": true, "send": true }] }
→ { "id": 7, "username": "support-bot", "kind": "agent", "key": { "key": "ck_…" } }
```

## 5. Push to phones

Paired phones are told at once about what happens elsewhere, with the shared data messages
([`docs/SHARED.md`](../SHARED.md) §5, a map of strings). How a message reaches a phone is the phone's choice, sent as
`push` when it registers or with `PUT /api/device/push`:

| `transport` | How it arrives | On the server |
|---|---|---|
| `"socket"` | the phone keeps its own WebSocket open to this server | always there |
| `"unified"` (`token` = the app's Web Push address, [`SHARED.md`](../SHARED.md) §5) | through Coco Cloud or another app that receives for all | always there |
| `"none"` | not at all, the phone checks now and then by itself | – |

`push: { transport, token? }`: `token` is required for `unified` and refused (`400`) for the others. `pushTransports` lists
what the server can deliver (`["socket", "unified"]`). An address belongs to one device: registering it on another one
(another user on the same phone) turns push off on the previous one. A new transport later is one more sender in
`packages/push` and one more transport in the app.

Pushes go only to devices whose user is enabled and may use messenger, whose Coco Auth session is live (asked before
every push) and that made a request in the last 30 days (Coco Auth's refresh-token idle lifetime). A phone whose session
turns out to have ended, or whose user was disabled or lost messenger, has its push turned off until it registers again.

The messages:
- `kind: "item", app: "sms"`: a new SMS arrived on *another* phone's line that this phone's user can read; show a
  notification. Only fresh messages trigger this (≤ 15 minutes old). Fields: `id` (`<deviceId>:<localId>`),
  `container` (line id), `containerName` (line name), `thread` (conversation id), `date`, `title` and `who` (the
  sender's address), `snippet` (the body, at most 1000 characters), `unread: "true"`, and `data`: JSON
  `{ lineId, addressKey, address, deviceId, localId, type }`.
- `kind: "sync", app: "sms"`: something changed elsewhere: pull `GET /changes` (your feed, a line's spam/trash) and
  claim this phone's outbox (`GET /api/device/outbox`: a message waits to be sent through one of its SIMs).

### Files of MMS

A phone uploads its messages with `attachments: [{ type, name }]`, then asks `GET /api/device/attachments` which files the server
wants (`{ wanted: [{ id, localId, n }] }`, newest first, 50 at a time) and brings each with `PUT /api/device/attachments/:id`, or says with `DELETE`
that it can't. The pictures of an outbox item are at `GET /api/device/attachments/:id`, for the phone that is to send it.

### The phone's own connection

`GET /api/device/push/socket`, a WebSocket upgrade with the phone's Bearer token (sent only when it opens: a connection
outlives its access token). Refused with `401` / `403` like every device call, `409 push_not_registered` when the phone's
transport isn't `socket` (register it first), `426` when it isn't an upgrade.

- Server → phone, a text frame per message: `{"id":"<opaque>","data":{…}}`, `data` being the map of §5 of SHARED.md.
- Phone → server: `{"ack":"<id>"}` once it has handled the message. What isn't acked is kept and sent again, in order and
  with the same ids, on the next connect: at most the newest 200 messages of the last 3 days, and only the newest
  unacked `kind: "sync"`. The phone may therefore see a message twice and drops ids it has handled.
- Phone → server `ping`, answered `pong` (to notice a dead connection; it costs the server nothing).
- Close `4000`: the same phone opened a newer connection. Close `4001`: this phone was signed out, removed or disabled, its
  user lost messenger, or it chose another transport; it stays away until it registers again. What was waiting is deleted.
  Signing out through messenger closes at once; what is changed in Coco Auth itself (a session ended, the app taken away)
  closes at the next push, which the phone doesn't get.
- Waiting messages belong to the sign-in they were sent to: a new sign-in on the same phone doesn't get the old one's. When
  a user loses read access to a line (`PATCH /users/:id`), that line's waiting messages are deleted.

## 6. Planned
- Webhooks / a live event stream for agents, instead of polling `/changes`.
- An agent-perspective `GET /conversations?view=inbox&unread=1` shortcut.

## Phone-only endpoints (`/api/device`, Coco Auth access token)

A device is **one phone installation of one user**, used through that phone's current Coco Auth sign-in session
(`app: "messenger"`). Only a real session's access token works here, sent as `Authorization: Bearer …` (not a cookie,
not a `ck_` key: `403 session_required`).

- `POST /register {installationId, name, push?}` → `{deviceId, user: {id, username, kind}, pushTransports}` (`user.id` is
  the local messenger user id).
  - `push`: how this phone gets its pushes (§5). Left out, it stays as it was (`none` for a new device).
  - `installationId` (required): the app's stable id for this phone (Android: `Settings.Secure.ANDROID_ID`), 16–128
    characters of `A-Z a-z 0-9 _ -`. Missing or malformed: `400`.
  - The device is found by (user, `installationId`). Registering again updates it (session, name, push, last
    seen) and returns the same `deviceId`, so **signing in again on the same phone keeps its device, lines and
    messages**. If the device belonged to another session before (the phone's previous sign-in), that session is
    ended in Coco Auth. Another user signing in on the same phone gets a device of their own.
  - A session belongs to one device: registering it under another `installationId` detaches it from the first one.
- The server finds the device from the token's session, so no device id or token is sent on later calls. Every other
  `/api/device/*` call from a session that never registered: `403 device_not_registered`.
- The same access token also works for `/api/v1/*`; there `GET /me` reports `client.kind: "device"`.
- When the session ends (signed out in Coco Auth, revoked in the console, password changed, user disabled) its tokens
  stop working at once (`401`), and so do its pushes (§5).
- **Signing out**: `DELETE /api/v1/devices/<deviceId>` (the phone's own device; this also ends its Coco Auth session),
  then Coco Auth `POST /v1/logout`.

`POST /register`, `GET /me`, `PUT /push {transport, token?}` →
`{ok, pushTransports}`, `GET /push/socket` (WebSocket, §5), `POST /lines {lines:[{subId, slot, number, carrier}]}`,
`POST /messages {messages:[{localId, subId, threadId, address, sender?, body, type, date, read}]}` (idempotent upsert, ≤ 500), `GET /outbox` (claims items for this phone's lines,
each with `subId`), `POST /outbox/:id {status: sent|failed, error?}`, `POST /crash {report}`.

**Settings** (`android/…/cloud/SavedSettings.kt` knows what they mean): `PUT /settings {settings: [{name, value?, at}]}` saves what was changed on this
phone (`value` missing or null: as usual again; `at`: when) and answers `{settings}` with everything the person set, on any phone. The latest `at` of a name
wins; the other phones get a `sync` push. `PUT`/`GET /backgrounds/:id` are their own pictures behind chats (a UUID the phone chose, JPEG, ≤ 1.4 MB), which a
setting names as `picture:<id>`; one that no setting names goes after a day.
