# Coco, the central app

The owner's decision (27 December 2026): what all Coco apps need belongs to one app that is none of them. That
app is **Coco** (`android/apps/coco`, `com.cocoparrot.coco`). The Master Chief session builds it and the shared modules; an app's own session
does what is left in its app.

## What it holds

| | In Coco | In the other apps |
|---|---|---|
| **Cloudflare** | the one sign-in, for all that any app needs (files too), and the account it is for | nothing; an app asks Coco for a pass that lasts about an hour |
| **Servers** | its own (`workers/push`) | each brings the server it was tested with and sets it up and updates it itself, with Coco's pass |
| **Coco account** | a session of its own | a session each, so that signing out of one touches no other |
| **Notifications** | receives for all (UnifiedPush) | register with it |
| **Alarms** (step 2) | the only app that rings: permissions, engine, full screen, snooze | say what to ring and when, hear which button was tapped |
| **AI** (step 3) | the choice, for all apps on the server | say what they use it for, open Coco's page |

## Rules

- **An app works without Coco.** What needs it says so where it is used, with a button that gets it: sync by the app's own set-up, and
  reminders. Signing in to a server that somebody else set up needs no Coco.
- **Signed in to Coco, an app needs one tap**: Turn on sync, and nothing is asked (the owner's rule). It signs in to the server that is there
  and brings it up to date unseen afterwards. Taking an app's access back is in Coco, next to its name, and holds until sync is turned on there again.
- **Only apps with our signature** (`CocoApps.isOurs`, checked on both sides) get an answer. What renews the sign-in never leaves Coco.
- **Without Coco, or signed out there**: apps go on syncing; only their servers aren't updated, and the account page says so.
- **Alarms need no account and no connection.** Coco alone, never signed in to anything, rings.

## Order

1. **Cloudflare and notifications**: built. Not yet tried between two real apps on the owner's phone.
2. **Alarms.** `core:alarm`'s engine moves from Calendar to Coco, which answers `core:handover`. Calendar becomes an app like the others:
   its alerts and reminders go to Coco. Until Coco is on a phone and has the lists, Calendar goes on ringing there: nothing may ring
   twice, and nothing may be missed.
3. **AI**: the choice moves from every app's account page to Coco.
