# Coco

One repository for the Coco suite: Android apps written in Kotlin, Cloudflare Workers backends, and one shared
account system, **Coco Auth**.

| Product | Android | Backend | Docs |
|---|---|---|---|
| Coco Mail | `android/apps/mail` | `workers/mail` (mail.cocoparrot.com) | `docs/mail/` |
| Coco Messenger | `android/apps/messenger` | `workers/messenger` (messenger.cocoparrot.com, alias sms.cocoparrot.com) | `docs/messenger/` |
| Coco Birthday | `android/apps/birthday` | `workers/birthday` (birthday.cocoparrot.com) | `docs/birthday/` |
| Coco Pills | `android/apps/pills` | `workers/pills` (pills.cocoparrot.com) | `docs/pills/` |
| Coco Calendar | `android/apps/calendar` | `workers/calendar` (calendar.cocoparrot.com) | `docs/calendar/` |
| Coco Assistant (by voice, on the user's ChatGPT plan) | `android/apps/assistant` | none, Coco Cloud lends it ChatGPT; `workers/assistant` (assistant.cocoparrot.com) is a lab | `docs/assistant/` |
| Coco Jobs | `android/apps/jobs` | `workers/jobs` (jobs.cocoparrot.com) | `docs/jobs/` |
| Coco Dialer (phone and contacts) | `android/apps/dialer` | `workers/dialer` (dialer.cocoparrot.com) | `docs/dialer/` |
| Coco Cloud (alarms, notifications and the Cloudflare sign-in for the others) | `android/apps/cloud` | `workers/push` (push.cocoparrot.com) | `docs/push/` |
| Coco Dictation (voice to text on the phone, for the others without internet) | `android/apps/dictation` | none | `android/README.md`, "Rust" |
| The way back from signing in at Cloudflare | – | `workers/login` (login.cocoparrot.com, only files) | `docs/OPEN.md` |
| Coco AI (translation, no app) | used by Messenger and Mail | `workers/ai` (service binding only, no URL) | `docs/ai/` |
| Coco Auth (one sign-in for every app) | `android/core/auth` | `workers/auth` (auth.cocoparrot.com) | `docs/auth/` |

> **A personal project, with open source.** Coco is built for its owner's own use, and the code is public so others can
> read it, learn from it and run it. It is not a service: the servers behind the owner's builds serve the owner only, and
> nobody else can sign up. To run Coco yourself, bring your own Cloudflare account (and, for Google push, your own
> Firebase project): [`docs/DEPLOY.md`](docs/DEPLOY.md), "Your own server". Claude is the sole developer and owns the
> code; its rules are in [`CLAUDE.md`](CLAUDE.md).
>
> Licensed under the [GNU GPL v3](LICENSE).

Start with [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md): the layout, why identity shares one database while product
data doesn't, how products talk to Coco Auth, and the Android module structure. The engines every app shares (items,
search, cache, notifications, sidebar) are described in [`docs/SHARED.md`](docs/SHARED.md).

## Layout

```
android/     one Gradle build: core/* modules shared by every app, apps/* one module per app
workers/     Cloudflare Workers: auth, mail, messenger, birthday, pills, calendar, assistant, jobs, dialer, push, ai
packages/    TypeScript shared by the workers: @coco/ai-sdk, @coco/auth-sdk, @coco/calendar, @coco/calendar-sdk, @coco/items, @coco/live, @coco/push, @coco/web-ui (the look
             of every web page), @coco/worker-kit
docs/        architecture and per-product API docs
design/      pictures of how the apps should look (the rules are in DESIGN.md)
```

## Backends

Node.js 22+, npm workspaces:

```bash
npm install
npm run typecheck        # every workspace
npm test                 # every workspace
npm run dev -w @coco/auth-worker        # or @coco/mail-worker / @coco/messenger-worker / @coco/birthday-worker / @coco/pills-worker / @coco/calendar-worker / @coco/jobs-worker / @coco/dialer-worker
```

Each worker deploys on its own (`npm run deploy -w <workspace>`). Product workers reach Coco Auth over a service
binding, so deploy `workers/auth` first. The full deploy, from zero: [`docs/DEPLOY.md`](docs/DEPLOY.md); worker details:
[`workers/README.md`](workers/README.md).

## Android

JDK 21 and the Android SDK (platform `android-37.2`, build-tools `37.0.0`):

```bash
cd android
./gradlew assembleDebug testDebugUnitTest     # every app and core module
```

See [`android/README.md`](android/README.md), which includes how to add a new app.

## Adding an app to the suite

1. `android/apps/<app>`: apply the convention plugins and depend on `core:*`. Sign-in, theme, drawer, lists,
   search, push and crash reporting come from core.
2. `workers/<app>`: depend on `@coco/auth-sdk`, `@coco/items`, `@coco/worker-kit` and, for web pages, `@coco/web-ui`, and
   bind `AUTH` to the Coco Auth service.
3. Give users access to the app in Coco Auth (`apps` on the user).
