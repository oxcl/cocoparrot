# Running the apps in apksim against local workers

For screens behind sign-in. Basics (install, run, drive) are in [`CLAUDE.md`](../CLAUDE.md). Everything below is local:
test user, test database, throw-away certificate.

1. **Auth worker** (`workers/auth`): `npm run -s keygen -- --dev-vars > .dev.vars` (git-ignored), then
   `npx wrangler d1 migrations apply coco-auth --local` and
   `npx wrangler dev --ip 127.0.0.1 --port 8787 --var ISSUER:http://127.0.0.1:8787 &`.
2. **Product worker**, e.g. `workers/birthday`: `npx wrangler d1 migrations apply <db> --local`, then
   `npx wrangler dev --ip 127.0.0.1 --port 8788 --inspector-port 9331 &` (the service binding to `coco-auth` is found
   through wrangler's dev registry).
   Mail redirects `http` to `https` under its own host name: add `--var BASE_URL:http://127.0.0.1:8788` to it.
   Mail for a domain account (a row in `accounts` with `provider='domain'`) can be put in with
   `POST /cdn-cgi/handler/email?from=…&to=…`, the raw message as the body.
   For Mail and Messenger also run `workers/ai` with its fake model, so that translation works without the provider:
   [`docs/ai/API.md`](ai/API.md), "Local development".
3. **Test user**: `curl -X POST localhost:8787/v1/setup -H 'Content-Type: application/json' -d '{"setupToken":"<SETUP_TOKEN from .dev.vars>","username":"tester","password":"<any long passphrase>"}'`.
4. **Run the app** (a debug build, which accepts `http://localhost`; Messenger's and Pills' are in
   `apps/<app>/build/outputs/apk/{full,foss}/debug/`) with `--permissions grant` after the image's name, so that
   notifications show in `docker logs sim`. On the sign-in screen tap **Change** in the **Server** row (a build without
   servers starts with the form), enter `http://localhost:8787` for the Coco account and `http://localhost:8788` for the
   app, tap **Use this server** (it asks both for `/health`), then sign in as `tester`.
   The debug build isn't shrunk. Before shipping a library with native code, also run a shrunk debug build (temporarily
   `isMinifyEnabled = true` and the release `proguardFiles` on `debug`): R8 can remove classes only native code uses.
5. **Release builds** only accept `https://`. Make a certificate for `127.0.0.1`
   (`openssl req -x509 -newkey rsa:2048 -nodes -keyout k.pem -out c.pem -days 2 -subj /CN=127.0.0.1 -addext subjectAltName=IP:127.0.0.1`),
   put it in a Java trust store (`keytool -importcert -noprompt -alias local -file c.pem -keystore ts.jks -storepass changeit`),
   run a small TLS reverse proxy (any: Python `ssl` + `http.server`, caddy…) in front of the two ports, and add
   `-e JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=/work/ts.jks -Djavax.net.ssl.trustStorePassword=changeit"` to the
   `docker run`.
6. **Coco Jobs**: run `workers/jobs` on 8788 (database `coco-jobs`), then fill it with made-up data:
   `node scripts/seed.mjs --jobs http://127.0.0.1:8788 --password "<the passphrase>"`. It needs an empty database and refuses any
   server but a local one. For notifications choose "Always connected".
7. Driving: a long press is `touch down X Y`, `wait 900`, `touch up X Y`; `appearance dark` and `fontscale 1.3`
   change the running app. WebView pages stay blank, so HTML mail can't be looked at here.
8. Stop `wrangler dev`, the proxy, the container and `dockerd` afterwards. The local databases live in the git-ignored
   `.wrangler/` folders.

## What apksim doesn't show: real Android

apksim lets calls through that a phone refuses for a missing permission, and has no microphone. Scheduled alarms
(`AlarmManager`) never went off in it, also not with `--realtime-clock`: test those by sending the scheduled intent
(`CocoAlarmsTest`). For anything that depends on
those (audio, network state, Bluetooth), run Google's emulator. Without `/dev/kvm` it is slow but works:

- `sdkmanager emulator "system-images;android-34;aosp_atd;x86_64"`, `avdmanager create avd`, then
  `ANDROID_I_WANT_MY_TCG=yes emulator -avd <name> -no-window -accel off -gpu swiftshader_indirect -no-snapshot` (boots in about
  5 minutes; `adb reverse` reaches local servers).
- Pages in a WebView can't be tested there: its renderer crashes without `/dev/kvm`. Render the same HTML in the
  pre-installed Chromium instead (it filters the root element's background, which phones don't).
- Compose screens are too slow to drive there. Start the code in question from a temporary activity in `src/debug` that only
  logs, in a shrunk build, and delete it afterwards.
