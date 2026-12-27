# Coco for everyone: local first, your own server, one build

> Being changed: one app, **Coco**, takes over the Cloudflare sign-in, notifications and alarms ([`coco/PLAN.md`](coco/PLAN.md)).

The owner's decision (December 2026): anyone can install a Coco app from F-Droid or GitHub and use it at once, without an
account. Who wants sync signs in with Cloudflare, and the app sets up a server on *their* account. Nobody uses the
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
- What needs a server says so where it is used, in one sentence, and offers to set it up. Settings has one row, **Sync**,
  in place of the account row while there is no account.

What can't be done without a server: Mail (it works on the mailboxes for you), and the assistants and CVs of Jobs. Mail
opens to a short explanation and the set-up; Jobs is a tracker of its own without them ([`jobs/TRACKER.md`](jobs/TRACKER.md)).

## 2. Your own server, set up by the app

`scripts/bundle-server.mjs` packs Coco Auth and the app's worker into the app; `core:cloud` puts them on the person's
Cloudflare account: databases, secrets, files, addresses (`*.workers.dev`), and the links between the workers of several
apps. It takes about 20 seconds. Tried against Cloudflare itself (`ServerSetupTrial`): new, second app, update, and an update
that fails, after which the database is put back.

- **It only touches what it made** (the worker's var `COCO_BUNDLE`), and a Coco deployed by hand, like the owner's, once its owner
  agrees to have it **taken over**: the same workers go on with their database, files, secrets and domains, so nothing is copied and
  everyone stays signed in. It refuses before anything changes when the worker uses another database or bucket, has a binding or a
  migration the app doesn't know, or isn't the server the app is signed in to. Offered under Account and sync, and when setting up.
- **Deploying by hand stays possible** on such a server: `keep_vars` in each `wrangler.jsonc` keeps the mark and the AI choice. The next
  version of an app then brings its own again, so push to `main` what you deploy. Never rename a migration.
- **No password.** Whoever may write to the database is the owner: the app adds a session there and uses it like any other.
  Coco Auth itself is unchanged. (Checking a password also takes more CPU time than the Free plan gives.)
- **Access to Cloudflare**: "Sign in with Cloudflare" (`CloudLogin`): OAuth with PKCE, no secret in the app and nothing to copy. The
  browser comes back to `https://login.cocoparrot.com/cloudflare` (`workers/login`, files only), which opens the app: Cloudflare takes no
  address of an app, an address on the phone itself hung in the owner's browser, and third-party apps may not use the way with a code
  that Wrangler has. That page is the one address of ours in the `foss` builds. One sign-in is
  enough for all apps on a phone: what renews it works once, so it stays in the app that signed in, and that one gives the others what
  Cloudflare accepts for the next hour or so (`PhoneLogins`, only to apps signed with the same key). An app that keeps files (R2) needs a
  sign-in that covers them, and the others then use that one too if theirs ends. Signing out of the app that signed in ends it for all; the
  next one that needs it asks. `CloudLogin.CLIENT` is Coco's public id there, registered on the owner's account
  (Manage Account → OAuth clients). Its scopes: Workers Edit, D1 Edit, R2 Edit, Account Settings Read. A client starts private, for members of that account only; for everybody else it has to be made
  public, which takes a logo and a website whose domain is verified, and can't be undone.
- **In an app**: `alias(libs.plugins.coco.server)` packs the bundle (it needs `npm ci` in the root; the worker has the app's folder name);
  `CloudSync.init(this, account, "<app>").check()` after `CocoAuth.init`; `SyncRow` in Settings instead of `CocoAccountRow`; `SyncScreen` as a
  page of its own; `CocoAccountScreen(…, what = "birthdays", ownServer = ownServer(CloudSync.shared))`, whose `onSignOut(remove)` ends with
  `CloudSync.shared.forget()`; `OtherAccountsData` when the data on the phone is another account's. CI then also releases the app when
  its worker changes.
- What it can't set up yet: queues and mail sending (Coco Mail), so Mail keeps the guide in `DEPLOY.md`.
- **Files (R2) are apart, because Cloudflare wants a card for them.** A bucket that `OPTIONAL_BUCKETS` in `scripts/bundle-server.mjs` names
  isn't made with the server: the person turns files on under Account and sync (`Onboarding.files` says what they are for and cost,
  `CloudSync.keepFiles` does it), and only then is the app let in to R2 at Cloudflare. The worker sees it by its binding, which is
  undefined without. A bucket that is bound stays so in every update, whether or not the app may use R2. Coco Jobs does this.
- **The Free plan** also has five cron triggers for the whole account and 10 ms of CPU time per request: a worker takes one trigger, and
  what computes for longer says that it needs Workers Paid.

## 3. Updates

- **The app**: installed from GitHub, it asks GitHub once a day for a newer release and says so: in About, and at the start once
  a week at most. The browser downloads it and Android asks before it installs. It can be turned off. Installed by a store
  (F-Droid, Google Play) or Obtainium, it leaves that to them (`core:update`).
- **The server**: every app brings the server it was tested with. After an update of the app, `ServerSetup.isOutdated` finds the
  older one and the app offers "Update your server", or does it by itself when the person allowed that. A server is never
  replaced by an older one; an app older than its server says that it needs an update.

## 4. Notifications: one app, Coco Push

The apps hold no push code of Google's and no connection of their own. They speak **UnifiedPush**, an open standard: a
*distributor* app on the phone receives for all of them. Coco Push is ours; ntfy and others work too.

- Coco Push has two ways: its own connection to the person's server (nothing to set up), or Google's push with the person's
  **own** Firebase project, whose settings it reads from the file they pick, while running. No one has to build an app.
- Alarms and reminders need none of this: they ring from the phone.

## 5. The first start

Every app starts the same way: `core:onboarding`. An app says what is its own (`Onboarding`) and puts its content into
`OnboardingGate`; Birthday is the example (`ui/FirstStart.kt`).

1. **Slides**: what the app is for, two to four pages with a picture that moves (`SlidePicture`, or a picture made of the app's
   own components), then **Get started**.
2. **The app's own steps** (`OwnStep`), such as becoming the phone's app for SMS.
3. **Permissions** on one page, each a card with its reason. Touching a card brings Android's question for it, and then it says
   "Allowed". Only what the app can't do without is `required`; Continue waits for that alone.
4. **As in another app?** What the person settled in one Coco app is offered here with one tap: their Cloudflare account, or the
   Coco account, and how notifications arrive (`PhoneSettings`: between apps with our signature only). Then a second app only
   asks for its own permissions.
5. **Sync**, with "Not now". A server of one's own, by Cloudflare for now; another provider would be another choice there.
6. **AI**, in apps that use it (`Onboarding.ai` says for what): Cloudflare's own models, any service that speaks OpenAI's protocol
   with one's own key, or none. The app sets up Coco AI on the person's account and tells it whom to ask, so all apps on that
   server have the same and only the first one asks (`CloudSync.setAi`; [`docs/ai/API.md`](ai/API.md), "Provider"). `coco.server`
   packs Coco AI by itself when the app's worker calls it.
7. **Notifications**, once there is a server they come from: Coco Push (with a button to get it; its `full` build also does
   one's own Firebase), another UnifiedPush app, a connection of the app's own, or none.

There is no app for accounts: Android lets no app install another without asking, so this is shared code in every app. All of it can
be changed on one page, `AccountPage(onboarding, …)`, the same in every app and opened from `SyncRow` in Settings: the account, the
server and its updates, AI, notifications. An app that was only updated doesn't greet; it goes on as before.

**Permissions after the first start.** Each is one `AppPermission`, kept as a value and used in both places
(`notificationPermission(why)` is the shared one for notifications):

- *Declined, and needed now*: `val import = rememberAccess(ForContacts) { … }`, called by the button. A sheet from below says why; OK
  brings Android's question, or its settings when Android no longer asks (after two refusals) or has only a page for it. Allowed,
  what was touched goes on by itself. Declined, nothing more happens until it is touched again.
- *New with an update*: add it to `Onboarding.permissions`. `OnboardingGate` asks for it once with the same sheet, one at a start.
- *Required and taken away*: `OnboardingGate` shows the page of the first start in front of the app until it is back.

## 6. One build

The flavors `full` and `foss` go away: one APK, without Google code and without the owner's addresses, for GitHub, F-Droid and
Google Play. Only Coco Push has a second one, with Google's push.

- **Order matters.** The owner's installed apps kept the addresses of the servers only in the build until 25 December 2026;
  since then they are stored with the session (`SecureTokenStore.keepServers`). The defaults may go only once the owner's phones
  have run such a version.
- **Our signature everywhere.** The apps recognise each other by their key (`CocoApps.isOurs`: reminders of Pills, Birthday and Jobs
  in Calendar, one tap sign-in). F-Droid signs with keys of its own unless it can build the same APK byte for byte, and
  then ships ours. So builds have to be reproducible.

## Where it stands

| | |
|---|---|
| Server addresses kept; no wipe for an ended session (core:auth) | done |
| Setting up and updating a server (core:cloud) | done |
| Screens: Sync, set-up, server update | done |
| The app says when there is a newer one (core:update) | done |
| Local first: Pills, Dialer, Calendar, Messenger | done |
| Local first, set-up, reminders without an account: Birthday | done, the example to follow |
| Coco Push, UnifiedPush (Messenger, Mail, Jobs, Pills) | done ([`docs/push/API.md`](push/API.md)); Calendar still needs the `unified` transport |
| Open without a wall: Mail, Jobs | done |
| First start and account page (`core:onboarding`): Birthday, Pills, Messenger, Jobs | done; sign-in and take-over work on the owner's account with Birthday; Messenger's and Jobs' not yet tried there |
| First start: Mail | done; setting up its server waits for core:cloud |
| First start: the others | their sessions |
| AI as a choice (`workers/ai`, the page, the settings) | done; not yet tried on a real Cloudflare account |
| One build, reproducible, F-Droid | last |
