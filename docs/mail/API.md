# Cocomail API

Base URL: `https://mail.cocoparrot.com`. JSON in, JSON out. Errors are `{"error": "message"}` with a normal HTTP status
(401 not signed in / bad key, 403 not allowed, 404, 413 too large, 429 rate limited, 5xx provider trouble).

Everything below is what the web app itself uses, so the Android app and agents get the same capabilities.

## 1. Authentication

Sign-in is **Coco Auth** (`https://auth.cocoparrot.com`, `docs/auth/API.md`): one Coco account (username, password,
optional TOTP) for mail, messenger and the apps to come. Mail has no passwords, session cookies, login throttling or
shared tokens of its own.

| Who | How | Can do |
|---|---|---|
| **Android app** (owner or member) | Coco Auth `POST /v1/login` `{username, password, app:"mail", client:{kind:"android", name}}` (TOTP: `POST /v1/login/mfa`), then `Authorization: Bearer <accessToken>` on every `/api/*` call and on `/ws`. Renew with `POST /v1/token` (access tokens last 10 minutes). Sign out: `PUT /api/device/push {"transport":"none"}` (§6b), then Coco Auth `POST /v1/logout`. | owner: everything; member: what their grant allows |
| **Web app** | `POST /auth/login` `{"username","password"}` (JSON, same origin) → `{ok:true, user}` and the HttpOnly cookies `coco_at`/`coco_rt`, or `{mfaRequired:true, mfaToken, methods}` → `POST /auth/login/mfa` `{mfaToken, code}`. `GET /auth/status` → `{loggedIn}`. `POST /auth/logout` ends the session. Errors: `{error, code}` with `code` = Coco Auth's (`invalid_credentials` 401, `app_not_allowed` 403, `mfa_enrollment_required` 403, `invalid_code`/`mfa_expired` 401, `rate_limited` 429 + `retryAfter`). | same as the app |
| **Agents** | `Authorization: Bearer ck_…` (a Coco Auth API key; created in **Settings → Agents & API keys** or the Coco Auth console; shown once) | what that agent's grant allows |

Access tokens are **bound to the app they were issued for**: a token from a messenger or console sign-in gets
`401 {"error":"unauthenticated"}` here. Missing/invalid/expired credentials: `401 {"error":"unauthenticated"}` with
`WWW-Authenticate: Bearer realm="coco"`; a Coco user without the `mail` app: `403 {"error":"app_not_allowed"}`.
Cookie-authenticated writes must be same-origin or JSON (`403 csrf_rejected`).

### People, agents and grants
Every Coco user other than the owner gets a **person** row in mail with a **grant**; a person signing in (member) and
an agent using a key (`GET /api/me` → `kind:"key"`) are limited the same way. A Coco user who may use mail but has
never been given a grant (e.g. someone the owner created in the Coco Auth console) gets an empty one on first request:
no permissions, no accounts, until the owner grants some. Members cannot open Settings, connect or remove accounts, or
manage keys/members. Disabling a person in mail disables their Coco account (every Coco app) and logs them out
everywhere at once.

Each grant has:
- **Permissions** (any combination)
  - `read` – list/read messages, attachments, accounts, tiers, sync, live `/ws` events
  - `seen` – mark messages seen/unseen
  - `organize` – star / archive / trash / move to a tier (`modify`, `tier`)
  - `send` – send mail
  - `connect` – connect new accounts (Google/Microsoft via ticket link, Proton, IMAP). Accounts a person/agent connects are added to their own account list automatically.
- **Accounts** – all, or a chosen list. Anything outside the list is invisible (lists skip it) or 403.
- **Perspective**
  - `agent` (default): the person/agent has its **own unread state**. A message is unread for it when it arrived after it was created and it hasn't marked it seen. It never changes the real mailbox's read state, and `UNREAD` in `modify` is redirected to this private state.
  - `human`: shares your real read state.
- Keys can be revoked at any time (takes effect immediately). Agents can never connect/remove accounts, change account tiers, send without `send`, or manage keys – those are owner-only.
- `GET /api/me` → `{ kind, name, scopes, accounts, perspective }` (`kind`: `owner`|`member`|`key`) tells a client what it may do. It needs no permission.

### Administration (owner only)
| Call | Notes |
|---|---|
| `GET /api/members` | people: `{id, authUserId, username, scopes, accounts, perspective, created_at, disabled}` (`username` comes from Coco Auth) |
| `POST /api/members` `{username, password?, scopes, accounts, perspective}` → `{id, authUserId, username, password?}` | creates the Coco account (app `mail`); without `password` one is generated and returned once |
| `POST /api/members` `{authUserId, scopes, …}` | gives an existing Coco member (e.g. a messenger user) mail access |
| `PATCH /api/members/:id` `{scopes?, accounts?, perspective?}` | edits a person's or agent's grant |
| `POST /api/members/:id/password` → `{password}` | sets a generated password in Coco Auth (their sessions end) |
| `DELETE /api/members/:id` | disables the Coco account (all apps); the grant stays for a re-enable in the console |
| `GET /api/keys` | Coco Auth keys of people/agents that have a grant in mail (and the owner's own) |
| `POST /api/keys` `{name, scopes, accounts, perspective}` → `{id, key, userId, personId, username}` | creates an agent user `mail-agent-<name>-<random>` (app `mail`) with this grant and a key (shown once) |
| `POST /api/keys` `{name, userId}` | another key for an existing Coco user (their grant applies) |
| `DELETE /api/keys/:id` | revokes the key in Coco Auth |

Live events (`/ws`) are only available to keys that cover **all** accounts (events carry account ids).

## 2. Concepts

- **Account**: one connected mailbox. `provider` is `google | microsoft | proton | imap`. `status` is `ok` or `needs_reconnect` (show a banner and send the user to reconnect). `tier` is one of `urgent | important | normal | updates | noise | disposable` (list comes from `/api/views`).
- **Tier**: the *address* decides how important its mail is. A message inherits its account's tier unless moved by hand (`POST …/tier`). Tiers apply to inbox mail only.
- **Message id**: an opaque string, unique per account. Always URL-encode it in paths. Always address a message as `(accountId, messageId)`.
- **Labels** (Gmail-style, same for every provider): `INBOX SENT DRAFT SPAM TRASH ARCHIVE STARRED UNREAD OTHER` (+ Gmail's own labels for Gmail accounts).
- **Threads**: `thread_id` groups a conversation (within an account).
- **Times**: `internal_date` is milliseconds since epoch.
- Mail arrives by push (Google, Microsoft) or by polling every 2 minutes (Proton, IMAP). `POST /api/accounts/:id/sync` forces a check (debounced to once per 20 s for polled providers).

## 3. Reading

### `GET /api/accounts` → `[{ id, email, watch_expiration, status, provider, tier }]`

### `GET /api/views` → `{ groups, tiers }` — the sidebar, defined by the server
The shared sidebar shape ([`docs/SHARED.md`](../SHARED.md) §6, built with `@coco/items`). Render it instead of hard-coding names (they may change):
```
groups: [ { id, name, views: [ { id, name, unread, tier? } ] } ]   // in display order; name may be ""; tier: true on tier views
tiers:  [ { id, name } ]                                    // for "move to…" menus and the account tier picker
```
Today: **(no title)** Inbox · Unread · Starred · All mail · Archive; **Importance** Urgent · Important · Normal · Updates · Noise · Disposable; **Mailbox** Sent · Drafts · Spam · Trash.
`view.id` is what you pass to `/api/inbox?view=`. `unread` is **per viewer**: for an agent key it counts what *that agent* hasn't seen; for a human login, the mailbox's real unread state. It is `null` for views with no count (Archive, Mailbox).

### `GET /api/inbox?view=VIEW&before=MS&limit=N` — one list across accounts
`VIEW` is one of
- `inbox` – every unread inbox message (caller's perspective)
- `unread` – every unread message in any folder but spam and trash (caller's perspective)
- `all` – everything except spam and trash
- `archive` – mail that is out of the inbox (Gmail: no Inbox label; Outlook/Proton: the Archive folder)
- a tier id from `/api/views` (`urgent important normal updates noise disposable`): inbox mail of that tier
- a folder label (UPPERCASE): `STARRED SENT DRAFT SPAM TRASH …`

`limit` ≤ 50 (default 30). Paginate with `before=<internal_date of the last item>`.
Response: `{ items: [{ account_id, account_email, id, thread_id, internal_date, subject, from_addr, to_addr, snippet, unread, tier, labels }], hasMore }`.
This reads Cocomail's local copy only – it never calls the provider.

### `GET /api/messages?account=ID&label=INBOX&before=MS&limit=N` — one account, one folder
Same item shape (without account fields); `limit` ≤ 30. When scrolling past what is stored (`before` given), the server fetches older mail from the provider first.

### `GET /api/messages/:account/:id` — full message
```
{ id, threadId, labels[], subject, from, to, cc, date, messageId,
  text, html,                       // html is already sanitised for display (see below)
  attachments: [{ filename, mimeType, size, attachmentId }],
  references,                       // for an answer: send it back as `references`
  reply: { to, all: {to, cc} | null },   // who an answer goes to
  unsubscribe, listUnsubscribe }    // set when it is from a mailing list
```
- **Answer to `reply.to`**, not to `from`: it follows Reply-To, and for a mail of your own it is whoever that went to. `reply.all` is everyone else as well without your own addresses, and null when there is nobody more.
- `html` has no scripts, no external CSS, and remote images are replaced with links to our own copies (`/img/<token>`, signed, valid 30 days, no cookie needed). Inline `cid:` images are inlined as data URIs. Render it in a sandboxed WebView/iframe without JavaScript. Links must open in the external browser.
- `labels` contains `UNREAD` according to the caller's perspective.
- Reading does **not** mark anything read; call `seen` or `modify`.

### `GET /api/messages/:account/:id/thread` → `{ items }`
The conversation of that message, itself included, oldest first, as list rows (spam and trash left out unless the message is there). Every mail keeps its own row in the lists; a client opens the one that was tapped and shows the others folded around it.

### `GET /api/contacts` → `{ items: [{ name, address }] }`
Whom this caller has written to and heard from, the likeliest first, for suggestions while an address is typed. Ask once and search it on the client.

### `POST /api/translate/document` — a whole mail in another language
`{ target, subject?, html? | text?, fresh? }` → `{ target, from, subject?, html? | text?, truncated }`. Send `subject` and `html` (or `text`) as the message detail gave them; layout, links, images and buttons come back unchanged, only the words are translated and escaped. Show the `html` in the same script-free, sandboxed frame as the original. `truncated: true`: a very long mail, only its start is translated. `POST /api/translate` `{ target, texts }` translates single texts (notifications). Answers are cached for all apps, `fresh: true` asks again; error `502 ai_unavailable`. For the owner and members who may read mail; API keys get 403. Limits and details: [`docs/ai/API.md`](../ai/API.md).

### `GET /api/messages/:account/:id/attachments/:attachmentId`
Raw bytes, `Content-Disposition: attachment`. Treat as untrusted.

### Native folders / labels / categories (the provider's own view)

The tiers and the six normalised labels are Cocomail's view. To browse an account the way its own web app does:

- `GET /api/accounts/:id/folders` → `{folders:[{id, name, kind, parentId?, label?, unread?, total?}]}`
  - `kind`: `system` (Inbox, Sent…), `category` (Gmail Primary/Social/Promotions/Updates/Forums), `label` (Gmail or Proton user labels), `folder` (Outlook / Proton / IMAP custom folders).
  - `name` is the full path for nested folders (`Work/Invoices`); `parentId` links to another entry.
  - `label` is set when the folder is one of ours (`INBOX SENT DRAFT SPAM TRASH STARRED ARCHIVE`) — you may use the fast local `/api/messages?label=` list for it instead.
  - Gmail: labels API. Outlook: `/me/mailFolders` tree (4 levels). Proton: system folders + user folders + user labels. IMAP: every mailbox the server lists.
- `GET /api/accounts/:id/folders/:folderId/messages?limit=30&cursor=` → `{items, next, hasMore}`, newest first. Fetched live from the provider (and stored), same item shape as every other list. Pass `next` back as `cursor`; it is opaque. `folderId` must be URL-encoded (Outlook ids contain `=`/`_`).

Both need `read` on that account. Folder counts (`unread`/`total`) are only provided where the provider returns them cheaply (Outlook).

## 4. Changing things

| Call | Body | Needs |
|---|---|---|
| `POST /api/messages/:account/:id/seen` | `{ "seen": true\|false }` | `seen` |
| `POST /api/messages/:account/:id/modify` | `{ "add": ["STARRED"], "remove": ["INBOX"] }` | `organize` |
| `POST /api/messages/:account/:id/unsubscribe` | – | `organize` |
| `POST /api/messages/:account/:id/tier` | `{ "tier": "important" }` or `{ "tier": null }` (back to the account's tier) | `organize` |
| `POST /api/send` | see below | `send` |
| `POST /api/accounts/:id/sync` | – | `read` |
| `POST /api/accounts/:id/tier` | `{ "tier": "normal" }` | owner |
| `DELETE /api/accounts/:id` | – | owner |

`modify` semantics (all providers): `remove:["UNREAD"]` marks read, `add:["STARRED"]` stars, `remove:["INBOX"]` archives, `add:["TRASH"]` trashes (`SPAM` likewise). Agent-perspective keys: `UNREAD` changes go to the key's private state; other labels still need `organize`.

It answers `{ ok, undo: { id, add, remove } | null }`. **Undo** is another `modify` with that `add` and `remove` on the message `undo.id`: a move can give a mail a new id (Outlook, IMAP). Null: this one can't be put back.

`unsubscribe` answers `{ ok, method, url?, disabledAlias }`. `one-click` and `mailto` are done; `manual` means the sender only has a page (`url`) for it, to open in the browser. At an own domain the address the mail came to is disabled too (`disabledAlias`).

### Drafts, the outbox and undo send
Everything a person writes is a draft on the server from the first words on, the same on every device. These are Coco's own drafts; they don't show in Gmail's or Outlook's Drafts folder. All of it needs `send`.

- `GET /api/drafts` → `{ items: [{ id, rev, state, sendAt, error, updatedAt, account, from, to, cc, bcc, subject, text, marks, quote, inReplyTo, references, threadId, files }] }`. `state`: `draft`, `queued` (goes out at `sendAt`), `sending`. `error`: why the last try wasn't sent; the draft is still there.
- `PUT /api/drafts/:uuid` with the content and the `rev` it is based on (0: new; the client makes the id) → `{ rev }`. `409 {code:"conflict"}`: it was changed elsewhere, sent or discarded. The client then keeps its version as another draft, with `copyOf` naming the old one so that its files come along; nothing written is thrown away.
- `files: [{ id, name, type, size, source? }]`. A new file is uploaded first, `PUT /api/drafts/:id/files/:fileId` (raw bytes), and then named in the draft. A forwarded one has `source: { account, message, attachment }` instead and is fetched when the mail goes. 25 MB in all.
- `marks` (absent when nothing is formatted): `[{ type, start, end }]` over `text`, in UTF-16 units. `type`: `bold`, `italic`, `underline`, `strike`, `large`; `link` with `href` (http, https, mailto, tel); `image` with `file` (one of `files`) and `width` in pixels, on a single U+FFFC character. Lists and quotes are plain text (`• `, `1. `, `> `). With marks the mail goes out as HTML beside the text, built by the server; clients never send HTML. Without, it is plain text.
- `quote` (absent without one): what is answered or forwarded, `{ kind: "reply" | "forward", name, head, text }`: who wrote it, the lines that introduce it, its words (a `> ` for each level that was quoted in it already). The clients show it folded; the server puts it under the text when the mail goes, with an HTML part.
- `GET /api/drafts/:id/files/:fileId` → the bytes, for the images in the text.
- `DELETE /api/drafts/:id` discards it.
- `POST /api/drafts/:id/send` → `{ state:"queued", sendAt }`: it goes out after 10 seconds, also when the client is gone. Asking again is harmless, so a client that got no answer asks again. `400`/`413` with `code:"refused"`: it can't be sent like this.
- `POST /api/drafts/:id/cancel` (undo send) → the draft, or `409` when it is too late.

A send that fails comes back as a draft with its `error`, and the phone is notified.

**Without a connection** the clients keep what is written on the device (Android: `DraftBox`, sent by `OutboxWorker` as soon as there is a connection; web: `drafts.js`, sent when the page is open and online again).

### Send at once (agents, quick answers in a notification)
```
POST /api/send
{ "account": 1, "to": "a@x.com, b@y.com", "cc": "", "bcc": "",
  "subject": "Hi", "text": "plain text body",
  "inReplyTo": "<message-id header of the mail you reply to>", "references": "the `references` of that mail", "threadId": "optional (Gmail)",
  "attachments": [{ "filename": "a.pdf", "mimeType": "application/pdf", "data": "<base64>" }] }
→ { id }
```
Plain text only. Attachments total ≤ ~25 MB (413 above). Reply = send to its `reply.to` and pass its `messageId` as `inReplyTo`, `references` and `threadId`.

## 5. Live updates (WebSocket)

`GET /ws` (WebSocket upgrade; the `coco_at` cookie or `Authorization: Bearer <access token | ck_ key>`). Server messages are JSON:
- `{ "type": "mailbox", "accountId": 3 }` – something changed in that account: refetch the list and `/api/views`. Every change is
  told, whoever made it and wherever: new mail, read, starred, moved, deleted, another importance, a delivery status. (`changed` and
  `deleted`, how many, come along when a sync found the change.)
- `{ "type": "drafts" }` – a draft was written, sent or discarded: refetch `/api/drafts`.
- `{ "type": "accounts" }` – accounts were added, removed or changed, or one needs connecting again: refetch `/api/accounts` too.

**Nothing polls.** The web page and the app while it is on screen refetch on an event (several within 80 ms are one refetch, and
one refetch runs at a time), when the socket opens, and when they are shown again. So whatever changes what a list, a count or an
account shows must call `announce` (`src/hub.ts`). An agent's own read marks are private and not told. Refetching is cheap
however much mail there is: unread counts are kept by triggers (`unread_counts`, migration 0024), and the inbox, unread and all-mail
lists are read from the top of an index (`test/live.test.ts` holds the number of rows down).

Send the text `ping` every ~30 s; the runtime answers `pong` without waking the server's object. No `pong` by the next ping: the
connection is dead, open another. Reconnect with backoff. A phone in the background doesn't use `/ws`; its pushes are §6b.

## 6. Connecting accounts (needs the `connect` permission; the owner always has it)

### Google and Microsoft (OAuth in a browser — never in a WebView)
Google and Microsoft refuse OAuth inside embedded WebViews, and a Custom Tab has none of the app's cookies. So the app asks the server for a one-time link:

1. `POST /api/connect/start` with the app's normal `Authorization: Bearer <access token>`
   ```
   { "provider": "google" | "microsoft", "lite": false, "hint": "someone@gmail.com" }
   → { "url": "https://mail.cocoparrot.com/auth/google/connect?ticket=…", "expiresInSec": 300 }
   ```
   `lite` (Microsoft only) asks for mail-only permissions (for school/work tenants that block broad consent). `hint` pre-fills the account chooser. The ticket is signed, **single-use**, valid 5 minutes, and carries the identity of whoever called. API keys cannot start this (use a signed-in session). When the account is finally connected the server checks again that this Coco user is still enabled, still has mail and still has `connect`.
2. Open `url` in a **Custom Tab** (or the system browser). No cookie is needed: the ticket replaces it, and the identity travels inside the signed OAuth `state`. The callbacks (`/auth/callback`, `/auth/microsoft/callback`) need no session either; the `oauth_state` cookie set in that same browser binds the round trip.
3. At the end the server redirects to a deep link — register an intent filter for the scheme `cocomail://connected`:
   - success: `cocomail://connected?status=ok&email=<urlencoded email>`
   - failure (provider error pages, cancelled consent, token problems, expired state…): `cocomail://connected?status=error&message=<urlencoded text>`
4. The server also sends `{"type":"accounts"}` on `/ws`. Refetch `/api/accounts` after the deep link.

A ticket opened a second time, or after 5 minutes, shows "This link expired or was already used" in the browser (no deep link — it can't know the app started it); just request a new one. The web app's own cookie-based `/auth/<provider>/connect` links redirect to `/` when done.

Reconnecting an account that needs attention is the same flow with `hint` set to its email.

### Proton and IMAP (plain JSON calls)
- Proton: `POST /api/proton/login` state machine → `{status:"ok"|"captcha"|"2fa"|"error"}` (CAPTCHA: open the returned `url` in a browser, then call again with `{id}`; 2FA: `{id, code}`).
- Other providers: `POST /api/imap/connect { email, password, host?, port?, security?, smtpHost?, smtpPort?, … }` → `{status:"ok"|"error", message?}`.

## 6b. Push notifications

A **device** is one Coco Auth session of the app: there is no installation id, and signing in again is a new device. The
`/api/device/*` calls take `Authorization: Bearer <accessToken>` of a signed-in phone only (no cookies, API keys or
agents). Same contract as messenger's (`docs/messenger/API.md` §5); transports and payload: [`docs/SHARED.md`](../SHARED.md) §5.

### Choosing how pushes arrive
```
PUT /api/device/push   { "transport": "fcm" | "socket" | "none", "token"?: "<FCM token, only with fcm>", "preview"?: true }
  → 200 { "ok": true, "pushTransports": ["socket", "fcm"] }
  → 409 { "error": "push_unsupported", "message", "pushTransports" }   this server can't deliver that way; nothing changes
  → 400 malformed
```
Call it after signing in, at every start and whenever FCM gives a new token. `fcm` is listed only on a server with a
Firebase key. `none` means the phone asks by itself (below); it is also how the phone lets go before signing out.
`preview:false` leaves the content (`title`, `who`, `snippet`) out of the payload (the notification then only carries ids).
One FCM token is one device: registering it from a new sign-in removes the old one. Choosing another transport ends the
previous one (the socket closes with `4001` and what waited in it is forgotten).

### The phone's own connection (`socket`)
`GET /api/device/push/socket` (WebSocket upgrade, else `426`; `409 push_not_registered` unless this session chose
`socket`). The server sends `{"id","data"}`, the phone answers `{"ack":"id"}` once it has handled it; `ping` → `pong`;
close `4000` = replaced by a newer connection, `4001` = no longer registered. What isn't acked is sent again at the next
connection (newest 200, at most 3 days). When the phone connects, waiting mail that has meanwhile been read, moved out of
the inbox, deleted or taken out of the user's grant is forgotten instead of sent.

### Checking by itself (`none`)
```
GET /api/device/new?since=<ms>   → { "now": <ms>, "items": [ <push payloads> ] }
```
Without `since`, `items` is empty: keep `now`. With it: inbox mail the server stored after `since` that the user may read
and hasn't read, as the same string maps a push carries (without content if this device set `preview:false`), oldest
first, at most 20. Pass the returned `now` next time: when there was more, it stops at the last one returned, so nothing
is skipped. As for pushes, only mail that reached the server within 15 minutes of its date counts.

### When the server sends
Once per device when a *new* inbox message arrives (stored within 15 minutes of its date, so an old mailbox syncing never
buzzes the phone), at most 5 per device for one batch of arrivals, and only if
- the user may read that account, **and**
- the message is **unread from their point of view** as things are at that moment (your real read state for the
  owner and "acts as me" logins; the login's own state for agent-perspective logins: new mail is unread for it if it
  arrived after the login was created and it hasn't marked it seen).

Before every push the server asks Coco Auth that the session is still live. A device whose session ended, or whose user
is disabled or gone, is removed (and its socket closed); disabling a person or resetting their password does that at
once. A user without the `mail` app gets nothing. A smaller grant or a removed account takes the waiting mail with it.
Devices that made no request for 30 days (Coco Auth's sign-in idle lifetime) are skipped. Tokens that FCM reports as
unregistered are removed. `GET /api/push/log` (owner) lists the last 100 registrations, sends, skips and drops.

**Payload**: the shared `kind=item` data message (no notification block, the app builds it), over FCM with Android
priority `high`. All values are strings:
```
kind: "item", app: "mail"
id: "<accountId>:<messageId>", container: "<accountId>", containerName: account email, thread: "<accountId>:<threadId>"
date (ms), unread: "true"
title (subject), who (sender as written), snippet      (only when preview=true)
data: JSON { account_id, account_email, id, thread_id, internal_date, tier }   (ids only, never content)
```
Open the message with `GET /api/messages/<account_id>/<id>`.

**Server setup for Google push (owner, once):** Firebase console → Project settings → Service accounts → "Generate new
private key", then `wrangler secret put FCM_SERVICE_ACCOUNT` and paste the whole JSON. The service account needs the
"Firebase Cloud Messaging API (V1)" enabled on the project. Without it phones use `socket` or `none`.

## 6c. Own domains and aliases

A domain you own (e.g. `mydomain.example`, mail delivered by Cloudflare Email Routing) is **one account** (`provider: "domain"`, `email` = the domain, tier Disposable by default). Every address on it is an **alias** inside that account — so a hundred throwaway addresses never become a hundred accounts. In lists, `to_addr` is the alias the mail was sent to.

| Call | Notes |
|---|---|
| `POST /api/domains` `{ domain, catchAll?, tier? }` | owner only. Creates the account. |
| `GET /api/accounts/:id/aliases` | `{ domain, catchAll, openPrefix, aliases:[{ address, enabled, tier, note, count, last_at, unread }] }` (`unread` is per viewer) |
| `POST /api/accounts/:id/aliases` `{ local, tier?, note? }` | create an alias on purpose (needs `organize`). Catch-all also creates them on first mail. |
| `PATCH /api/accounts/:id/aliases/:address` `{ enabled?, tier?, note? }` | `enabled:false` → senders get an SMTP rejection and nothing is stored. `tier:null` = the domain's tier. A tier change re-files that alias's mail unless you moved a message by hand. |

`GET /api/messages/:account/:id` on a domain account also returns `alias: { address, enabled, tier, count }` — the address the mail was delivered to (the SMTP recipient, which can differ from the `To:` header) — so a message screen can offer "disable this address" (`PATCH …/aliases/:address {enabled:false}`).

**Made-up addresses:** with `catchAll`, any address on the domain is accepted and becomes an alias on its first mail. Without it only the existing aliases are, plus those that start with the account's `open_prefix` (a column with no API; set it once: `npx wrangler d1 execute cocomail --remote --command "UPDATE accounts SET open_prefix='jh-' WHERE provider='domain' AND email='<domain>'"`): the prefix and then `[a-z0-9]+(-[a-z0-9]+)*`, at most 40 characters before the @. The owner's domain has `jh-`: Coco Jobs gives every resume and application an address of its own (`jh-desk@…`) without calling Mail. Everything else is refused (550). Cloudflare's catch-all rule for the domain has to send to this worker.

Messages, labels (`INBOX STARRED ARCHIVE SPAM TRASH`), read state, attachments and `/folders` work like any other account. **Spam:** Cloudflare (the receiving MX) rejects mail failing the sender's DMARC policy and writes `Authentication-Results` + `X-CF-SpamH-Score`; we read those and file mail with `dmarc=fail` or a score ≥ 5 under Spam. No content scoring.

**Sending / replying from an alias:** `POST /api/send` with `{ account: <domain account>, from: "amazon@mydomain.example", to, subject, text, inReplyTo? }`. `from` must be an address on that domain (it becomes an alias if it wasn't one). A reply from the web app is sent from the alias the mail arrived at (`alias.address` in the message detail). Sent mail is stored under `SENT`. Sending uses Cloudflare Email Service (domain onboarded for sending).

**Unsubscribe:** message detail has `unsubscribe: { https?, mailto?, oneClick } | null` (from `List-Unsubscribe`; available for Gmail, IMAP and domain accounts — not yet Outlook/Proton). `POST /api/messages/:account/:id/unsubscribe` `{ disableAlias?: true }` performs it: RFC 8058 one-click POST if supported, else sends the `mailto:` (needs `send`), else returns `{ ok:false, method:"manual", url }` for the user to open. On a domain alias the alias is then disabled (pass `disableAlias:false` to keep it). Response `{ ok, method, disabledAlias }`.

**Storage warning:** `GET /api/notices` (owner) → `[{ id:"storage", level:"warn", message, bytes, limit }]` once stored mail + cached images pass 3 GB (`STORAGE_WARN_BYTES`). The owner's phones (`fcm` or `socket`) also get one push `kind:"notice", app:"mail", notice:"storage", message` when the limit is first crossed.

## 7. Limits and behaviour worth knowing

- List endpoints never hit the provider except the "scroll past the stored mail" backfill and `sync`.
- Message bodies are fetched from the provider on open (≈0.8–1.5 s); opened messages can be cached by the client.
- `html` is safe to display; `text` is always available as fallback.
- The server never deletes mail permanently: "Trash" moves to the provider's trash.

## 8. Not built yet (plan for it)

- Per-key action log; per-key rate limits.
- Sending HTML mail; Proton snippets.

## Delivery status (domain accounts, sent mail)
List rows of mail sent from a domain account carry `delivery` (`sent`|`delivered`|`deferred`|`bounced`|`failed`|`rejected`|`complained`, else null). Message detail carries `delivery:{status,recipients:[{to,status,detail,ts}]}` or null. Suggested UI: ✓ grey=sent, ✓✓ green=delivered, amber=deferred, red=bounced/failed; details behind an ⓘ button. No "read" state (no open tracking). Source: Cloudflare Email Sending events via Queue `cocomail-email-events`.

## Search (for client developers)
`GET /api/search` is the shared search contract ([`docs/SHARED.md`](../SHARED.md) §3, served by `@coco/items`):
```
GET /api/search?q=<raw query>&tier=index|upstream&cursor=<opaque>&limit=<1..100, default 30>&container=<account id>&tz=<IANA>
→ { q, tier, items: [CocoItem], next: <cursor> | null }
```
- **Query syntax** (shared, §2): words and `"exact phrases"`, `from:x`, `to:x`, `in:x` (a substring of the account's email), `with:x` (from or to x), `is:unread`, `is:sent`, `is:received`, `after:YYYY-MM-DD`, `before:YYYY-MM-DD` (not including that day; days in `tz`, default UTC), plus mail's own `tier:urgent` and `account:x` (same as `in:`). Text is folded like everywhere in Coco: case, accents, Persian/Arabic letter variants (`ي`/`ى`/`ی`, `ك`/`ک`, …), harakat, zero-width characters and Persian/Arabic digits don't matter. Filters alone are a valid query, and so is `container` alone (that account, newest first). There is no `has:attachment` (attachments aren't known without fetching the message). Spam and trash are never returned.
- **`tier=index`** (while typing): the FTS index over everything synced (subject, sender, recipients, snippet; not bodies), each word a prefix match, plus a decrypt-scan of Proton's newest encrypted rows. Newest first; pass `next` as `cursor` for the following page: pages never overlap, even when messages share a timestamp.
- **`tier=upstream`** (when the user submits): every account the caller may read whose provider has a search (Gmail, Outlook, IMAP; not Proton or own domains, which the index covers fully) is asked in parallel with the words as typed and the filters in its own syntax (Gmail `q`, Graph `$search`/`$filter`, IMAP `SEARCH`; `src/providerquery.ts`), up to `limit` hits per account; an account that fails or takes over 10 s is left out. Newest first, no cursor, `next: null`. Hits are stored in D1, so they show up in `tier=index` from then on. It costs provider API calls: don't run it on every keystroke.
- **Items:** `app: "mail"`, `id: "<account_id>:<id>"`, `container: "<account_id>"`, `containerName`: the account email, `thread: "<account_id>:<thread_id>"`, `date`, `title` (subject), `who` (sender as written), `snippet`, `unread` (per viewer), `fromMe` (SENT or DRAFT label). `data` is the whole message row: `account_id, account_email, id, thread_id, internal_date, subject, from_addr, to_addr, snippet, delivery, unread (0/1), tier, labels` (an array). Open a hit with `GET /api/messages/:account_id/:id` as usual.

**Agentic search:** `POST /api/search/agent` `{ q, tz?, people?, container? }` → NDJSON progress, the results as they are found and one final result: an LLM
searches with the adapter above (index and providers), knows recent senders by name and reads a found mail's text when
it needs to ([`docs/ai/API.md`](../ai/API.md), "Agentic search"). A member's search covers only their accounts; who may use
it is as for translate.

Initial load: every account gets its newest ~1000 inbox messages (metadata only) in the background via cron after connecting; older mail is found by `tier=upstream`.

## Calendar invitations

A message with a `text/calendar` part or an `.ics` attachment (`text/calendar`, `application/ics`, or a name ending in
`.ics`) carries `invite` in `GET /api/messages/:account/:id`, else `invite: null`:
```
invite: {
  method: "REQUEST" | "CANCEL" | "REPLY" | "PUBLISH" | …,          // PUBLISH for a plain .ics file
  attachmentId: string | null,                                     // the .ics as an attachment, when it is one
  events: [{ uid, sequence, title, location, notes, url, allDay, start, end, timeZone, rrule, repeats: bool,
             repeatText: string|null,                              // the rule in words, "Every week on Thu"; null when it can't be read
             organizer: {name,email}|null, attendees: [{name,email,status,self}],   // the forms of docs/calendar/API.md "Event"
             startAt, endAt,                                       // epoch ms; for all-day events midnight UTC of the date
             me: {email}|null,                                     // the attendee that is this account (or its alias)
             calendar: {id,name,external}|null, eventId: string|null, response: "accepted"|"tentative"|"declined"|null,
             outdated: bool }],                                    // where it is in Coco Calendar (EventStatus)
  notes: [string],                                                 // what could not be read
  canRespond: bool,                                                // REQUEST about one event, with an organizer and `me`
  more: number }                                                   // events beyond the first 20 (importing takes them all)
```
Reading never stores anything. If the calendar worker doesn't answer, the card still shows and `calendar` is null.

| Call | Body | Needs |
|---|---|---|
| `POST /api/messages/:account/:id/invite/respond` | `{ "response": "accepted" \| "tentative" \| "declined" }` | `send` |
| `POST /api/messages/:account/:id/invite/import` | – | `organize` |

- **respond**: first through the Google or Outlook calendar of this account that has the event (the provider tells the
  organizer). When none has it, Mail sends the organizer an iMIP `METHOD:REPLY` from this account (from the alias, for an own
  domain) and the event goes into Coco Calendar's own calendar with that answer; "declined" isn't added. Answers with the
  message's new `invite`. An invitation to one time of a series (RECURRENCE-ID without the series) is answered for
  that time only, at the provider or by mail; `calendar`, `eventId`, `response` and `outdated` are about that time too.
- **import**: puts the events into Coco Calendar's own calendar, updates them there (a newer version), or removes them
  (`CANCEL`). Answers with the message's new `invite`.
- An API key or person without access to the calendar app gets no `calendar` and can't import.

Reading calendars and the user's addresses for Coco Calendar goes over the `MailAccounts` RPC entrypoint (docs/calendar/API.md "Between the workers").
