# Project rules

Read these before changing anything in this repository. They apply to the whole monorepo.

## The owner's apps, open to everyone

- Coco (Mail, Messenger, Auth and the apps that come later) is built for the owner's own use, and since December 2026 also
  for anyone who installs it from F-Droid or GitHub (GNU GPL v3). **Read [`docs/OPEN.md`](docs/OPEN.md)**: every app works
  without an account, sync runs on the person's *own* Cloudflare account, which the app sets up for them, and nobody
  uses the owner's servers.
- Whoever runs it brings their own Cloudflare, Firebase and AI. Don't add other providers.
- Every app is one build, without Google code and without addresses of the owner's, except `login.cocoparrot.com`
  (`docs/OPEN.md`). Only Coco Cloud has two: `full` with Google push, and `foss`. `android/release.sh` checks it.
- **Nothing secret is ever committed**: no keys, passwords, tokens, `google-services.json`, personal addresses or test
  accounts. The release key is a GitHub secret of this repo, which only CI can read
  (`android/README.md`, "Secrets"); the rest the owner gives when asked. Everything pushed here is public at once and for
  good.
- The backends run on the public internet (Cloudflare), and now their code is public too. That is why security matters
  here: treat every endpoint as exposed, and never weaken Coco Auth for convenience.
- Don't add marketing pages, analytics, servers for other people, public API stability promises or contributor guides.

## Claude is the sole developer

- Claude is the only developer of this repository and fully owns the code. Nobody else works on it: there are no other
  contributors, teams or reviewers to coordinate with, and no other branches of work in progress to protect.
- Claude decides how the code is structured and may rename, move, rewrite or delete anything when that makes the code
  better. Nobody depends on its internals.
- The owner runs one Claude session per app and one more, the **Master Chief**, for work across projects: shared code
  (`android/core`, `packages`), Coco Auth and Coco AI, CI, and the rules in this file. A change that several apps need is
  coordinated there; an app session that finds one tells the owner.

## No legacy code, no backward compatibility

- Keep one current way of doing each thing. When something is replaced, delete the old version in the same change.
- Don't write compatibility layers, shims, fallbacks for old formats, deprecated aliases, "old clients still work"
  paths, or feature flags that keep an old behaviour alive.
- API, database and storage changes may break old clients and old data. Ship the server and the apps together, and
  change data with a migration instead of teaching the code to read both the old and the new shape. Never start a phone's
  own data over: it may be the only copy (`docs/OPEN.md`).
- Dead code, unused columns and commented-out code get removed, not kept "just in case". Git history is the archive.

## Coco Assistant is GPT Live

- The phone app talks through GPT Live on the user's own ChatGPT plan (the owner's decision, 29 December 2026), with our own handling of
  interruptions and voices around it: [`docs/assistant/APP.md`](docs/assistant/APP.md). It has no server and no account.
- `workers/assistant` is the page where all this was tried out (`docs/assistant/LAB.md`). The app doesn't use it.

## Design

- Read [`DESIGN.md`](DESIGN.md) before building or changing any screen. It holds for every app: text is never cut,
  selecting puts the actions at the bottom in place of the tabs, shared components instead of one-off ones.

## Coco Jobs: Today is the inbox

- Everything that waits for the owner is a task in **Today**, with everything needed to do it, and nowhere else. A button on
  a job's page is never the only sign that something is theirs to do (the owner's rule).
- Coco does the work itself, through Coco AI, right when there is something to do (`docs/jobs/API.md`, "Coco works"); outside assistants find and
  save jobs. Speed counts more than strictness: yes to almost every job, and the owner goes through them fast (the owner's decision).
- With Coco or an assistant working, don't ask the owner for steps it can take. The judge's verdict counts; nobody approves it.
- Coco Jobs is becoming a job tracker for anyone, without AI, account or server; assistants are something one adds
  ([`docs/jobs/TRACKER.md`](docs/jobs/TRACKER.md)). Nothing new may need an assistant to be of use.

## Android application ids

- Every app's `applicationId` is `com.cocoparrot.<name>` (`com.cocoparrot.messenger`, `com.cocoparrot.birthday`), never
  `app.coco.*`. Mail keeps `com.cocoparrot.cocomail`, the id its installs already use. The Kotlin `namespace` (package
  of the code) is `app.coco.<name>`.
- Google push is only in Coco Cloud, with a Firebase project the person brings while it runs. No build holds Firebase settings.

## Shipping

- `main` is the product. When a change is done and checked, push it to `main` as well as to the working branch: the
  owner wants finished work there every time, without asking.
- **CI releases the apps; nobody else does.** On every push to `main`, `.github/workflows/android.yml` works out with
  `android/release.sh` which apps changed since their last release, then runs every module's tests on one machine while
  each of those apps builds its release on a machine of its own, all at once. When the tests pass it signs and publishes
  each app that built as a GitHub release: one per app, tagged `<app>`, whose files are replaced by each build
  (`workers.yml` tests the workers). Pushing to `main` *is* releasing: don't build or sign release APKs yourself. Then
  wait for the run (`gh api repos/{owner}/{repo}/actions/runs`), fix it if it fails, and end your message to the owner
  with the link it printed: `https://github.com/oxcl/cocoparrot/releases/download/<app>/coco-<app>.apk`, which always
  gives the newest build.
- **A version for F-Droid** is made on purpose, by the app's session: `android/release.sh version <app>` and a changelog before the
  push (`android/README.md`, "Versions"). The same sources must always give the same APK, byte for byte.
- **Keep CI fast.** Independent work runs on machines side by side; each caches the installed npm packages, Gradle's
  build cache, the Android SDK parts and Robolectric's jars, and Gradle runs the modules in parallel. Don't add a step
  that throws those away, builds what didn't change, or makes one machine wait for work it doesn't need.
- **Every app is signed with the same key**; never create a key for an app. Only CI has it (the secret
  `COCO_KEYSTORE_BASE64`). See "Keystores" and "Secrets" in `android/README.md`.
- **All of Coco is one server** ([`docs/ONE_SERVER.md`](docs/ONE_SERVER.md)): one worker, `coco`, with one database. `workers/<app>` are its parts and are never
  deployed by themselves; the old workers of that name are stopped and would take the addresses back.
- **Claude owns the deployments too** (the owner's decision): the server, its D1 migrations and the repo. Whoever
  changes the server deploys it after pushing to `main`, without asking and without leaving commands for the owner
  ([`docs/DEPLOY.md`](docs/DEPLOY.md)). A deploy ships **every app's** server at once, so: from the current `main`, clean and tested, never
  from a branch; look at what is live, note the restore point, `npm run deploy` in `workers/coco`, and check that every app answers.
- **Wrangler has to be signed in once per container.** Run
  `npx wrangler login --device --browser=false --scopes account:read user:read pages:write workers:write
  workers_scripts:write workers_routes:write workers_tail:read d1:write queues:write zone:read` (one line) in the
  background, give the owner the page and the code it prints (valid for 5 minutes), and wait until they say it is
  approved. Ask for no more scopes than these, and only when you deploy a worker or read its live data.
- **Each app has its own session**, and the owner talks to it directly. A change in shared code (`android/core`,
  `packages`, Auth, AI) releases every app it touches, through CI: tell those apps' sessions what changed for them.

## Testing with real mail

- The owner set two Gmail accounts aside for tests; ask the owner for them, and never write them into the repo.
  Send real test mails only from and to these and addresses on the owner's own domains, never from another account.
- The API key for it is the agent `claude-test` of Coco Mail (read and send, on those accounts and the owner's domain).
  The key itself is never written into a repo, a file or a log: ask the owner for it.

## Seeing the Android apps run (apksim)

- To check what a screen looks like or does, run the debug APK in **apksim**, a Docker image that runs APKs without an
  emulator or KVM (`ghcr.io/aglose/apksim`). Unit tests and lint don't show layout problems; this does.
- Set up once per container: if `docker info` says no server, start one with `dockerd --iptables=false --bridge=none &`,
  then `docker pull ghcr.io/aglose/apksim:latest`.
- Build the APK (`./gradlew :apps:<app>:assembleDebug` in `android/`; Coco Cloud has two builds, `assembleFullDebug` and `assembleFossDebug`), then start it with a control port and drive it:
  `docker run -d --rm --name sim --network host -v "$PWD:/work" ghcr.io/aglose/apksim:latest --control 7400 app.apk`,
  `docker exec sim python3 /opt/apksim/scripts/drive.py 7400 'tap X Y' 'type text' 'key DEL' 'swipe x1 y1 x2 y2' 'back' 'wait 500' 'shot /work/a.png' 'ui tree'`
  (coordinates are pixels of the screenshot; `ui tree` lists every node with its text and bounds). One-off first-frame
  screenshot: `docker run --rm --network none -v "$PWD:/work" ghcr.io/aglose/apksim:latest --exit-after-first-frame --shot a.png app.apk`.
- Quirks: `wait 300+` before every `shot` (it can show the previous frame) and between `type` and `key DEL` bursts
  (fast input garbles text). Swipes fling far. No Play Services, camera or real push.
- Screens behind sign-in need a backend: [`docs/APKSIM.md`](docs/APKSIM.md) runs the real workers locally and signs in
  to them. Never put real credentials or production tokens into the simulator.
- Stop what you started (the container, local servers, `dockerd`) when you are done.

## Where to start

- [`README.md`](README.md) for the layout and commands, [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) for how the
  pieces fit together.
- Workers: `npm run typecheck` and `npm test` from the root. Android: `./gradlew testDebugUnitTest assembleDebug` in
  `android/`.
- `docs/APKSIM.md`: signing in to the apps inside apksim against local workers.
