# Shared engines: items, search, cache, notifications, sidebar, calendars

Every Coco app shows **items** (an email, an SMS, later a document or a task) that live in **containers** (a mail
account, a phone line), group into **threads**, and are found, cached, notified and acted on in the same way. These
mechanisms are written once; an app only plugs in what is specific to it (where its items come from, how one is
drawn, what an action does on its server). An improvement to an engine improves every app.

| Engine | Server (TypeScript) | Android (Kotlin) | An app provides |
|---|---|---|---|
| Item model, text folding, query syntax | `@coco/items` | `core:items` | nothing |
| Search (tiers, contract, paging) | `@coco/items` search route | `core:search` | its tiers' data sources |
| On-device cache (lazy but greedy, offline) | – | `core:store` | which lists/items it loads |
| Notifications, actions, Peek | `@coco/items` push payload | `core:push` + `core:ui` Peek | the Peek body and what each action does |
| Sidebar (server-defined categories) | `@coco/items` views | `core:ui` ServerDrawer + SidebarController | its groups and counts |
| Agentic search (an LLM searching with the same adapter) | `@coco/ai-sdk` `agenticSearchRoute` over `coco-ai` (`docs/ai/API.md`); web pages: `@coco/web-ui` (messenger), `workers/mail/public/search.js` | `core:search` `AgenticSearch` + `core:ui` `AgentResults` | its `read` text and the people it knows |
| Search filters (date, contact, sent/received, unread, line or account) | the query syntax of `@coco/items` (§2) | `core:items` + `core:ui` `SearchFilterBar` (`CocoStore.search` takes the line or account) | its contacts and containers |
| Translation (LLM, cached server-side) | `@coco/ai-sdk` route over the `coco-ai` worker (`docs/ai/API.md`); web pages: `@coco/ai-sdk`'s `web/translate.js` | `core:ai` | which texts or documents to translate, and the key of a contact |
| Calendars: Gregorian and Shamsi (Jalali), conversion, yearly dates | `@coco/calendar` | `core:calendar` + `core:ui` CalendarDateField + CalendarPickerDialog | which of its dates are in a calendar |
| Settings of the person, the same on all their phones (§14) | `@coco/worker-kit/settings` `saveSettings` | `core:settings` | its settings as names and texts, a table and a route |
| Alarms: notification, nag, full-screen alarm, snooze (§11) | – | `core:alarm` | what is due, and what its buttons do |

`packages/items/fixtures/*.json` are the executable contract for folding and query parsing: the TypeScript and the
Kotlin implementations are both tested against them, so the server and the phone always agree on what matches.
`packages/calendar/fixtures/calendar.json` is the same for the calendars (§7), and
`packages/ai-sdk/fixtures/languages.json` for the on-device language detection.

## 1. Items

The one envelope every engine passes around (search hits, cached rows, push payloads, Peek, notification actions):

```ts
interface CocoItem {
  app: "mail" | "sms";      // the product; later apps add theirs
  id: string;               // unique within the app: mail "<accountId>:<messageId>", sms "<deviceId>:<localId>"
  container: string;        // mail: account id; sms: line id
  containerName: string;    // mail: account email; sms: line name
  thread: string;           // mail: "<accountId>:<threadId>"; sms: the conversation id
  date: number;             // epoch ms
  title: string;            // mail: subject; sms: the other party's address
  who: string;              // mail: sender as written; sms: the other party's address
  snippet: string;          // mail: snippet; sms: the whole body
  unread: boolean;
  fromMe: boolean;
  data: Record<string, unknown>; // the app's own fields (mail: tier, labels, delivery…; sms: addressKey, lineId…)
}
```

## 2. Text folding and query syntax

- `normalize(s)`: NFKD, drop non-spacing marks (accents, harakat), Persian/Arabic letter variants folded
  (ي/ى→ی, ك→ک, ة→ه, أ/إ/آ/ٱ→ا, ؤ→و), tatweel and zero-width characters dropped, Persian/Arabic-Indic digits → 0-9,
  lowercase (final sigma ς → σ). Vectors: `fixtures/normalize.json`.
- `parse(raw, extraKeys = [])` → `{ terms, from, to, with, in, unread, sent, received, after, before, extra }`. Free
  words and `"quoted phrases"` are terms; `from:`, `to:`, `with:` (the other party, either direction), `in:` (container
  name), `is:unread`, `is:sent`, `is:received`; keys are case-insensitive; `key:"two words"` works; a
  phone-number-looking term becomes its digits (last 10); other `key:value` pairs stay plain terms unless the app
  lists the key in `extraKeys` (mail: `tier`, `account`), then they land in `extra`. At most 8 terms. A query of filters
  only is valid and lists newest first. Vectors: `fixtures/query.json`. `formatQuery(q)` writes a query back.
- `after:YYYY-MM-DD` is from the start of that day, `before:YYYY-MM-DD` up to, not including, the start of that day,
  both in the person's time zone (`dateRange(q, tz)`; also when a clock change skips midnight). A day that doesn't
  exist is an ordinary word. Repeated: the latest `after` and the earliest `before` win, so adding filters only narrows.
- `is:received` never includes the person's own unsent drafts, and in Mail `is:sent` doesn't either (the SENT label). Messenger matches a whole number written nationally in
  `from:` / `to:` / `with:` (`0612…`) against its international form (`+33612…`): leading zeros are ignored.
- There is no `has:attachment`: no server stores whether a message has one.
- On the server `@coco/items` also has `sqlFold(expr)`: the same letter, digit, harakat and zero-width folds as nested
  SQL `REPLACE()`s, for feeding an FTS5 `unicode61 remove_diacritics 2` index (mail's `msg_fts`, migration 0021, is
  tested against it). `parse(raw, extraKeys, { fold: false })` keeps the words as typed, for handing a query to a
  provider's own search.
- Matching: every term must match. On the device and in messenger's index a term matches as a substring of the folded
  text; mail's FTS index matches each word as a prefix. Highlighting uses the same folding (`highlights(text, terms)`
  returns `[start, end)` ranges in UTF-16 units of the original text).

## 3. Search

One ladder of **tiers**, cheapest first. Results only ever append (never reorder), duplicates (same `app` + `id`) are
dropped, and editing the query keeps the results that still match.

| Tier | Where | When | Mail | Messenger |
|---|---|---|---|---|
| `device` | `core:store` (+ an app's own local source) | every keystroke, instant | cached mail | cached conversations + the phone's own SMS store |
| `index` | the product server's own database | while typing (250 ms pause), paged | FTS over everything synced | the synced messages |
| `upstream` | the provider, through the product server | on the keyboard's search key | Gmail / Outlook / IMAP / Proton search, fanned out over the accounts | – |

Every `index` and `upstream` hit is written into `core:store`, so whatever was found once is found offline next time.

**HTTP contract** (same in every product, under its API base: mail `/api`, messenger `/api/v1`):

```
GET <base>/search?q=<raw query>&tier=index|upstream&cursor=<opaque>&limit=<1..100, default 30>&container=<optional>&tz=<IANA, default UTC>
→ 200 { "q": "<raw>", "tier": "index", "items": [CocoItem…], "next": "<cursor>" | null }
```

Newest first; `next` continues strictly after the last item (pages never overlap). `tier=upstream` takes no cursor
and answers `next: null`; a product without an upstream answers `items: []`. `limit` is per container on the upstream
tier (mail asks each account's provider for up to `limit` hits). A `container` alone, without words or filters, lists
that container newest first; with nothing at all (blank and no `container`) the answer is `items: [], next: null`. Bad input (another `tier`, a `limit` outside 1..100, a cursor that isn't one, a cursor with
`tier=upstream`, `q` over 1000 characters, an unknown `tz`) is `400 { error }`. `@coco/items`' `searchRoute(adapter)` serves all of this;
a product's adapter only implements `index(query, ctx)` and optionally `upstream(query, ctx)`, and pages with
`encodeCursor` / `decodeCursor`. Upstream hits are stored in the product's
database (mail: the provider's messages become synced rows), so they show up in `index` from then on.

**Agentic search** is not a tier of the ladder: the person starts it, and its results replace the shown ones. The
server runs an LLM loop that searches with the product's own adapter and answers `POST <base>/search/agent` as a stream
([`docs/ai/API.md`](ai/API.md), "Agentic search").

## 4. On-device cache (`core:store`)

Lazy but greedy: nothing is downloaded just to fill the cache, but **everything an app loads is kept** (list pages,
threads, full bodies, search hits) in one SQLite database per app with an FTS index over the folded text, so lists,
threads, Peek and search work offline and draw instantly before the network answers.

- `items(app, id, container, container_name, thread, date, title, who, snippet, body, content, unread, from_me, data,
  touched_at)`; `body` holds the full text once it was loaded (null before), `content` the app's own rendering of it
  (mail: the message JSON with its HTML). `items_fts` (FTS4) indexes `ItemText.haystack`: title, who (+ its digits
  for a phone number), snippet, body, container name, all folded.
- `lists(app, list_key, position, id)`: the last known order of a list (a view, a folder), so a view opens offline
  exactly as it was last seen. Pages are appended as they load; a refresh of page 1 replaces it.
- `kv(app, key, value)`: small JSON documents an app wants back offline (messenger: each conversation list with its
  paging, each conversation's header; its messages are items).
- Search: FTS4 finds candidates (each word as a prefix), then `CocoQuery.matches` checks each exactly on the folded
  text, with the filters (`from:` who, `to:` `data.to`/`data.to_addr`, `in:` container name, `is:unread`, extra keys
  in `data`). A thread's fresh copy replaces its cached window (`replaceThread`).
- Eviction only by size (least recently touched first; reads by id, thread or list touch), cap 50 000 items.

## 5. Notifications, actions and Peek

**Transports.** How a message reaches a phone is separate from what it says. The person picks one of the ways the build
and the server have (at first start, and in Settings); an app with only one uses it without asking.

| id | How | Phone | Server |
|---|---|---|---|
| `fcm` | Google push | `core:push-fcm`, only in Coco Cloud's `full` build | only Coco Cloud's (`workers/push`), with the person's own Firebase service account |
| `socket` | the app keeps its own WebSocket open, in a foreground service | `core:push-socket` | always there |
| `unified` | another app receives for this one: Coco Cloud, or any UnifiedPush distributor (ntfy…). The message is sealed for the app | `core:push-unified` | always there; `token` is `{"endpoint","p256dh","auth"}` as JSON |
| `none` | nothing; the app checks now and then (Messenger, Pills) or when it is opened (Jobs) | `NoPush` | nothing |

Messenger, Mail, Jobs, Pills and Calendar have the last three; Birthday and Dialer have no push. Coco Cloud itself has `fcm`
and `socket` ([`docs/push/API.md`](push/API.md)).

- *Telling the server*: the body of `PUT /api/device/push` is `{ transport, token? }`. Messenger also takes it as `push` when
  the phone registers (`POST /api/device/register`); Mail has no register call and also takes `preview`; Jobs has one route
  for both, `POST /api/devices`, and its socket is `/api/push/socket`. All answer `pushTransports`, what this server can do: `["socket", "unified"]`.
  Anything else is a `400`, and the previous one stays. Coco Cloud's server answers `fcm` without a Firebase key with `409 push_unsupported`.
- *Changing*: the phone keeps listening on the old transport until the server has accepted the new one, so nothing falls
  between.
- *Checking* (`none`, mail): `GET /api/device/new?since=<ms>` returns the pushes the phone would have got (docs/mail/API.md §6b).
- *The socket*: `GET /api/device/push/socket` (Bearer). The server sends `{"id","data"}`, the phone answers `{"ack":"id"}` once it has
  handled it; what isn't acknowledged comes again at the next connection, so the phone drops ids it has seen. The phone
  sends `ping` every 55 s and connects again when no `pong` comes within 20 s. Close `4000`: a newer connection replaced
  this one. `4001`: this phone is no longer registered, don't come back.
- *A new one* is one `PushTransport` in the app and one sender in `packages/push`, with the same id.
  Nothing else changes: not the payload, not the notifications, not the screens.

**Push payload** (a map with string values), the same for every app and every transport:

```
kind=item    app  id  container  containerName  thread  date  title  who  snippet  unread  data=<JSON of CocoItem.data>
kind=sync    app                  (something changed elsewhere; refresh. Messenger: pull /changes and claim the outbox)
kind=notice  app  notice  message (a notice for the person, e.g. mail's notice=storage warning; a plain notification)
```

Any of them may carry `expiresAt` (epoch ms): no transport delivers it after that (for what is wrong an hour later).

`title`/`who`/`snippet` are left out when the user turned previews off; `snippet` is at most 1000 characters (a push
service takes about 4 KB). In a push, `data` carries ids and flags only, never content (mail: `account_id, account_email, id,
thread_id, internal_date, tier`; sms: `lineId, addressKey, address, deviceId, localId, type`, the body travels once,
as `snippet`). `@coco/items` builds these: `itemPush(item, { preview })`, `syncPush(app)`, `noticePush(app, notice,
message)`. Messenger's own incoming SMS (received on the
phone, not pushed) becomes the same `CocoItem` and goes through the same path.

**Actions** are one vocabulary: `Reply` (inline), `MarkRead`, `Archive`, `Spam`, `Delete`, `CopyCode` (a one-time
code found in the text), `Share`, `Open`, `Peek`. `core:push` builds every notification (channel, tag = thread,
style, actions `Reply`, `MarkRead`, `Peek`; when a code is detected `CopyCode` takes `Reply`'s place, as Android
shows three buttons) and its broadcast receiver (`CocoActionReceiver`) handles every action, then calls the app's
`ItemActions` for the server-side part (mark read, archive, send the reply…). The notification goes the moment the
button is tapped, and comes back saying what failed if the server refuses; only a reply waits until it is sent. Peek's buttons go through the same engine (`CocoActions`).
In Mail's list a mail with a code has the same button under it (`copyCode`); it also marks the mail as read.
A later update of a notification's text (its translation) is quiet, never brings a dismissed or cleared notification
back, never covers an error, and never takes the place of a newer message of the thread (a chat translates the older
line where it stands).

**Peek** is one screen for every app (`core:ui` `CocoPeekActivity`): a card anchored at the bottom of the screen over
whatever is open, with the header (who, title, container, time), the app's content in the middle (mail: the message
body; messenger: the end of the conversation), an optional reply field, and the quick-action bar at the very bottom
(`MarkRead`, `Archive`, `Spam`, `Delete`, `CopyCode`, `Share`, `Open`). It draws at once from the push payload and
`core:store`, then refreshes from the network.

## 6. Sidebar

The server describes the drawer: `GET <base>/views` → `{ groups: [{ id, name, views: [{ id, name, unread, … }] }] }`
(`@coco/items` builds it with `sidebar(groups, extras)`, `group(id, name, views)` and `view(id, name, unread, extras)`;
the app supplies its groups, counts and its own view fields, e.g. messenger's `icon`, `count`, `enabled`, `line` and
mail's `tier` plus a top-level `tiers`). On the phone `ServerDrawer` draws it and
`SidebarController` holds it: the selected view (remembered), the last response (in the app's `KeyValueStore`, so the
drawer works offline), refresh on open, on push and on `kind=sync`.

## 7. Calendars (Gregorian and Shamsi)

Every app that shows, stores or computes a date (but the rows of Mail's lists, Gregorian only) supports the **Gregorian** and the **Shamsi** (Jalali, Solar Hijri)
calendar side by side, and takes the code for it from here. Pure code, no `Intl`/ICU, so the server, the phone and the
tests all give the same answer: `@coco/calendar` (`packages/calendar`) and its Kotlin twin `core:calendar`
(`app.coco.core.calendar`, `Cal`), both run against `packages/calendar/fixtures/calendar.json`.

- **A date is `{ y, m, d }` in a named calendar** (`"gregorian" | "jalali"`; the calendar is stored next to the numbers,
  never inside them). Everything converts through the *day number* (days since 1970-01-01): `toDayNumber`,
  `fromDayNumber`, `convert(date, from, to)`. A new calendar is one more branch in these and in `daysInMonth`/`isLeap`.
- **Jalali rule**: the 33-year arithmetic cycle (leap when `(25y + 11) mod 33 < 8`). It matches the official calendar
  for the years in use (Nowruz 1399–1406 are in the fixtures); far outside them it may differ by a day.
- **Yearly dates** (a birthday is a month and day *of a calendar*): `validMonthDay(cal, m, d)`,
  `occurrenceIn(cal, year, m, d)` (29 February and 30 Esfand move to the month's last day in years without them) and
  `nextOccurrence(cal, m, d, todayGregorian)`, which gives the date in its own calendar and its day number, so "when is it
  next" is right for a Shamsi date even though its Gregorian day moves from year to year.
- **Text**: `monthName(cal, m, lang)` (`en` transliteration or `fa` Persian script), `formatDate`, `toIso`/`parseIso`.
- **An app keeps the calendar a stored date belongs to** (a column, a field) and shows both: the date's own calendar
  first, the other beside it ("14 July · 23 Tir"). Dates that belong to no calendar (a message's time) may use a
  preferred calendar instead (mail's setting).
- **Entry on the phone**: `CalendarDateField` (`core:ui`) is one tappable row showing a `PickedDate` in both calendars;
  it opens `CalendarPickerDialog`: a month grid with both dates on every day (the picked calendar only, when the year is unknown) and a button that puts the other calendar first (weeks start on Saturday for Shamsi), the year list
  behind the month title, and, with `allowNoYear`, a switch for a yearly date without a year. Switching converts
  the chosen day (`Cal.reanchor`). Use them anywhere a date is entered. An app whose
  settings let the person choose provides `LocalShamsi` (Messenger, off by default); without it only the Gregorian one shows. Contacts and other Gregorian-only places take a
  converted date (`Cal.convert`), or nothing when the date has no year to convert.
- **On the web**: render month names from `monthName`; one month menu with a group per calendar asks for both at once
  (`workers/birthday/src/web/person-form.tsx`). A day chosen in a web filter stands in the other calendar
  beside its field (`output[data-day]`; coco.js carries `@coco/calendar` as the generated `calendar-script.ts`).

**Repeating events** ([`docs/calendar/API.md`](calendar/API.md) "Repeating") are in the same two modules, both run against
`fixtures/recurrence.json`. `parseRule`/`formatRule`/`ruleProblem` turn an `rrule` into a `Rule` and back; `expand` gives its
days, lazily and bounded, in Gregorian or Shamsi months; `occurrences` puts the event's wall-clock time on them, takes out
`exdates`, puts in the replacing rows and answers in epoch ms; `isOccurrence` and `splitRule` are for changing a series;
`describeRule` and `rulePresets` are its texts and the usual choices. In Kotlin these are `Recurrence` (`parse`, `format`,
`problem`, `expand`, `describe`, `presets`) and `Occurrences` (`of`, `isOccurrence`, `split`). `zonedToEpoch`/`epochToZoned`
(`Zones.toEpoch`/`toLocal`) are the one place where local time meets a zone: they need the platform's zone data (`Intl`,
`java.time`), an unknown zone counts as UTC, so check names with `isTimeZone` where they come in.

**iCalendar files** are read and written by the workers and, without a server, by Coco Calendar on the phone (`IcsParse`,
`IcsWrite`; both sides run `packages/calendar/fixtures/ics.json`): `@coco/calendar/ics` has `parseIcs` (never throws; what it can't read is in
`notes`; bounded, as files come from strangers), `writeIcs` and `buildReply` (iMIP). Zones are always IANA names afterwards:
Windows names, paths and the file's own VTIMEZONE are resolved while reading.

Adding the calendar to a worker: depend on `"@coco/calendar": "*"`, store `calendar TEXT NOT NULL DEFAULT 'gregorian'`
next to the month/day/year, validate with `validMonthDay(calendar, …)`, and compute everything with the helpers above.

## 8. Search-as-you-type suggestions

`SearchSuggestField` (`core:ui`) is the text field that offers suggestions while you type: the list floats over the
content below (nothing moves, the keyboard stays up), each row shows its title with the typed words in bold
(`highlightedMatches`, accent- and case-insensitive like the search engine) and an optional subtitle. The caller supplies
the suggestions (contacts, places, past entries…) and what picking one does.

## 9. Bottom tabs

`BottomTabBar` (`core:ui`) is the tab bar of every app: a list of `BottomTab(label, icon, dot)`, the selected index and
`onSelect` (a tab may also be an action, like mail's Folders). `TabbedHome` adds the usual home around it, where each tab
is a whole screen with its own title: it keeps every tab's scroll position and Back returns to the first tab. A settings
tab is `SettingsScaffold(onBack = null)`.

## 10. Selecting in lists

`rememberListSelection(ids)` holds what is ticked, `SelectionTopBar` is the title while selecting and `SelectionBar` the
actions at the bottom (`core:ui`, `Selection.kt`). How selecting behaves in every app is in [`DESIGN.md`](../DESIGN.md).

## 11. Alarms

`core:alarm` is the one reminder engine of the phone, and only Coco Cloud runs it: it rings what the
other apps hand it (§12). It works without a connection or an account: the apps say what is due, the engine decides when it rings.

- **Styles**: `notification` (once), `nag` (posted again every `nagEveryMin`, at most `nagMax` more times), `alarm` (the
  same, but it rings through silent mode like a clock alarm, over the lock screen, full screen, until it is answered).
- **An app provides** an `AlarmSource`: what is due now (key, time, until when, style, snooze and nag numbers), when the next
  thing comes due, how one is shown (title, text, colour, icon) and its buttons (those of the app it rings for, or Dismiss).
  Snooze is the engine's own, and a thing snoozed past its end still rings when the snooze is over.
- **It is posted in the name of the app it is for** (`Poster`, from Android 13): the phone shows that app's icon and name, and the person turns it off in
  that app's settings. The app needs the notification permission for it (`ForReminders`, `core:onboarding`). Android asks for the app's leave: `CloudReminders` gives it with every `publish` and makes the two channels
  (`CloudMayPost`). Where that isn't so (an app not updated yet, its notifications or the channel turned off) Coco Cloud posts it as itself, with that
  app's status bar icon, its own icon and its name (`RungFor`): a reminder never gets lost over its looks. An app names its status bar icon (a white shape) in its manifest:
  `<meta-data android:name="app.coco.notification_icon" android:resource="@drawable/…" />` on `<application>`.
- **A loud alarm makes its own noise** (`AlarmSound`: the phone's alarm sound at the alarm volume, and vibration, for ten
  minutes at each ring, kept alive by `AlarmRingService`) and opens its own screen. The notification is silent: Xiaomi and
  others mute an app's notifications or keep them small, and then the alarm was only a banner. "Try a loud alarm"
  (`CocoAlarms.tryOut`) goes the same way as a real one.
- **What the phone must allow** is one list (`AlarmNeed`): notifications, exact alarms, no battery limits, over the lock screen and
  other apps, the alarm volume, and Xiaomi's own switches (Autostart, "No restrictions", opening from the background).
  `AlarmSetupActivity` goes through what is missing. It opens from Coco Cloud's first start, from the red
  `AlarmBanner` and from its page (`AlarmSettingsSection`), which also says when the phone woke the app too late (`WakeLog`).
- **A push as a second alarm clock**: phones drop the alarms of an app they put to sleep. `AlarmApp.onNext` gives the time of the
  next alarm; Coco Cloud sends it to its server when it has one, which pushes at that time (`PUT /wake`, docs/push/API.md).
- **The engine does** the planning (`AlarmPlanner`, pure), the state of this phone (`AlarmStates`: rings, snoozed until,
  dismissed; kept in the app's own database, never synced), the notification channels, the single exact alarm for the next
  thing to happen, the buttons' receiver, the full-screen `CocoAlarmActivity`, rescheduling after a restart, a time change
  or an update, and the setup guide.
- **Entering it**: `AlarmStylePicker` and the snooze and nag fields (`core:handover`), the same in every app.

## 12. Reminders of other apps

An app that wants to remind the person of something has no alarms of its own: Coco Cloud on the same phone rings for it
(Calendar, Pills, Birthday and Jobs do this). One app rings, so the phone's settings have to be right for one app only. Module: `core:handover`.

- **On the phone, without a connection**: the two apps call each other's `ContentProvider` (`AppLink`). Both check that the other
  is signed with the same key (`CocoApps.isOurs`), as signing in with another app's account does.
- **The app owns its reminders.** `CloudReminders.publish()` sends the whole list (`AppReminder`: what it says, its rule, its own
  buttons and all its times for some weeks) in place of the last one. Coco Cloud keeps it, so it rings whether or not the app runs.
- **Answers wait until they are received.** Coco Cloud notes the button and the time, takes that time off its list and calls the app. The
  app gets the answers with every `publish` and confirms them with the next; until then Coco Cloud keeps them. This matters on
  phones that don't let one app start another (Xiaomi without Autostart).
- `Restart` is for "N hours after the last one": Coco Cloud moves the later times by itself, so that nothing rings too
  early before the app has sent its new list.
- **Coco Cloud asks for a new list** (`news`) when the time zone changed, the list is over a day old or an answer still waits.
- `CloudBanner` is what the app shows while Coco Cloud is missing, doesn't answer or lacks a permission. While it is missing and there is something
  to ring, a notification says so too, once a day and right after an update of the app (`CloudMissing`).
- Coco Birthday's dates reach Calendar through the servers, as events with alerts (`birthdaysChanged`, docs/birthday/API.md), when both
  apps are signed in with the same account (`PhoneApps.state`, `core:auth`). Calendar then hands them over, to look like Birthday's (`looksLike`). Otherwise Birthday does.
- What the engine shows changes with time: `begins` puts "In 10 minutes" in front of the text as it is when it rings. `link` opens a page of
  the app, a button's `link` anything (Join), `thing` ties alerts for one thing together, so that Done on one silences all.
- An app needs: `CloudReminders.install` with a `ReminderSource`, `ForReminders` among its permissions (§11), `ReminderAppProvider` in its manifest, `publish()` after changes,
  and its notification icon in the manifest (§11).

## 13. Live updates

What changes on one device shows on every other open screen at once, and nothing polls. The database stays the truth; the
live socket only says that something changed, and the screen asks for it the usual way, with the usual checks. A signal
that is lost or comes twice does no harm.

| Part | Where |
|---|---|
| `LiveHub`, one Durable Object per user and app; `connectLive`, `changed`, `endLive` | `@coco/live` |
| Browser: `coco.live(path, since, update)`; server-rendered pages: `data-live` regions and `Page`'s `live` | `@coco/web-ui` |
| Phone: `LiveUpdates(http, url).run { topics -> … }`, and `ShownScreens` for the screens in sight | `core:network` |

- **On the wire**: `{"rev":N}` on connecting, `{"rev":N,"after":M,"topics":[…]}` for a change, "ping" → `pong:N`. `rev` is the time (ms) of
  the user's latest change and always grows, `after` the one before. A screen that knows less than `after` missed something
  and asks for everything (`topics` null). `topics` are the app's own words; none means everything.
- **Every write tells.** After the commit, in `waitUntil`: `changed(env, userIds, topics)` for *everyone* who sees the data, not
  only the caller, whatever wrote it (a person, a phone, an agent, a cron, a provider's sync). It never throws. Phones in the
  background get their `kind=sync` push in the same place: one function of the app does both (Messenger: `src/tell.ts`), so that
  neither is forgotten. Say nothing when nothing changed: a phone that uploads the same again must not wake every screen.
- **No timer fetches.** The only one is the ping, answered by Cloudflare without waking the object or being billed, and the pong's
  number finds a missed signal. An idle open screen makes no requests.
- **`since`** is the server's time from before the page's data was read, a little earlier for the clocks of different machines.
- **An update** asks for what changed and is cheap: measure the rows it reads. It throws (or answers false in the browser) when it
  couldn't finish, and is then asked for again.
- **On the phone** the socket is open while the app is on screen, one for the whole app; in the background the push does it.
- **Security**: only sign-ins get a socket, never API keys, and only from the app's own site. Signals carry no content. Call
  `endLive` where a sign-in ends; the hub also asks Coco Auth every five minutes at most, when there is something to say.
- **A worker needs** the `LIVE_HUB` binding with a `new_sqlite_classes` migration, `export { LiveHub } from "@coco/live"`, a route
  that calls `connectLive` after `cocoAuth`, and a test that goes through every write (Messenger: `test/live.spec.ts`).
- What only time changes (a phone counts as offline after half an hour) shows at the next change or load.

Messenger uses it everywhere. Mail has a hub of its own until it moves here; Pills, Calendar, Jobs and Birthday come after.
On a phone, a screen that couldn't load tries again when the socket is back (`ShownScreens`).

## 14. Settings

What a person sets in an app is saved on their server and is the same on all their phones; a new phone gets it by signing in. What the server works
with itself (time zone, reminder hours, when the week starts) is in the app's own settings table and API: Birthday, Calendar, Pills, Jobs. What only the
phone uses (the look, translation, which calendar dates are shown in) goes through `core:settings`: Messenger, Mail.

- The app lists its settings in one `SettingsHere`: a name and a text for each, only those that aren't as usual. `TranslationSettingsHere` is the part of translation.
- `SavedSettings` finds what changed by comparing, so nothing that changes a setting has to know of it. The latest change of each counts, by its time.
- Sync a moment after a change, when the app opens and after signing in. `forgetWhen` at signing out: the next account's own settings count more.
- On the server a table `<app>_settings` (`user_id`, `name`, `value`, `at`) and `PUT /api/device/settings`, for signed-in phones only.
- **Not saved**: what belongs to one phone (SIM cards, the app lock, sounds, how it is notified).
