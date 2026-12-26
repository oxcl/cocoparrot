# Coco Mail for Android

The mail app, `android/apps/mail`, a client of `workers/mail` ([`API.md`](API.md)). Modules, build and CI are described
in [`android/README.md`](../../android/README.md).

## What it does

- The first start is the shared one (`FirstStart.kt`, docs/OPEN.md §5). Without a server the app opens to why it needs one:
  it can't set one up itself yet.
- Sign in with the Coco account (app `mail`); the servers can be changed on the sign-in screen.
- Smart views across accounts, and each account's own folders, from the drawer. Lists, bodies and search hits are kept
  on the phone, so they open at once and offline.
- Read, star, archive, spam, trash, read or unread, one at a time or several (long-press), with Undo for ten seconds.
- A mail opens in its conversation (`ReadingScreen.kt`): the tapped one on screen, the others folded above and below it.
- Reply, reply all and forward (`Answers.kt`: with what they answer quoted, and the files); suggestions for addresses
  (`People.kt`); unsubscribe from mailing lists.
- Everything written is a draft, on the phone at once and then on the server (`Drafts.kt`). Sending can be taken back for
  ten seconds; without a connection the mail waits, and `OutboxWorker` sends it when there is one.
- The text is written in `RichEditor.kt`: bold, italic, underline, strikethrough, large text, links, images and lists, from
  the bar above the keyboard. It keeps plain text and marks on it (`RichText.kt`); the server makes the mail of them.
- What is answered or forwarded isn't in the text: it is the `quote` of the draft, a pill under it that opens.
- It can be the phone's mail app: `mailto:` links, "Send mail" in other apps, and sharing text and files to it.
- Connect Gmail, Outlook, Proton, IMAP and own domains; aliases. A new mail can go from any address of an own domain (the
  form asks which); the accounts and those addresses are kept on the phone, so that it can be written offline.
- Translation of mail and of notifications (`core:ai`).
- Live updates over `/ws` while the app is open.

## Notifications

Chosen after the first sign-in, and on the account page in Settings (docs/SHARED.md §5):

| Choice | How |
|---|---|
| Google push | FCM; only in the `full` build, and when the server has a Firebase key |
| Always connected | the app's own socket, `/api/device/push/socket`, in a foreground service |
| Check now and then | WorkManager, about every 15 minutes: `GET /api/device/new`, shown the same way as a push |

The server is told with `PUT /api/device/push` after sign-in, at each start and on change (`MailDelivery.kt`), and
`"none"` before signing out. While the app is on screen nothing buzzes.

## Builds

`full` (`coco-mail.apk`, application id `com.cocoparrot.cocomail`) and `foss` (`coco-mail-foss.apk`, the same id: no
Google code, no default servers).

    cd android
    ./gradlew :apps:mail:testDebugUnitTest :apps:mail:assembleDebug   # apps/mail/build/outputs/apk/<flavor>/debug/

## Dates and navigation

- **Calendars:** every date in the app (list rows, message header, the quoted "On … wrote:" line, Peek, an alias's last
  mail) goes through `CocoTime` with the user's calendar (`MailSettings.calendar`, picked in Settings → Dates). It shows
  the preferred calendar first and the other beside it ("Dec 17 · 26 Azar" / "26 Azar · Dec 17"); see
  `docs/SHARED.md` §7.
- **Bottom tabs:** Mail, Search and Folders (opens the drawer). Search highlights its tab and opens the field above the
  tabs with the keyboard up; Mail closes it.
