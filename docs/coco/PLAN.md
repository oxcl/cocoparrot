# Coco Hub, the central app

The owner's decision (27 December 2026): what all Coco apps need belongs to one app that is none of them. That
app is **Coco Hub** (`android/apps/coco`, `com.cocoparrot.coco`). The Master Chief session builds it and the shared modules; an app's own session
does what is left in its app.

## What it holds

| | In Coco Hub | In the other apps |
|---|---|---|
| **Cloudflare** | the one sign-in, for all that any app needs (files too), and the account it is for | nothing; an app asks the Hub for a pass that lasts about an hour |
| **Servers** | its own (`workers/push`) | each brings the server it was tested with and sets it up and updates it itself, with the Hub's pass |
| **Coco account** | a session of its own | a session each, so that signing out of one touches no other |
| **Notifications** | receives for all (UnifiedPush) | register with it |
| **Alarms** | the only app that rings: permissions, engine, full screen, snooze | say what to ring and when, hear which button was tapped |
| **AI** | the choice, for text and for voice to text, for all apps on the server | say what they use it for, open the Hub's page |

## Rules

- **An app works without the Hub.** What needs it says so where it is used, with a button that gets it: sync by the app's own set-up, and
  reminders. Signing in to a server that somebody else set up needs no Hub.
- **Signed in to the Hub, an app needs one tap**: "Continue as …" on its Coco Cloud page, and nothing is asked (the owner's rule). It signs in to the server that is there
  and brings it up to date unseen afterwards. Taking an app's access back is in the Hub, next to its name, and holds until sync is turned on there again.
- **Only apps with our signature** (`CocoApps.isOurs`, checked on both sides) get an answer. What renews the sign-in never leaves the Hub.
- **Without the Hub, or signed out there**: apps go on syncing; only their servers aren't updated, and the account page says so.
- **Alarms need no account and no connection.** The Hub alone, never signed in to anything, rings.

## Order

1. **Cloudflare and notifications**: built. Not yet tried between two real apps on the owner's phone.
2. **Alarms**: built. `core:alarm`'s engine runs in the Hub, which answers `core:handover` (docs/SHARED.md §11, §12). Calendar is an app like
   the others: it hands over its alerts and rings nothing itself, so without the Hub no app reminds of anything, and each says so.
3. **AI**: built. Asked once after signing in to Cloudflare, changed on the Hub's first page; the apps show it and open the Hub (docs/OPEN.md).
