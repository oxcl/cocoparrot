# Coco Dialer

The phone app and the contacts app in one: a keypad with the last calls above it, the contacts beside it, and the same
contacts on the web.

- Android: `android/apps/dialer` (`com.cocoparrot.dialer`). Web: `https://dialer.cocoparrot.com`. Worker: `workers/dialer`
  (`coco-dialer-api`, D1 `coco-dialer`). Sign-in is Coco Auth, app id `dialer`. Anyone can run their own:
  [`docs/DEPLOY.md`](../DEPLOY.md), "Your own server".
- Without an account the app is a complete dialer. Sync only adds the web and the other phones; the app sets up the server for it
  itself ([`docs/OPEN.md`](../OPEN.md)).
- Not in it: spam lists, recording, blocking, video calls. The list of calls never leaves the phone.

## Calls

- The app is the phone's default phone app (`ROLE_DIALER`). Android then starts `CallService` (an `InCallService`) for each
  call and still does the ringing itself. `Calls` holds the calls, `CallScreen` shows them (over the lock screen), and
  `CallNotifications` is how one that comes in is announced. None of it waits for the network, the account or the contacts.
- A number from another app (`tel:` links) is only typed in; calling is always the person's tap.
- Emergency calls are taken over by the phone's own dialer, which can't be removed: Android does that by itself.
- With two SIMs and none chosen for calls, the call screen asks which one. `*#*#…#*#*` codes work, holding 0 is `+`, holding 1
  the voicemail.
- **Xiaomi** keeps "Show on Lock screen" and "Open new windows while running in the background" off for apps installed by
  hand; Settings says so and opens the page. Android 15 and later may also ask for "Allow restricted settings" first.

## Contacts

The app keeps no list of its own: it shows and edits the phone's contacts, so every other app sees the same ones. Contacts
that another app made for itself (WhatsApp, Telegram) or that are on the SIM card are shown, and neither changed nor synced.

What is synced of a contact: `name`, `company`, `notes`, `starred`, `phones` and `emails` (each a `value` and a `label`).
Everything else (a picture, an address, a birthday) stays as it is on the phone.

### How the sync works (`ContactSync`)

- A file of the app links each contact of the phone with one of the server, and holds what both were when they last agreed.
- Each sync reads what changed on the server, merges field by field (and number by number) with what changed on the phone,
  writes the difference to the phone and sends the rest. Both changed the same field: the phone's stays.
- A change wins over a deletion: who was deleted on one side and changed on the other stays.
- The first time, a contact with the same name and a number or address in common is the same person; two contacts with the same
  name and different numbers stay two.
- **Many contacts gone from the phone at once** (an account was removed, the contacts were cleared: at least 10 and more than
  a fifth, or nearly all) are not deleted on the server. The app asks: "Delete everywhere" or "Put them back".
- It runs when the app opens, a few seconds after a change of the phone's contacts, and every hour. New contacts go to the
  account the phone chose for them, else to the one most contacts are in.

## API (`/api/v1`, Bearer token, API key or the web's cookies)

All errors are `{ error }`. Everything is private to its Coco Auth user.

A **contact**: `{ id, name, company, notes, starred, phones: [{ value, label }], emails: [{ value, label }], rev, updatedAt }`. It needs
a name, a company, a number or an address. `rev` is the number of the user's last change to it: the changes of a user are counted
1, 2, 3…, so "everything since 41" has no gaps.

| Call | |
|---|---|
| `GET /me` | who is signed in |
| `GET /contacts` | `{ contacts }`, all of them |
| `POST /contacts` | adds one (201) |
| `GET`, `PUT`, `DELETE /contacts/:id` | reads, replaces, deletes one |
| `GET /changes?since=<rev>` | `{ changes, rev, more }`, oldest first; a deleted one is `{ id, rev, deleted: true }`. Ask again with `rev` while `more` |
| `POST /changes` | `{ changes: [{ id, base, …contact } \| { id, base, deleted: true }] }`, at most 100. `base` is the `rev` the sender last saw (0: new, with a UUID of the sender's) |

`POST /changes` answers `{ saved: [{ id, rev }], stale: [id] }`. A **stale** one was changed since `base` and is not written: read
the changes, merge, send again. The others are written.
