# What is open, and what is good to know

Until 29 December 2026 every app had a Claude session of its own. This is what they knew that isn't written down elsewhere, for whoever goes
on. Take a point out when it is done, and add what the next session would miss. Nothing personal here: the repo is public.

## How the owner likes it

- Time is short: 20 minutes in a break. One chat for everything, short plain messages without jargon, one question at a time and only when it is truly
  theirs, always the link at the end. No reports of what agents tell each other.
- Screens: nothing that looks like a form or is full of text; bottom sheets; grouped settings with search. Never the word "sync" in the apps. No second
  microphone while typing, no wallpaper colours.
- Changes show on other devices at once. Polling every few minutes is not acceptable.

## Questions the owner hasn't answered

- **Shamsi** in the apps besides Messenger: off by default with a switch, as there, or always on, as now? They said "default on other apps as well", which can be both.
- The old databases and stopped workers from before the one server: may they go? (Never without their yes.)
- The Assistant's lab page, with the recordings and keys saved there: keep or delete?
- Mail: "Add an account" in the side menu. Messenger: login codes go to the trash after a day (off by default). Dialer: the calls of another phone, although
  it promises now that calls stay on the phone. Calendar: the app's new month on the website too. Jobs: a sense of progress, and fewer questions. Don't build these before a yes.

## Planned

- Live updates (`SHARED.md` §13) for Mail, in place of its own `hub.ts`, then for Pills. The Durable Object's migration belongs to `workers/coco`.
- A notice, in every app, for features that need AI or Cloudflare's paid plan. Setting up Mail's sending and queue from Coco Cloud.
- Mail: `rememberFeature` for translation and search with AI; see whether it can show now.
- Jobs: [`jobs/TRACKER.md`](jobs/TRACKER.md), changes without internet and step 4.
- Calendar: birthdays and pills in its views without a server, through `core:handover`.
- F-Droid: Messenger waits for tests on a real phone; the Assistant's recipe category is a guess.
- Assistant: other apps' screens, memory, going on while another app is open. Somebody talking on and on nearby makes it pause again and again.
- Two comments still say Calendar where Coco Cloud rings: `SyncWorker.kt` of Pills and `workers/pills/src/push.ts`.

## Never tried for real

Say so when it comes up; tests or the simulator are all there is.

- Coco Cloud setting up or updating a server on a real Cloudflare account. A reminder that rings through Coco Cloud on a phone. With the old Coco Hub still
  installed a reminder may ring twice or go to only one of them, so the Hub has to go.
- Dialer: being the phone app, calls on the lock screen, two SIMs. No test covers the emergency shortcut (`isEmergency`).
- Mail: formatted mails and quotes through real Gmail, Outlook, Proton and IMAP; scrolling sideways in the phone's WebView.
- Messenger: one's own picture behind a chat. Jobs: handing an application over to a mail app.
- Assistant: a real call, ChatGPT lent by Coco Cloud, the speed test with TinyASR, echo on a loudspeaker.
- An installed app updated over the change of the first start.

## Good to know

- **Building here**: Gradle needs `-I central-mirror.init.gradle.kts --no-configuration-cache`, or Maven Central refuses. A new module needs a `consumer-rules.pro`. After a change in
  `core:ui` run every app's tests. Worker tests can time out beside an Android build: run them again alone.
- **Releases**: before saying that an app is released, check that its tag has the commit; runs wait for each other.
- **Deploying**: Cloudflare's "code 971" means too many calls and clears after minutes; the migration may be applied by then, and deploying again is safe. `/info` can show the
  old version for some seconds.
- **apksim**: it draws no WebViews (look at a mail's `wrapHtml` in Chromium), has no contacts and no phone-app question. A new container name each time; `--permissions grant` or
  `deny`. The debug apps take `http://localhost:<port>`, not 127.0.0.1. New local auth keys need new local databases.
- **Mail**: a mail's own inline `!important` beats our styles, so `wrapHtml` rewrites widths. Drafts are text and marks, the server makes the HTML. Never delete a draft's whole
  folder of files: that lost attachments.
- **Calendar**: the month shows only special things, small and round: shifts, birthdays, holidays, meetings with who and when. Pills and sleep don't belong there. A reminder looks like the app it is for.
- **Dialer**: recents above the keypad, the keypad one full-width panel with keys that aren't too tall (at most 76 dp), the number bar always there. Pasted numbers can have no-break spaces.
- **Jobs**: yes to almost every job, no limit on how many are prepared, whole lists, what is to submit at the very top. "Uncaught exception" in its tests' output comes from the fake AI.
- **Assistant**: AI is set only in Coco Cloud, never a sign-in in an app (the owner was clear). The app keeps no logs; look in logcat, tag "Coco". Ad blockers block file names like `gpt.js`. ChatGPT may refuse a token before its date; it is renewed once.
