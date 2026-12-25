# Coco Birthday

Remembers the dates of the people you care about (birthdays, anniversaries, the day someone passed away, a few other dates).
**Coco Calendar** on the phone reminds of them: Birthday knows whom, when and what is planned for them, and sends nothing itself.

- Android: `android/apps/birthday` (`com.cocoparrot.birthday`). Web: `https://birthday.cocoparrot.com`. Worker:
  `workers/birthday` (`coco-birthday-api`, D1 `coco-birthday`). Sign-in is Coco Auth, app id `birthday`. Anyone can run
  their own: [`docs/DEPLOY.md`](../DEPLOY.md), "Your own server".
- Not a calendar: a person has dates, a date is a month and a day (the year is optional and only used for "turns 30"). Dates can be Gregorian or
  Shamsi (see Calendars).

## What gets reminded

- **Everyone**: on the day itself.
- **Starred people**: also N days ahead. N is one setting for all of them, `daysBefore` (default 3, at most 28; 0 means
  only on the day). Starred or not is the only difference between people.
- At each of the user's `notifyHours` (1–5 hours, default 09:00) on the phone's clock: every hour reminds again. 28 days and
  5 hours are what an event of Coco Calendar can have.
- 29 February is celebrated on 28 February in years without one; 30 Esfand on 29 Esfand.
- Every date is an event of Calendar's **Birthdays** calendar with these times as its alerts, and a notification of its own:
  "Ali · turns 30", "In 3 days · 14 July · 23 Tir · Planned present: a scarf" (presents with birthdays and anniversaries only).
  Snoozing, and other alerts for one date, are Calendar's. It rings without internet, also while that calendar is hidden.
- So the phone needs Coco Calendar, signed in with the same account; the app looks each time it is opened and says so when not.
- `timeZone` only says what "today" is; the app sets it to the phone's at every start.

## Data

A **person**: `name`, `starred`, `contactKey` (Android's contact lookup key, null for
someone who isn't a phone contact), `notes`, `presents` (what the user plans to give them: at most 20 texts of 1–200
characters), and `events` (at least one). An **event**: `kind` (`birthday`,
`anniversary`, `death`: the day they passed away, `other`), `label` (required for `other`, empty otherwise), `calendar` (`gregorian`, the default, or `jalali`), `month`, `day`,
`year` (null if unknown). Month, day and year are numbers **of that calendar**: a Shamsi birthday on 23 Tir comes round
on 23 Tir every year (a different Gregorian day each year), with Shamsi years 1–3000. The server adds `next` (the
Gregorian date it next falls on), `nextDate` (the same date in the event's own calendar), `daysAway` and `turning`
(years in the event's calendar; null for the birthday of someone who also has a `death`).

## Calendars

The calendar maths is the shared `@coco/calendar` / `core:calendar` (docs/SHARED.md §7). Both are always
shown: a date in the calendar it is kept in, the other beside it. There is no preferred-calendar setting; each date picks
its own. On the phone, "Save birthday to the contact" writes a Gregorian date: a Shamsi birthday is
converted when it has a year, and has no such button when it has none.

Everything is private to its Coco Auth user.

## API (`/api/v1`, Bearer token, API key or the web's cookies)

All errors are `{ error }`.

| Call | |
|---|---|
| `GET /me` | `{ user, settings }` |
| `GET /settings`, `PUT /settings` | `{ timeZone, notifyHours, daysBefore }`; PUT takes any of them |
| `GET /people` | `{ today, people: [person] }` by name; each event also has `next` (date), `daysAway`, `turning`, the soonest first |
| `POST /people` | a person → `201` person. `409` if `contactKey` is already added |
| `GET /people/:id`, `PUT /people/:id`, `DELETE /people/:id` | PUT replaces the person and all their events |
| `POST /people/import` | `{ people: [person…] }`, at most 100; people whose `contactKey` exists are skipped → `{ created, skipped }` |

## For Coco Calendar (service binding)

The entrypoint `BirthdayService` gives the calendar worker `dates(userId)`: every date of the user's people, each with the
person's id and name, in its own calendar, the presents planned for it and when to remind of it (`BirthdayDate` in
`@coco/calendar-sdk`). Empty for a user who is disabled or doesn't have the birthday app. Read only, never over the internet.

After every change to people or settings Birthday calls `birthdaysChanged(userId)` of Calendar's `CalendarService`, which reads
the dates again and has the phones sync. A change is saved whether or not that works: Calendar also reads them when a phone syncs.

## MCP (for assistants)

Four tools: `list_people` (by name, by how many days ahead), `add_person`, `add_to_person` (more presents, dates or a note for
someone who is there; never loses anything) and `update_person` (what is left out stays; the lists of dates and presents are
replaced whole). Nobody can be deleted with it. The tools' `annotations` say which one only
reads and which can lose something. There are no sessions and no streams (`workers/birthday/src/mcp.ts`).

- **Coco Assistant**, over a service binding: entrypoint `McpService` of `coco-birthday-api`, `answer(userId, message)` with one
  JSON-RPC message (`McpServiceMethods` in `@coco/worker-kit`). No key and nothing to set up: the assistant worker has signed the
  user in, and Birthday checks that they have the app. What may run without asking the user is the assistant's to decide.
- **Any other assistant**: `POST https://birthday.cocoparrot.com/mcp` with `Authorization: Bearer <Coco Auth API key>`, a key made
  in Coco Auth. It sees the people of the user the key belongs to, and the key works for all of that user's apps.

## Android

Reuses `core:*` (theme, sign-in, account section, settings scaffold, crash dialog). Specific to the app:

- **Two builds**: `full` (the owner's: `birthday.cocoparrot.com` by default, and it knows where to get Coco Calendar)
  and `foss` (F-Droid and GitHub: no servers or addresses of the owner's, checked by `android/release.sh`, so it asks for them
  before the sign-in). Neither has Google code. Both can use other servers from the sign-in screen.
- **First run**: sign in, answer the contacts (read and write) permission question, then the offer to import contacts.
- **Coco Calendar missing**: a red card on top of the lists and the settings says that nobody will be reminded of, with the button to get
  or open it. It asks the Calendar app itself (`PhoneApps.state`, `core:auth`): not there, or not signed in with this account.
- **Tabs** (`TabbedHome`, `core:ui`): Upcoming (everyone; a dot on a day that is somebody's), Starred, Settings. Settings are saved as they are changed.
- **List**: grouped by how soon (Today, Next 7 days, Next 30 days, Later), with a search over names, notes and dates.
  Every date is a row of its own, in both calendars, with the icon of what it is (cake, heart, flower for the day someone
  passed away, calendar); someone's rows are selected together. The star at its start is tapped to star someone; a long-press
  selects (All, Star/Unstar, Delete), as in every app ([`DESIGN.md`](../../DESIGN.md)).
- **A person's page** shows the dates as calendar leaves, the notes and when you are reminded, with Delete and Edit at
  the bottom.
- **Contacts**: typing a new person's name searches the contacts and offers matches (not people already added) in a list
  under the field; tapping one fills the name, links the contact and takes its birthday and anniversary. "Import from
  contacts" adds every contact that has one (one person per contact, never twice): offered in a dialog on the first
  start of an account, and always in Settings.
- **Dates**: each date is one tappable row ("14 July 1990 · 23 Tir 1369") that opens the shared calendar dialog
  (`CalendarPickerDialog`, `core:ui`): tabs for Gregorian and Shamsi, a month grid, the year list behind the month
  title, and a switch for "I don't know the year".
- **Back to the contact**: on the page of a person linked to a contact, "Save birthday to the contact" writes it into the
  contact (it never changes an existing birthday).
