# Coco for everyone: local first, your own server, one build

> Planned next: one server for all apps ([`ONE_SERVER.md`](ONE_SERVER.md)).
>
> One app, **Coco Cloud**, holds the Cloudflare sign-in and the AI choice, receives notifications and rings for the others
> ([`coco/PLAN.md`](coco/PLAN.md)).

The owner's decision (December 2026): anyone can install a Coco app from F-Droid or GitHub and use it at once, without an
account. Who wants a server gets the app Coco Cloud, signs in with Cloudflare there, and the app sets up a server on *their* account. Nobody uses the
owner's servers. The Master Chief session holds this plan; an app's own session does the work in its app.

## 1. Without an account

An app opens to its content. No sign-in wall, no question about servers, no empty screen that says "sign in".

- **The phone's data is the data.** It is written to the phone first, always, with ids made there, and sent afterwards.
- **Nothing is deleted because nobody is signed in.** Three cases, which look alike but aren't:

  | `AccountState` | Meaning | The data on the phone |
  |---|---|---|
  | `SignedOut(ended = null)` | never signed in, or signed out | kept; the app works with it alone |
  | `SignedOut(ended)` | the server ended the session | kept, unsent changes too; one quiet line offers to sign in again |
  | `SignedIn` | | synced |

  So `account.state` never triggers a deletion (it says `SignedOut` at every start of an app without an account).
- **Signing out asks**: "Keep on this phone" (what is there becomes data without an account) or "Remove from this phone".
- **Signing in brings it along.** Data without an account is sent up as new. Data of *another* account isn't: when the
  server address or the user id differs from the one the data belongs to, the app asks as above first (the first user of every
  self-made server is id 1, so the id alone says nothing).
- **The first sync pulls everything before it sends anything.** The same thing entered by hand on two phones has two ids: join
  what is plainly the same (Pills does), or it is there twice.
- What has to run without a connection, such as handing reminders to Calendar, can't be in a worker that waits for one.
- **A database that holds the only copy is never dropped**: `AndroidSqlDb(…, upgrades = mapOf(2 to listOf("ALTER …")))`. Without
  `upgrades` it is a cache.
- What needs a server says so where it is used, in one sentence, and offers to set it up. Settings has one row, **Coco Cloud**,
  in place of the account row while there is no account.

What can't be done without a server: Mail (it works on the mailboxes for you), and the assistants and CVs of Jobs. Mail
opens to a short explanation and the set-up; Jobs is a tracker of its own without them ([`jobs/TRACKER.md`](jobs/TRACKER.md)).

## 2. Your own server, set up by Coco Cloud

One server for all Coco apps ([`ONE_SERVER.md`](ONE_SERVER.md)). **Coco Cloud alone** installs, updates and sets it (`app.coco.cloud.server` in `apps/cloud`); no
other app carries server code or knows Cloudflare. They are signed in by Coco Cloud, or by the person with the server's address and a password.

- **The download**: `scripts/bundle-server.mjs` packs `workers/coco` into one file, `android/release.sh` signs it with the key the apps are signed with, and
  CI publishes it as the releases `server` (always the newest) and `server-v<version>` whenever `workers/` or `packages/` change. `ServerBundle.open` checks the
  signature before it unpacks anything; a server is never replaced by an older one.
- **Setting it up** (`ServerSetup`): one worker and one D1 database, both called `coco`, secrets made up on the phone, an address at `*.workers.dev`. A server that is
  already there goes on with its database, files, secrets, settings, addresses and whatever else it is bound to (a queue, sending mail), whoever put it there.
- **Updates** come by themselves, unless that is turned off under Server. What Cloudflare refuses, or what answers only errors afterwards, is put back: the worker's
  version before, and the database to where it was (D1 Time Travel).
- **Deploying by hand stays possible**: `keep_vars` in `workers/coco/wrangler.jsonc`, and the migrations are counted the way Wrangler does. Give it `ADDRESS`,
  `HOSTS` and a `VERSION` (the release's number: minutes since 1970 less 29,000,000; without it Coco Cloud takes it for older than any release). Never rename a migration.
- **No password.** Whoever may write to the database is the owner: Coco Cloud adds a session there and uses it like any other.
  Coco Auth itself is unchanged. (Checking a password also takes more CPU time than the Free plan gives.)
- **The other apps** (`core:cloud`) ask Coco Cloud over `CloudProvider`, which answers only apps with our signature: it turns the app on if it is off, and gives its
  address and a code that signs it in once. The session ends when Coco Cloud's does. The sign-in at Cloudflare never leaves Coco Cloud.
- **"Sign in with Cloudflare"** (`CloudLogin` in `apps/cloud`): OAuth with PKCE, no secret in the app and nothing to copy. The browser
  comes back to `https://login.cocoparrot.com/cloudflare` (`workers/login`, files only), which opens Coco Cloud: Cloudflare takes no address
  of an app, an address on the phone itself hung in the owner's browser, and third-party apps may not use the way with a code that
  Wrangler has. That page is the one address of ours in the apps. `CloudLogin.CLIENT` is its public id there,
  registered on the owner's account (Manage Account → OAuth clients). Its scopes: Workers Edit, D1 Edit, R2 Edit, Account Settings Read. A client starts private, for members of that account only; for everybody else it has to be made
  public, which takes a logo and a website whose domain is verified, and can't be undone.
- **In an app**: `CloudSync.init(this, account).check()` after `CocoAuth.init`; `CloudRow` in Settings instead of `CocoAccountRow`; `CloudScreen` as a
  page of its own; `CocoAccountScreen(…, what = "birthdays", ownServer = ownServer(CloudSync.shared))`, whose `onSignOut(remove)` ends with
  `CloudSync.shared.forget()`; `OtherAccountsData` when the data on the phone is another account's. `CloudSync.state` has what the server says about
  itself (`GET /info`): which AI works and whether there is a place for files.
- **Refused by the server**: every request says which app and version it is (`Coco-App`). `426 app_too_old` and `404 app_off` are shown by `OnboardingGate`, the same in
  every app: the page to update, or the way to turn the app on.
- What it can't set up yet: Mail's queue and sending from a domain of one's own ([`DEPLOY.md`](DEPLOY.md)).
- **Files (R2) are apart, because Cloudflare wants a card for them**: a switch under Server in Coco Cloud. Turned off, the bucket stays, and its name is remembered
  on the server. The worker sees a bucket by its binding, which is undefined without.
- **The Free plan** also has five cron triggers for the whole account, of which the server takes one, and 10 ms of CPU time per request: what computes for longer
  says that it needs Workers Paid.

## 3. Updates

- **The app**: installed from GitHub, it asks GitHub once a day for a newer release and says so: in About, and at the start once
  a week at most. The browser downloads it and Android asks before it installs. It can be turned off. Installed by a store
  (F-Droid, Google Play) or Obtainium, it leaves that to them (`core:update`).
- **The server**: every app brings the server it was tested with. After an update of the app, `ServerSetup.isOutdated` finds the
  older one and the app offers "Update your server", or does it by itself when the person allowed that. A server is never
  replaced by an older one; an app older than its server says that it needs an update.

## 4. Notifications: one app, Coco Cloud

The apps hold no push code of Google's and no connection of their own. They speak **UnifiedPush**, an open standard: a
*distributor* app on the phone receives for all of them. Coco Cloud is ours; ntfy and others work too.

- It has two ways: its own connection to the person's server (nothing to set up), or Google's push with the person's
  **own** Firebase project, whose settings it reads from the file they pick, while running. No one has to build an app.
- Alarms and reminders need none of this: Coco Cloud rings them from the phone, without a server.

## 5. The first start

Every app starts the same way: `core:onboarding`. An app says what is its own (`Onboarding`) and puts its content into
`OnboardingGate`; Birthday is the example (`ui/FirstStart.kt`).

1. **Slides**: what the app is for, a few pages with a picture that moves (`SlidePicture`, or better the app itself at work: its own components with invented content in a `SlidePreview`, as Messenger does in
   `ui/Introduction.kt`), then **Get started**.
2. **The app's own steps** (`OwnStep`), such as becoming the phone's app for SMS.
3. **Permissions** on one page, each a card with its reason. Touching a card brings Android's question for it, and then it says
   "Allowed". Only what the app can't do without is `required`; Continue waits for that alone.
4. **Coco Cloud** (`CloudScreen`), with "Not now". It isn't called sync: the page shows what the app can do with it (`Onboarding.gains`, written by
   the app), and that the server is one's own. With Coco Cloud signed in on the phone the button is "Continue as …" (`CocoCloud.name`) and does it all;
   without Coco Cloud a sheet says what it is for (`GetCloudSheet`). "I have a
   server already" signs in to one that somebody set up, without Coco Cloud.
5. **Notifications**, once there is a server they come from. An app uses Coco Cloud without asking once that is signed in to a server (`CocoCloud.receives`). Else: Coco Cloud (its `full`
   build also does one's own Firebase), another UnifiedPush app, a connection of the app's own, or none.

**AI is chosen in Coco Cloud**, once for all apps on the server: after the server was set up, and later under AI there or on the server's own pages.
For reading and writing: Cloudflare's own models, the person's ChatGPT plan, any service that speaks OpenAI's protocol,
or none. For voice to text the same choices apart (`AiPart`); until it is chosen it goes with the
first, and is off when that is a service of one's own. For web search: ChatGPT, Exa or TinyFish (with a key), or nobody; until it is
chosen ChatGPT does it where it answers in text. For decisions (yes or no, as the spam filter asks): Cloudflare's model, Jev and others at
OpenRouter, a service of one's own, the language model for reading and writing, or nobody; until it is chosen it is Cloudflare's, unless there is no AI. For live conversation (Coco Assistant): ChatGPT with GPT Live, or nobody; until it is chosen it is on once ChatGPT is signed in. The server keeps the choice (`PUT /cloud/api/v1/ai/<part>`), tries a new service before it says yes, and ChatGPT's login is put on it as the secret `CHATGPT_LOGIN` ([`docs/ai/API.md`](ai/API.md),
"Provider"). An app only says what AI does in it (`Onboarding.ai`), and its account page shows whether it works and opens Coco Cloud's page.

All of it can
be changed on one page, `AccountPage(onboarding, …)`, the same in every app and opened from `CloudRow` in Settings: the account, the
server and its updates, notifications, and what is chosen for AI, with the way to Coco Cloud. An app that was only updated doesn't greet; it goes on as before.

**Permissions after the first start.** Each is one `AppPermission`, kept as a value and used in both places
(`notificationPermission(why)` is the shared one for notifications):

- *Declined, and needed now*: `val import = rememberAccess(ForContacts) { … }`, called by the button. A sheet from below says why; OK
  brings Android's question, or its settings when Android no longer asks (after two refusals) or has only a page for it. Allowed,
  what was touched goes on by itself. Declined, nothing more happens until it is touched again.
- *New with an update*: add it to `Onboarding.permissions`. `OnboardingGate` asks for it once with the same sheet, one at a start.
- *Required and taken away*: `OnboardingGate` shows the page of the first start in front of the app until it is back.

**What needs a server or AI** is shown whether it is set up or not, and introduces itself when it is touched: `Feature` and
`rememberFeature` in `core:onboarding`, Messenger is the example (`ui/Features.kt`).

- `val translate = rememberFeature(Translating, onSetUp = { backStack.add(SetUp) }) { translation.translate() }`, called by the button.
  All there: it just goes. Else a sheet with a small demo, what it is, what is missing, **Set up Coco Cloud** (**Install Coco Cloud** when that is missing, or **Choose an AI**, which
  opens Coco Cloud) and "Not now". Once it is set up, what was touched goes on by itself.
- `Feature(title, text, ai = AiPart.Text) { demo }`; without `ai` it needs only the server. `translationFeature` and `aiSearchFeature`
  are there for the apps that have these, `FromTo` is a ready demo.
- `SetUpPage(onboarding, onClose = back)` is the page `onSetUp` opens, a destination of its own.
- On a server that was set up by hand the app can't see whether AI is on; there the server's answer says so.

## 6. One build

One APK per app, without Google code and without the owner's addresses, for GitHub, F-Droid and Google Play. Only Coco Cloud has a
second one, with Google's push.

- **Our signature everywhere.** The apps recognise each other by their key (`CocoApps.isOurs`: reminders of all apps
  in Coco Cloud, one tap sign-in). F-Droid signs with keys of its own unless it can build the same APK byte for byte, and
  then ships ours. So builds have to be reproducible.

## Where it stands

| | |
|---|---|
| No wipe for an ended session (core:auth) | done |
| Setting up and updating the server (Coco Cloud) | done |
| Screens: Sync, set-up, server update | done |
| The app says when there is a newer one (core:update) | done |
| Local first: Pills, Dialer, Calendar, Messenger | done |
| Local first, set-up, reminders without an account: Birthday | done, the example to follow |
| Coco Cloud as the receiver, UnifiedPush (Messenger, Mail, Jobs, Pills) | done ([`docs/push/API.md`](push/API.md)) |
| Open without a wall: Mail, Jobs | done |
| First start and account page (`core:onboarding`): Birthday, Pills, Messenger, Jobs | done; sign-in and take-over work on the owner's account with Birthday; Messenger's and Jobs' not yet tried there |
| First start: Mail | done |
| First start: the others | their sessions |
| AI as a choice (`workers/ai`, the page, the settings) | done; not yet tried on a real Cloudflare account |
| Voice to text (`core:voice`, `apps/dictation`, `/transcribe`) | done; Coco Dictation not yet tried on a real phone |
| One build | done |
| Reproducible builds, a version for everybody (android/README.md, "Versions") | done |
| F-Droid | the store pages (each app's session), then a merge request to fdroiddata per app, which the owner sends |
