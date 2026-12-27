# Coco, the central app

The owner's decision (27 December 2026): what all Coco apps need belongs to one app that is none of them. Coco Push becomes that
app, **Coco** (`android/apps/coco`, `com.cocoparrot.coco`). The Master Chief session builds it and the shared modules; an app's own session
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
- **Coco asks once per app** ("Sync Birthday?"), then never again. Taking it back is in Coco, next to the app's name.
- **Only apps with our signature** (`CocoApps.isOurs`, checked on both sides) get an answer. What renews the sign-in never leaves Coco.
- **Without Coco, or signed out there**: apps go on syncing; only their servers aren't updated, and the account page says so.
- **Alarms need no account and no connection.** Coco alone, never signed in to anything, rings.

## Order

1. **Cloudflare and notifications.** Coco Push is renamed; `CloudLogin` moves from `core:cloud` into Coco; `core:cloud` keeps setting up
   servers and asks Coco (`CocoHub`). "As in another app?" goes away: with Coco there is nothing to copy from one app to another.
2. **Alarms.** `core:alarm`'s engine moves from Calendar to Coco, which answers `core:handover`. Calendar becomes an app like the others:
   its alerts and reminders go to Coco. Until Coco is on a phone and has the lists, Calendar goes on ringing there: nothing may ring
   twice, and nothing may be missed.
3. **AI**: the choice moves from every app's account page to Coco.
