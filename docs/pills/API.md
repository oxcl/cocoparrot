# Coco Pills

Reminds you when to take your pills, keeps count of the stock and tells you when to buy more. **Coco Calendar** on the
same phone rings the reminders ([`docs/SHARED.md`](../SHARED.md) §12), also with no internet; Pills knows the pills, what is due and what became of it. The app
works without an account; with one, everything is synced through the server so the web app and every phone see the same
pills, doses and stock.

- Android: `android/apps/pills` (`com.cocoparrot.pills`). Web: `https://pills.cocoparrot.com`. Worker: `workers/pills`
  (`coco-pills-api`, D1 `coco-pills`). Sign-in is Coco Auth, app id `pills`.
- One person's pills only (no profiles for family or pets).
- Timestamps are epoch milliseconds, dates are `YYYY-MM-DD`, clock times are `HH:MM`. Ids are UUIDs made by the client.

## Concepts

### Pill

| Field | Meaning |
|---|---|
| `name`, `strength` | "Vitamin D", "1000 IU" (strength may be empty) |
| `form` | `tablet`, `capsule`, `liquid`, `drops`, `sachet`, `injection`, `other` (picks the icon) |
| `doseAmount`, `doseUnit` | one dose: `1`/`tablet`, `0.5`/`tablet`, `2.5`/`ml`. The amount is positive and may be fractional |
| `color` | `#rrggbb` |
| `icon` | one emoji shown on the colour (default 💊) |
| `notes` | shown on the reminder ("with food"); line breaks are stored as `\n` |
| `schedule` | when, see below |
| `startAt` | no dose is due before this. Set when the pill is created and again whenever the schedule changes |
| `reminder` | `alarm` (loud, rings until answered), `nag` (notification that repeats) or `single` (one notification) |
| `nightAlarm` | `true`: at night (22:00–07:00 on the phone) a `nag` or `single` reminder rings as an `alarm` (default false) |
| `snoozeMin` | length of a snooze (default 10) |
| `nagEveryMin`, `nagMax` | for `nag`: repeat every N minutes, at most N more times (defaults 10 and 6) |
| `missedAfterMin` | a dose nobody answered becomes **missed** after this long, or when the next dose is due if that comes first (default 120) |
| `restockThreshold` | a number: an **ongoing** pill (a supplement); you are told to buy more when the stock falls to this. `null`: a **temporary** pill (a cold remedy) that is archived by itself when its stock runs out |
| `archivedAt` | set when the pill is archived (by hand, or because a temporary pill ran out); null while active. No dose is due after it |

There is no "course" concept. A temporary pill has a stock like any other; running out is its end.

### Schedule

```jsonc
// every N days / weeks / months at fixed clock times. Daily is every 1 day, vitamin D monthly is every 1 month.
{ "type": "calendar", "every": 1, "unit": "day" | "week" | "month", "times": ["08:00", "20:00"], "start": "2026-12-20" }
// every N minutes. from "taken": the next dose is due N minutes after the last one was taken (a cold: every 8 h from
// the real intake). from "clock": a fixed grid, first + k × N.
{ "type": "interval", "everyMinutes": 480, "from": "taken" | "clock", "first": 1766217600000 }
```

Calendar times are local wall-clock time in the zone of the device that works them out (08:00 means 08:00 wherever you
are). The cycle of "every N days/weeks/months" counts from `start`; a month keeps the day of `start`, shortened to the
last day of short months. Interval doses are absolute instants.

### Dose (a record of one answered or missed due time)

A dose is identified by `pillId` and `dueAt` (the instant it was due). Its `status` is `taken`, `skipped` or `missed`;
`at` is when that happened; `amount` is how much was taken (the pill's `doseAmount` at that moment).

A dose that is due but has no record is **pending**; there is no record of future doses, they are computed from the
schedule. A dose nobody answered is **missed** after its window (see `missedAfterMin`): every device writes the
`missed` record itself when it notices (the same id, so it can't be duplicated). Taken and skipped are explicit and
beat missed, so a missed dose can still be marked taken late.

### Stock

The stock of a pill is a ledger, so two devices adding stock offline can't overwrite each other:

`stock = Σ stock entries (delta) − Σ taken doses (amount)`

A stock entry is `{ id, pillId, kind: "start" | "refill" | "adjust", delta, at, note }`. A new pill starts with a
`start` entry; "I bought 30" is a `refill`; "I counted and there are 12" is an `adjust` with the difference. Stock is
never decreased by time passing, only by tapping Taken. The stock shown is never below 0.

A temporary pill (`restockThreshold` null) is archived when a taken dose brings its stock to 0 or less.

**Low stock**: an ongoing pill whose stock is at or below `restockThreshold` shows a notice in the app and sends a
notification, repeated once a day until the stock goes above the threshold.

## Reminders on the phone

Pills has no alarms of its own: it needs Coco Calendar on the phone, and says so on every tab when it is missing, doesn't
answer, or the phone doesn't allow it what alarms need.

- Pills works out when each dose is due (the same logic as the server's, they share `workers/pills/fixtures/schedule.json` as
  their test cases) and hands Calendar the doses of the next 30 days, at most 500 a pill, whenever something changed, at
  every start and every few hours. For a schedule that counts from the last dose these are the doses there are when nobody
  answers; Calendar moves them itself when one is taken late, until Pills sends the new list.
- `alarm`: a full-screen alarm with sound and vibration (through silent mode, like a clock alarm) with **Taken**, **Snooze**
  and **Skip**; it rings until you answer. `nag`: a notification with the same buttons, posted again every `nagEveryMin` minutes, at
  most `nagMax` more times. `single`: one notification (the engine's style `notification`).
- A tap in Calendar is written down there with its time and told to Pills, now or when Pills next runs, so nothing is lost when
  the phone keeps Pills asleep. Answering in Pills, on another phone or on the web takes the dose off Calendar's list.
- A dose goes missed after its window. The notification disappears and the dose is in the history as missed.
- Low stock is a reminder like the others, once a day until there is more.

The doses also show in Coco Calendar, in its read-only **Pills** calendar (31 days back, 62 ahead): the calendar worker reads them
from this one over RPC (`PillsService.doses`, `@coco/calendar-sdk`) and is told of every change (`pillsChanged`).

## With and without an account

The rules for every app are in [`docs/OPEN.md`](../OPEN.md) §1. In Pills:

- The phone's database may be the only copy: a new version of it always comes with its upgrade (`LocalDb.UPGRADES`).
- It knows its **owner**: the user *and* their Coco Auth (`accountKey`), as the first user of every server is number 1. No owner
  means it belongs to this phone only. An ended session changes nothing; what is done meanwhile goes up after signing in again.
- **The first sync of an account on a phone** takes everything from the server first, then adds what is here. Ids are unique, so
  what both have is settled by the rules of every sync.
- **A pill entered on two phones** (the same name, strength, dose and times, active on both) becomes one, as two would ring for one
  dose. The server's stays with its stock, and the doses answered on this phone move to it. One counted from the last dose is never joined: both
  stay, and the person archives one.
- **Signing out** asks: keep the pills on this phone (they have no owner then) or remove them. When another account signs in, the
  same question comes before anything is synced; Cancel signs out again.
- **Sync in Settings** sets up a server on the person's own Cloudflare account (Coco Auth and this worker are packed into the app,
  `docs/OPEN.md` §2) or signs in to one they have. Signing out only makes the app forget its access; the server stays.
- The first start (`PillsOnboarding`) asks for no permission and for how the server reaches the phone only once somebody is signed in:
  the reminders need neither.

## API

Base `https://pills.cocoparrot.com/api/v1`. Auth: Coco Auth bearer token (phones, agents) or the browser's cookies.

`GET /me` → `{ user, settings }`. `GET /settings`, `PUT /settings { timeZone }`: the zone the web app works in (a phone
sends its own when it registers).

### Sync

The phone keeps its own copy and syncs both ways with one call.

```
POST /sync
{ "cursor": 12,                       // the `cursor` of the last answer (0 the first time)
  "pills": [Pill…], "doses": [Dose…], "stock": [StockEntry…] }   // what changed on this device; at most 500 in all
→ 200 { "cursor": 15, "more": false, "pills": […], "doses": […], "stock": […] }   // what changed elsewhere since `cursor`
```

- A pill is `{ id, name, …, updatedAt, deleted? }`. The newest `updatedAt` wins (a tie goes to the newer arrival). A
  deleted pill is `{ id, deleted: true, updatedAt }`; the server drops its doses and stock entries, and so does every
  device that receives it.
- A dose is `{ pillId, dueAt, status, at, amount, updatedAt }`. `taken` and `skipped` beat `missed`; otherwise the
  newest `updatedAt` wins.
- A stock entry is immutable apart from `deleted: true` (a mistaken refill can be removed).
- `more: true`: the answer was cut at 2000 rows, call again with the new `cursor` (and nothing to send) until false.
- Every change is stamped with a per-user revision; `cursor` is the highest revision handed out. Rows that came from
  this very call are returned too.
- When something changed, the server sends the user's other phones a `kind=sync` push.

### Read

`GET /pills` → `{ pills: [Pill + { stock, status: "active"|"archived", next: <dueAt> | null }] }` (for agents and the
web; the phones use `/sync`).

### Phones

Phones are told that something changed through [`@coco/push`](../../packages/push): the transports (`fcm`, `socket`,
`none`), the socket's protocol and the payload are [`docs/SHARED.md`](../SHARED.md) §5. The phone endpoints take a
signed-in phone's access token as `Authorization: Bearer` (no cookies, no API key).

- `POST /devices { installationId, name, timeZone?, push? }` → `{ deviceId, pushTransports }`. `push` is
  `{ transport, token? }`; left out, it stays as it is (a new phone starts with `none`). A new session on the same
  installation takes the phone over, and what was held for the old one ends.
- `PUT /push { transport, token? }` → `{ ok, pushTransports }`: the registered phone of this session changes its
  transport (403 when it isn't registered).
- A transport this server can't do is `409 { error: "push_unsupported", pushTransports }` on either, and nothing changes.
- `GET /push/socket` (WebSocket): the socket of the phone registered with this session. 403 without one, 409
  `push_not_registered` when its transport isn't `socket`, 426 without an upgrade.
- `GET /devices` → `{ devices: [{ id, name, lastSeenAt, push }] }` (`push` is the transport). `DELETE /devices/:id`
  also closes the phone's socket. These two also work for the web app and agents.
- `POST /test-push` → `{ devices, delivered, waiting }`: a test notice to all of the person's phones. `devices` could
  have received it, `delivered` were handed it (accepted by FCM, or written to an open socket), `waiting` aren't
  connected and get it when they are.
- A phone whose Coco Auth session has ended gets the `signed-out` notice once, then its transport is `none`.

## Web app

Plain server-rendered pages. **Today**: the doses due now and later today with Taken / Skip, and low-stock notices.
**Pills**: add, edit, archive, delete, add stock. **History**: what was taken, skipped and missed. **Settings**: time
zone, phones, test notification. Built on [`@coco/web-ui`](../../packages/web-ui). The web has no alarms (Coco Calendar rings on the phone) and works in the zone of the settings.
