# Coco Calendar

A calendar in the manner of Google Calendar: month, week, day and agenda, events that repeat, several calendars. What is
its own: every date shows in **Gregorian and Shamsi**, an event can **ring like an alarm clock** until it is dismissed,
it holds **reminders** to tick off, and it brings together the Google and Outlook calendars of the accounts connected in Coco Mail and the birthdays of Coco
Birthday.

- Android: `android/apps/calendar` (`com.cocoparrot.calendar`). Web: `https://calendar.cocoparrot.com`. Worker:
  `workers/calendar` (`coco-calendar-api`, D1 `coco-calendar`). Sign-in is Coco Auth, app id `calendar`.
- **Our own calendars are the main ones**: they live here and are fully editable. **External** calendars are copies of
  Google and Outlook calendars, refreshed by polling: read only, apart from answering an invitation and setting your own
  alerts. The **Birthdays** calendar is read only and comes from Coco Birthday.
- The phone keeps everything itself and rings every alert, so it works without a connection and **without an account**
  (`docs/OPEN.md`). Only Google and Outlook calendars, birthdays, pills in the views and other devices need the server.

## Data

Everything is private to its Coco Auth user. Ids are UUIDs made by whoever creates the row.

### Calendar

```ts
{ id, name, color: "#d93025", kind: "own" | "external" | "birthdays" | "pills",
  visible: boolean,              // shown (and its alerts ring; birthdays ring anyway); a hidden calendar still syncs
  accountId?: number, accountEmail?: string, provider?: "google" | "microsoft", // external only
  error?: string | null,         // external only: why it could not be refreshed ("Connect the account again in Coco Mail")
  isDefault: boolean,            // where new events go; exactly one own calendar
  alerts: Alert[],               // for timed events that have none of their own
  allDayAlerts: Alert[],         // for all-day events that have none of their own
  position: number, updatedAt: number }
```

A user starts with one own calendar, "Calendar" (alerts: 10 minutes before, notification; all-day: 09:00 the same day,
notification). It can be renamed; the default calendar can't be deleted. Deleting an own calendar deletes its events.
Users can change `visible`, `color`, `name`, `alerts` and `allDayAlerts` of every kind; nothing else of external ones.
An external calendar starts with the alerts its provider has for it, and is visible if it is selected at the provider. A birthdays
calendar has none: each date comes with its own `alerts` from Coco Birthday, and the planned presents as its `notes`, which
its notification shows too.

The **Pills calendar** has the doses of Coco Pills from 31 days ago to 35 days ahead, as reminders: `doneAt` is when one was
taken or skipped, and "(skipped)" or "(missed)" is in its title. It only shows them and takes no alerts, its own or on a dose:
the Pills app tells the Calendar app on the phone what to ring ([`SHARED.md`](../SHARED.md) §12), also while it is hidden.

### Alert

```ts
{ before: number,                // minutes before the start; for all-day events before 00:00 of the first day in the
                                 // phone's zone, so 09:00 the same day is -540 and 18:00 the day before is 360
  style: "notification" | "nag" | "alarm",
  snoozeMin: number,             // 1–240, default 10
  nagEveryMin: number,           // 1–240, default 10 (nag and alarm)
  nagMax: number }               // 0–50, default 6: how many more times it rings
```

At most 10 per event. `before` is -1440…40320 (four weeks). The styles are the shared alarm engine's
([`docs/SHARED.md`](../SHARED.md) §11): `alarm` rings full screen until it is dismissed.

### Event

```ts
{ id, calendarId, uid,           // uid: iCalendar's UID, the same in every copy of the event
  kind: "event" | "reminder",    // chosen when it is made
  title, location: "", notes: "", url: "",
  allDay: boolean,
  start: string, end: string,    // allDay: "YYYY-MM-DD", end exclusive. Else local wall time "YYYY-MM-DDTHH:MM" in timeZone
  timeZone: string,              // IANA; ignored for all-day events
  color: string | null,          // null = the calendar's
  rrule: string | null,          // see Repeating
  exdates: string[],             // starts (same form as `start`) of occurrences that are gone
  seriesId: string | null,       // this row replaces one occurrence of that event…
  originalStart: string | null,  // …the one that started then (in the series' form and zone)
  alerts: Alert[] | null,        // null = the calendar's; [] = none
  status: "confirmed" | "tentative" | "cancelled",
  busy: boolean,
  organizer: { name, email } | null,
  attendees: { name, email, status: "accepted" | "tentative" | "declined" | "needs-action", self: boolean }[],
  response: "accepted" | "tentative" | "declined" | "needs-action" | null,  // the user's own answer, null without invitation
  sequence: number,
  link: string | null,           // external: the event's page at the provider
  person: { kind, label, calendar, month, day, year } | null,   // birthdays: whose date, for "turns 30"
  doneAt: number | null,         // when a reminder was done
  createdAt: number, updatedAt: number }
```

Limits: title 500, location 1000, notes 20 000 characters, 200 attendees. `end` is after `start` for all-day events and
not before it for timed ones. Attendees are shown, never invited: Coco Calendar sends no invitations.

### Reminder

"Turn off the stove", an event with `kind: "reminder"`: one moment (`end` is `start`, never all day), not busy, always
with alerts of its own (left out: `nag` at its time), only in our own calendars. It rings until it is **done**
(`doneAt`), at most a day; done on one device, it stops on the others. A repeating one is done one occurrence at a time: a
replacing row holds `doneAt`. Moving a done reminder, or making it repeat, makes it to be done again.

### Repeating

`rrule` is an RFC 5545 rule without the `RRULE:` prefix: `FREQ` (DAILY, WEEKLY, MONTHLY, YEARLY), `INTERVAL`, `COUNT` or
`UNTIL`, `BYDAY` (with ordinals), `BYMONTHDAY` (negative too), `BYMONTH`, `BYSETPOS`, `WKST`, and `RSCALE=PERSIAN`
(RFC 7529) for a rule counted in **Shamsi** months and years: "every year on 1 Farvardin", "every month on the 15th of the
Shamsi month". `SKIP` is `OMIT` (the RFC's default) or `BACKWARD` (29 February falls back to the 28th, 30 Esfand to
the 29th); the birthdays use `BACKWARD`. As RFC 7529 allows `SKIP` only next to `RSCALE`, a Gregorian rule with it is written
`RSCALE=GREGORIAN;…;SKIP=BACKWARD`; otherwise `RSCALE=GREGORIAN` is dropped. Other parts (`BYHOUR`, `BYWEEKNO`, `BYYEARDAY`, …) are unsupported: a file with
such a rule is imported as its first occurrence only, with a note saying so.

The rule works on local dates; each occurrence keeps the event's wall-clock time and length in its `timeZone` (a time
that daylight saving skips moves forward by the gap; one that comes twice is the first). `start` is always the first
occurrence and counts towards `COUNT`. The engine is `@coco/calendar` `recurrence.ts` and its Kotlin twin
`core:calendar` `Recurrence.kt`; `packages/calendar/fixtures/recurrence.json` is the contract both run.

Changing a repeating event (the server and the phones do the same):
- **This event**: a row with `seriesId` and `originalStart` (same `uid`). Deleting one occurrence adds it to `exdates`
  and deletes its replacing row, if any.
- **This and the following** and **All events** change the series by the difference between the occurrence **as it was
  shown** (its replacing row when there is one, else the series at that time) and as it is now. The phone compares field
  by field; for the API the sent fields count, and a sent `start`, `end`, `allDay` or `timeZone` equal to the shown one
  is unchanged. What did not change keeps the series' value.
  - The start's day, its clock time and the length are judged separately. Day changed: the series' day moves by as many
    days as this occurrence was moved. Clock time changed: the series takes the new one. What is unchanged stays the
    series' own (for the following ones, that of the occurrence's place in the series): a 10:00 series of which one
    time was moved to 15:00 is still at 10:00 after that one is dragged a day on. Length unchanged: the series' length;
    changed: the new one. An `end` alone changes only the length. Changing `allDay` changes all of these; a timed `UNTIL`
    becomes a date for all day.
  - When only the day moves (same rule, same clock time), `exdates` and the replacing rows' `originalStart` move by as
    many days, so what was deleted stays deleted. Not where the rule names weekdays of a month ("2nd Tuesday", "last
    Friday") or other days of the month than the start's, nor for one that no longer names an occurrence because the
    months it moved between differ in length: those go.
  - The replacing row the edit was made on stays, with the edit applied to it, when its `originalStart` still names an
    occurrence of the resulting series; else it goes. Other replacing rows and `exdates` go only when they no longer
    name one.
- **This and the following**: the old series ends (`UNTIL`) the occurrence before; the rest is a new event (new `uid`),
  and its replacing rows move to it. From the first occurrence on is all events.
- When the start moves to another day and the rule was not changed, the rule moves along: weekly days shift by as many
  days (and the week's first day, `WKST`, with them where weeks are skipped); a month, day of the month or "2nd Tuesday"
  (monthly, or yearly in one month) that named the old day names the new one.
- Deleting the event deletes its replacing rows.

External events are stored as single occurrences (the provider expands them) from 3 months back to 15 months ahead, with
`seriesId` = the provider's series and `rrule` null, so a row whose `seriesId` is in an external calendar is
not a replacement of anything here.

### Alerts of your own on external events

`EventAlerts = { key, alerts: Alert[] | null, updatedAt }`: replaces an external (or birthday) event's alerts, for the
whole series: `key` = `<calendarId>:<seriesId ?? id>`. `alerts: null` takes it back. A provider's refresh never touches it.

### What the month shows

The month says what kind of day it is, not everything that is on it: an event is there only when it has a **mark**, an icon
and perhaps a short name. `EventMark = { key, icon, label, updatedAt }` is what the person chose, for an event of any
calendar but Pills and for its whole series: `key` = `seriesId ?? id`. `label` (at most 40 characters) empty is the icon alone,
in a circle. `icon: "none"` takes the event out of the month; `null` leaves it to what the phone gives it by itself (`Mark.kt`):
people's dates, public holidays, and events whose title says meeting, call or interview. The icons are `MARK_ICONS` in
`model.ts`. A provider's refresh never touches a mark; the rest of a series that is split keeps it. The website's month
still shows every event.

### Which alerts an event has

A reminder that is done has none. Otherwise: `EventAlerts` for its key → the event's own `alerts` → its calendar's (`allDayAlerts` for all-day events). Nothing rings
for hidden calendars (birthdays do ring: hiding them is only about the views), cancelled events, or invitations answered `declined`.

### The same event twice

An invitation can be in a Google calendar and in ours, or in two connected accounts. Views and alerts show occurrences
with the same `uid` and the same start once, among visible calendars: ours first, then the calendar with the lowest
`position`.

## API (`/api/v1`, Bearer token, API key or the web's cookies)

All errors are `{ error }`.

| Call | |
|---|---|
| `GET /me` | `{ user, settings }` |
| `GET /settings`, `PUT /settings` | `{ timeZone, weekStart: "monday" \| "saturday" \| "sunday" }` |
| `POST /sync` | both ways, see below |
| `GET /calendars` | `{ calendars }` |
| `GET /events?from=YYYY-MM-DD&to=YYYY-MM-DD&q=` | occurrences in the range (at most 400 days), expanded and without doubles, for the web and agents: event + `{ occurrenceStart, startAt, endAt }` |
| `POST /calendars`, `PUT /calendars/:id`, `DELETE /calendars/:id` | a new own calendar `{ name, color, alerts?, allDayAlerts?, isDefault? }`, changed fields, deletion; the rules of "Calendar". Phones use `/sync` |
| `GET /events/:id/alerts`, `PUT /events/:id/alerts` | `{ alerts }` of your own on an external or birthday event (`null` = none); PUT on an own event is refused |
| `GET /events/:id`, `POST /events`, `PUT /events/:id`, `DELETE /events/:id` | own events. For a repeating one PUT and DELETE take `?scope=this\|following\|all&occurrence=<start>` |
| `POST /events/:id/respond` | `{ response }` on an external invitation: answered at the provider, for the series of a repeating one |
| `POST /ics/parse` | `{ ics }` (at most 1 MB) → `{ method, events: [Event-like, no id], notes: [string] }`; stores nothing |
| `POST /ics/import` | `{ ics, calendarId? }` → `{ created, updated, removed, eventIds, notes }` |
| `GET /events/:id/ics` | the event (its series) as an `.ics` file |
| `POST /refresh` | polls the external calendars and birthdays now, as far as one request can (the cron does the rest) → `{ calendars }` with their errors |
| `PUT /wake` | `{ at }`: when this phone's next alarm is due (epoch ms, `null` for none). Within a minute of that time the server sends it a `kind=sync` push, for a phone that dropped the alarm |
| `POST /devices`, `GET /devices`, `DELETE /devices/:id`, `PUT /push`, `GET /push/socket`, `POST /test-push` | as in Coco Pills |

### Sync

```
POST /sync
{ "cursor": 12, "calendars": [Calendar…], "events": [Event…], "alerts": [EventAlerts…], "marks": [EventMark…] }   // changed here; at most 500
→ 200 { "cursor": 15, "more": false, "settings": {…}, "calendars": […], "events": […], "alerts": […], "marks": […],
        "rejected": [{ "kind": "event", "id": "…", "error": "…" }] }
```

The rules of Coco Pills: the newest `updatedAt` wins (a tie goes to the newcomer), a deleted row is `{ id, deleted: true,
updatedAt }`, one revision per call stamps every row it wrote, `more` means call again. Rows a phone may not write (an
event of an external calendar, a new external calendar, the default calendar's deletion) don't fail the call: they are
listed in `rejected`, and the server's version of the row (or a tombstone) is in the answer. A valid row next to a bad
one is saved. For external, birthday and pills calendars only `visible`, `color`, `name`, `alerts` and `allDayAlerts` of a sent
row are read. When something changed, the user's other phones get a `kind=sync` push.

A sync also reads the birthdays and the pills again when that is over a minute ago. It leaves the external calendars to
the cron and to `POST /refresh`.

## Web app

`https://calendar.cocoparrot.com`: sign-in through Coco Auth (`src/web.tsx`), then plain JavaScript modules served from
`public/` that call `/api/v1` with the sign-in cookies. No framework and nothing from outside; the Content-Security-Policy
allows only the worker's own scripts and styles, so there is no inline script or style, and text from events only ever
becomes text nodes (links only for `http` and `https`). Responses are sent with `Referrer-Policy: same-origin`, as a
browser otherwise posts forms with `Origin: null` and the CSRF check refuses them.

The browser runs the same date code as the server: `npm run build:client` compiles `src/browser.ts` (a list of exports of
`@coco/calendar`) to `public/lib/calendar.js`, which is not in Git. Wrangler runs it before `dev` and `deploy`. The server
expands events (`GET /events`); times are shown in the zone of the user's settings. Alerts are not rung in the browser.

Keys: `t` today, `m` `w` `d` `a` the views, `n` new event, arrows previous and next, `/` search, `Escape` close.

## MCP (for assistants)

`workers/calendar/src/mcp.ts`, on the server shared with Birthday (`mcpServer` in `@coco/worker-kit`). Six tools: `list_events`,
`add_reminder`, `add_event`, `change_event`, `complete_reminder` and `delete_event`: everything the user can do with their
own events. The calendar does the arithmetic: times are on the user's clock, "in 2 hours" is `in_minutes`, and each answer
says when the phone `rings` and, in `warning`, what would keep it from ringing. The server's instructions say which style
suits what. The tools' `annotations` say which only read and which can lose something.

- **Coco Assistant**, over a service binding: entrypoint `McpService` of `coco-calendar-api`, `answer(userId, message)` with one
  JSON-RPC message. What may run without asking the user is the assistant's to decide.
- **Any other assistant**: `POST https://calendar.cocoparrot.com/mcp` with `Authorization: Bearer <Coco Auth API key>`.

What it writes reaches the phones with a push; the phone sets the alarm itself.

## A phone without an account

- **First start**: the phone makes the first calendar itself, as `ensureUser` does on the server. Every row waits to be sent.
- **First sign-in** (`SyncEngine`, `CalendarRepository.join`): first everything the server has is read and nothing is sent. Then
  the two default calendars become one, the server's, when they have the same name or one of them is empty; else the
  phone's stays as a further calendar. Moved events keep ringing as they did. Then all of it is sent. An account that is
  already in use keeps its own calendar and settings as they are.
- **Whose the data is** is kept with it (user id and Coco Auth server). Signed in to another account, nothing is synced until
  the person chose whether they are kept or removed.
- **Signing out** asks: keep the own calendars on this phone (they go to the next account as new) or remove everything.
  A session the server ended changes nothing.
- **Sync in Settings** sets up a server on the person's own Cloudflare account (Coco Auth and this worker are packed into the app,
  `docs/OPEN.md` §2) or signs in to one they have. Such a server has no Coco Mail, Birthday or Pills until those are set up
  too: the worker does without them, and then there are just no such calendars.
- **.ics files** are read, imported and written on the phone, with or without an account (`app.coco.calendar.ics`).

## Reminders from other apps on the phone

An app for quickly taking down reminders or tasks keeps none itself: it hands them to the Coco Calendar app on the same phone,
without internet. Calendar stores and rings them, and syncs when it can. The app depends on `core:reminders`:

```kotlin
when (val r = CalendarReminders(context).add(NewReminder("Turn off the stove", at = "2026-12-24T17:00", alerts = listOf(ReminderAlert(0, ReminderStyle.ALARM))))) {
  is ReminderResult.Saved -> r.id       // for setDone(id, done) and delete(id)
  is ReminderResult.Refused -> r.reason // to show: Calendar isn't installed, the rule can't be read…
}
```

`RemindersProvider` in Calendar answers, and only apps signed with the same key (`CocoApps.isOurs`). The alarm is set before
it answers. It can't read the calendar, and touches reminders only.

## Between the workers

Types: `@coco/calendar-sdk`. All over service bindings, never over the internet.

- **Mail → Calendar** (`MailAccounts` of `cocomail`): the user's addresses (`ownAddresses`: every account they may use,
  and each alias of their own domains; an import finds the user among the attendees with them), their Google and
  Microsoft accounts, and one authenticated call at a time to their calendar APIs. Mail holds the tokens and never hands them out; it only calls the two calendar
  API bases, and only for accounts the user may use in Mail.
- **Birthday → Calendar** (`BirthdayService` of `coco-birthday-api`): the dates, when to remind of them and what is planned.
- **Calendar → Birthday** (`CalendarService.birthdaysChanged`): told of a change, Calendar reads the dates at once and the phones sync.
- **Pills → Calendar** (`PillsService` of `coco-pills-api`): the doses of a time range.
- **Calendar → Pills** (`CalendarService.pillsChanged`): read the doses again, a pill or an answer changed.
- **Calendar → Mail** (`CalendarService` of `coco-calendar-api`): is this invitation in a calendar, put it there, answer it.

An invitation to **one time of a series** (a RECURRENCE-ID without its series) names it as
`occurrence = { originalStart, timeZone }` (a date for all-day, else local time in `timeZone`; `null` for a whole event);
starts are compared as moments, so the zones needn't match.

- `eventStatus` answers for that time. In an own calendar: the row that replaces it (SEQUENCE compared to that row); gone
  when it is in the series' `exdates`; else the series, `outdated` while the file is not older than it, as the change or
  cancellation isn't applied yet. In an external calendar: that instance, else the series without an answer.
- `importIcs` with only that time (no series in the file) takes it out of the series' `exdates`, so it shows again
  (`METHOD:CANCEL` keeps it out). The row gets the series' colour and alerts.
- `respondExternal` also answers our own copy: the replacing row, which is made when the calendar has only the series.
- `respondExternal` answers only that instance (Google `events.instances`, Microsoft the series' `instances`, or the id
  already read), never the series. No such instance: `handled: false`, and Mail replies by mail with the RECURRENCE-ID.
  Microsoft instances are looked for within 45 days of their original start.

`coco-calendar-api` and each of `cocomail`, `coco-birthday-api` and `coco-pills-api` bind each other; for the very first deploy see [`docs/DEPLOY.md`](../DEPLOY.md).

## External calendars

Each calendar is read once an hour: little happens in them, and `POST /refresh` asks at once. A cron (`*/5 * * * *`) takes
those that are due, longest first, a bounded number per run, so many accounts never exceed a worker's limits. Every known user's lists of calendars are read again once a day, one per run, and on
`POST /refresh`; a calendar or account that is gone at the provider or in Mail is removed here.

- **Google**: `events.list` with `singleEvents=true` over the window, then its `syncToken`; `410` starts over.
- **Microsoft**: `calendarView/delta` over the window with `Prefer: outlook.timezone="UTC"`, then its `deltaLink`.
- **Public holidays** (Google's `…#holiday@group.v.calendar.google.com`) are read once a day, always in full: Google forgets
  their `syncToken` within minutes. `POST /refresh` reads them too, after the other calendars.
- The window moves: a full read replaces the incremental one every 7 days.
- A row is only written (and given a new revision) when something in it changed.
- An account that must be connected again, or a provider that refuses, sets `error` on its calendars; their events stay.

## Invitations and .ics files in Coco Mail

A mail with a `text/calendar` part or an `.ics` attachment shows a card: what, when (both calendars), where, who. See
[`docs/mail/API.md`](../mail/API.md) "Calendar invitations". Answering goes through the Google or Outlook calendar that has the
event; otherwise Mail sends the organizer an iMIP `REPLY` from the account and the event goes into our own calendar.

An `.ics` file is untrusted input: parsing is bounded (1 MB, 2000 events), nothing in it is ever run or fetched, and
nothing is stored without a tap.
