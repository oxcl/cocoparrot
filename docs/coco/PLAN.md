# Coco Cloud, the central app

The owner's decision (27 December 2026): what all Coco apps need belongs to one app that is none of them. That
app is **Coco Cloud** (`android/apps/cloud`, `com.cocoparrot.cloud`). The Master Chief session builds it and the shared modules; an app's own session
does what is left in its app.

## What it holds

| | In Coco Cloud | In the other apps |
|---|---|---|
| **Cloudflare** | the one sign-in, for all that any app needs (files too), and the account it is for | nothing; an app asks Coco Cloud for a pass that lasts about an hour |
| **Servers** | its own (`workers/push`) | each brings the server it was tested with and sets it up and updates it itself, with Coco Cloud's pass |
| **Coco account** | a session of its own | a session each, so that signing out of one touches no other |
| **Notifications** | receives for all (UnifiedPush) | register with it |
| **Alarms** | the only app that rings: permissions, engine, full screen, snooze | say what to ring and when, hear which button was tapped |
| **AI** | the choice, for text and for voice to text, for all apps on the server | say what they use it for, open Coco Cloud's page |

## Rules

- **An app works without Coco Cloud.** What needs it says so where it is used, with a button that gets it: sync by the app's own set-up, and
  reminders. Signing in to a server that somebody else set up needs no Coco Cloud app.
- **Signed in to Coco Cloud, an app needs one tap**: "Continue as …" on its Coco Cloud page, and nothing is asked (the owner's rule). It signs in to the server that is there
  and brings it up to date unseen afterwards. Taking an app's access back is in Coco Cloud, next to its name, and holds until sync is turned on there again.
- **Only apps with our signature** (`CocoApps.isOurs`, checked on both sides) get an answer. What renews the sign-in never leaves Coco Cloud.
- **Without Coco Cloud, or signed out there**: apps go on syncing; only their servers aren't updated, and the account page says so.
- **Alarms need no account and no connection.** Coco Cloud alone, never signed in to anything, rings.

## Order

1. **Cloudflare and notifications**: built. Not yet tried between two real apps on the owner's phone.
2. **Alarms**: built. `core:alarm`'s engine runs in Coco Cloud, which answers `core:handover` (docs/SHARED.md §11, §12). Calendar is an app like
   the others: it hands over its alerts and rings nothing itself, so without Coco Cloud no app reminds of anything, and each says so.
3. **AI**: built. Asked once after signing in to Cloudflare, changed on Coco Cloud's first page; the apps show it and open Coco Cloud (docs/OPEN.md).
