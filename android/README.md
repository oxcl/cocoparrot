# Coco Android

One Gradle build for every Coco Android app. The apps are thin; everything two apps would otherwise copy lives in
`core/`. Architecture and contracts: [`../docs/ARCHITECTURE.md`](../docs/ARCHITECTURE.md) (§3 Coco Auth, §5 Android).

```
android/
├── build-logic/                 convention plugins (the only place SDK levels, JVM target, R8 and signing are set)
├── gradle/libs.versions.toml    the only version catalog
├── core/
│   ├── common/    app.coco.core.common   plain Kotlin + Android helpers, no UI
│   ├── model/     app.coco.core.model    DTOs every app shares
│   ├── items/     app.coco.core.items    the item model, text folding, query syntax (docs/SHARED.md §1-2)
│   ├── calendar/  app.coco.core.calendar Gregorian and Shamsi dates, conversion, yearly dates (docs/SHARED.md §7)
│   ├── store/     app.coco.core.store    the on-device cache: SQLite + FTS4 (docs/SHARED.md §4)
│   ├── search/    app.coco.core.search   the search tier ladder and HTTP search client (docs/SHARED.md §3)
│   ├── network/   app.coco.core.network  Ktor client factory, JSON, errors, WebSocket
│   ├── auth/      app.coco.core.auth     Coco Auth client, token storage and refresh, sign-in UI
│   ├── ai/        app.coco.core.ai       translation: client, detection, preferences, the translate bar
│   ├── ui/        app.coco.core.ui       theme and shared Compose components
│   ├── cloud/     app.coco.core.cloud    a server on the person's own Cloudflare account (docs/OPEN.md)
│   ├── alarm/     app.coco.core.alarm    alarms: notification, nag or full screen, snooze, ringing again
│   ├── reminders/ app.coco.core.reminders  reminders in Coco Calendar for the other apps on the phone, offline
│   ├── push/        app.coco.core.push         how notifications arrive (transports), dispatch, notification helpers
│   ├── push-fcm/    app.coco.core.push.fcm     transport: Google push. The only module with Google code
│   ├── push-unified/ app.coco.core.push.unified transport: another app receives (Coco Push, ntfy…)
│   ├── onboarding/  app.coco.core.onboarding   the first start of every app (docs/OPEN.md §5)
│   └── push-socket/ app.coco.core.push.socket  transport: the app's own, always open connection
└── apps/
    ├── mail/        Coco Mail       namespace app.coco.mail, applicationId com.cocoparrot.cocomail, minSdk 28
    ├── messenger/   Coco Messenger  namespace app.coco.messenger, applicationId com.cocoparrot.messenger, minSdk 29 (SMS role APIs)
    ├── dialer/      Coco Dialer     namespace app.coco.dialer, applicationId com.cocoparrot.dialer, minSdk 29
    ├── birthday/    Coco Birthday   namespace app.coco.birthday, applicationId com.cocoparrot.birthday, minSdk 28
    ├── pills/       Coco Pills      namespace app.coco.pills, applicationId com.cocoparrot.pills, minSdk 28
    ├── calendar/    Coco Calendar   namespace app.coco.calendar, applicationId com.cocoparrot.calendar, minSdk 28
    ├── assistant/   Coco Assistant  namespace app.coco.assistant, applicationId com.cocoparrot.assistant, minSdk 29
    └── jobs/        Coco Jobs       namespace app.coco.jobs, applicationId com.cocoparrot.jobs, minSdk 29
```

Toolchain: AGP 9.5 (built-in Kotlin), Kotlin 2.5, Gradle 9.9, compile/target SDK 37.2, JDK 21 to build (bytecode 17).

## What belongs where

| Module | Holds | Must not hold |
|---|---|---|
| `core:common` | `KeyValueStore` (+ property delegates, in-memory fake), `CocoTime` (list/detail timestamps), `OneTimeCode` (verification-code detection), `TextCleanup` (HTML to text, snippets), `CrashReporter`, `CocoApps.isOurs` (is another app signed with our key), `InstallationId` (the stable per-phone id sent when registering for push) | Compose, Ktor |
| `core:model` | Server-defined sidebar (`SidebarResponse`, groups, views, lines, tiers), lenient serializers | Anything one app alone sends |
| `core:items` | `CocoItem`, `SearchResponse`, `ItemAction`, `TextFold` (folding, highlights), `CocoQuery` (query syntax), `ItemText` + `CocoQuery.matches` (what an item is matched on, on the phone) | Android UI, network |
| `core:calendar` | `Cal` (convert, leap years, month lengths, `nextOccurrence`, month names, `reanchor`), `Calendar`, `CalDate` | nothing |
| `core:handover` | What an app needs to have its reminders rung by Coco Calendar (`docs/SHARED.md` §12): `CalendarReminders`, `ReminderSource`, `ReminderAppProvider`, `CalendarBanner`, the calls between the two apps (`AppLink`), and `AlarmRule` with `AlarmStylePicker` and `AlarmNumberFields` (snooze, repeats) | The ringing itself (`core:alarm`) |
| `core:cloud` | Setting up and updating Coco Auth and an app's worker on the person's own Cloudflare account (`ServerSetup`, docs/OPEN.md) from the bundles `scripts/bundle-server.mjs` makes, and signing its owner in; `CloudSync`, `SyncRow` and `SyncScreen` are what an app uses | Screens |
| `core:update` | Looking on GitHub once a day for a newer build (`NewVersionDialog`, `AboutSection`); not when a store installed the app | Screens |
| `core:alarm` | `CocoAlarms` (what rings, the one exact alarm, channels, receivers, snooze and dismiss), `AlarmPlanner`, `AlarmSource` (what an app provides), `SqlAlarmStates`, `CocoAlarmActivity`, `AskAlarmPermissions`, `AlarmBanner`, `AlarmSetupActivity`, `AlarmSettingsSection`; its manifest brings the permissions, receivers and activities. Only Calendar has it | What is due, how it is shown and what its buttons do: that is the app's `AlarmSource` |
| `core:reminders` | `CalendarReminders` (add, done, delete a reminder in the Coco Calendar app on this phone, without internet), the names both sides use | Alarms or storage: Calendar keeps the reminders and rings |
| `core:ai` | Translation: `TranslateClient` (the product's `/translate` route), `LanguageDetector`, `TranslationPrefs` (target language, always/never rules per language and per contact), `ConversationTranslation` + `TranslateBar` (the Chrome-style bar), `TranslationSettingsSection`, `PushTranslation` (notifications are translated wherever an "always" rule matches) | network, items, ui |
| `core:store` | `CocoStore` (items with full bodies, list orders, small JSON values; FTS4 search; eviction by size), `SqlDb` (`AndroidSqlDb`; JVM tests use `src/testShared` `JdbcSqlDb`) | What an app's lists mean |
| `core:search` | `CocoSearch` (tiers device → index → upstream → agent on `AppendOnlySearch`), `SearchTiers`, `SearchClient` (`GET …/search`) | Screens |
| `core:network` | `CocoHttp.client(...)` (base URL re-read per request, bearer from a `BearerTokenProvider`, one retry after 401, non-2xx becomes `ApiException`), `CocoJson`, `pathSegment`, `liveTextFrames` (reconnecting WebSocket) | Auth logic, endpoints |
| `core:auth` | `AuthApi`, `CocoAccount` (state, 2-step sign-in, refresh, sign-out), `SecureTokenStore` + `KeystoreTokenCipher`, `ServerUrlRule`, `PhoneSignIn` (one tap when another Coco app is signed in), `CocoSignInScreen` (with the server row and form; `ServerCheck` asks both servers for `/health` before they are kept), `CocoAccountRow` and `CocoAccountScreen` (who is signed in, and the account's own page), backup and network-security rules | Product endpoints |
| `core:ui` | `CocoTheme(brand)`, `CocoIcons`, list rows (`CocoListRow`), paged lists, form parts (chips, stepper, step progress, time picker), notices, search bars, swipe actions, server drawer + `SidebarController` (selected view, offline copy, refresh), settings scaffolds, `NotificationSetupScreen`, `NotificationSettingsSection` + `PushRequestPrompt` (how notifications arrive), crash dialog, `CocoPeekActivity` (the one Peek card: header, reply, action bar), prompt screen | Strings or behaviour of one app |
| `core:push` | `CocoPush` (the transports of this build, the person's choice, `init`/`sync`/`start`/`signedOut`), `PushTransport`, `NoPush`, `PushRegistrar` (what the server was told), `PushPayload` (kind=item/sync/notice), `PushHandler`, `PushFollowUp` (what follows a notification), `CocoNotifier` (one notification per thread, buttons), `CocoActions` + `CocoActionReceiver` (every action of notifications and Peek) | What an action does on the server: that is the app's `ItemActions`. Any Google code |
| `core:push-fcm`, `core:push-socket`, `core:push-unified` | One `PushTransport` each, with its manifest entries | Anything about a message's meaning |
| `apps/<app>` | Its brand (`CocoBrand`), endpoints (`XxxApi`), screens, push meaning, settings rows, manifest components | Copies of anything above |

Rule of thumb: when a second app needs something an app has, move it to `core` and parameterise it. Do not copy it.

## Build and test

```sh
cd android
export ANDROID_HOME=/path/to/sdk          # or sdk.dir in local.properties
./gradlew assembleDebug assembleRelease testDebugUnitTest   # every app
./gradlew lint                                              # 0 errors expected
./gradlew :apps:mail:installDebug                           # one app on a device
./gradlew :core:auth:testDebugUnitTest                      # one module's tests
```

Release APKs: `apps/<app>/build/outputs/apk/release/<app>-release.apk` (R8-shrunk, signed with the shared debug
key unless `release.sh` signs them). Mail, Messenger, Jobs, Birthday, Pills and Coco Dialer have two flavors, in `apk/full/release` and `apk/foss/release`: `full` has Google push (not in Birthday and Coco Dialer, which have none) and the
owner's servers, `foss` has no Google code and no servers (they are entered at sign-in), for F-Droid. Their variants are
`assembleFullDebug`, `testFossDebugUnitTest`…; `testDebugUnitTest` runs both flavors' tests. That the foss builds have no
Google code is checked by their tests; to see it,
`./gradlew :apps:mail:dependencies --configuration fossReleaseRuntimeClasspath`. `coco.firebase` gives Google
push to a flavor named `full`, or to the whole app when it has none. The core modules ship consumer R8 rules (`core/*/consumer-rules.pro`) for kotlinx.serialization, Ktor and
OkHttp, so an app's `proguard-rules.pro` stays nearly empty.

Live test against real servers (skipped unless set): `COCO_AUTH_URL`, `COCOMAIL_URL`, `COCOMAIL_USER`,
`COCOMAIL_PASS` then `./gradlew :apps:mail:testDebugUnitTest`.

## Adding an app

Example: Coco Docs.

1. `settings.gradle.kts`: add `":apps:docs"` to the `include(...)` of apps.
2. `apps/docs/build.gradle.kts`:
   ```kotlin
   plugins {
     alias(libs.plugins.coco.android.application)
     alias(libs.plugins.coco.android.compose)
   }
   android {
     namespace = "app.coco.docs"
     defaultConfig {
       applicationId = "com.cocoparrot.docs"
       minSdk = 28
       buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://docs.cocoparrot.com\"")
     }
   }
   apply(plugin = "coco.firebase")   // only if it uses push; after android {}
   dependencies {
     implementation(project(":core:common")); implementation(project(":core:network"))
     implementation(project(":core:auth"));   implementation(project(":core:ui"))
     implementation(project(":core:push"))    // only with push
     // implementation(project(":core:push-socket"))  // when its server has the push socket (docs/SHARED.md §5)
   }
   ```
3. Keys: nothing to do. Every app is signed with the same key ("Keystores" below); never make one for an app.
4. Firebase (optional): add an Android app with the new applicationId to the shared Firebase project and put its
   `google-services.json` into the repo secret `GOOGLE_SERVICES_DOCS` and add it to the Release step of
   `.github/workflows/android.yml` ("Secrets" below). Without the file the app builds and Google push is simply off.
5. Code:
   - `val DocsBrand = CocoBrand("Coco Docs", accent, accentDark)`: the name and one accent colour, light and dark (DESIGN.md).
   - `class DocsApp : Application` that calls `CrashReporter.install(this)` in `attachBaseContext`, then
     `CocoAuth.init(this, CocoAuthConfig(app = "docs", appName = "Coco Docs", defaultAuthUrl =
     BuildConfig.DEFAULT_AUTH_URL, defaultServerUrl = BuildConfig.DEFAULT_SERVER_URL, debug = BuildConfig.DEBUG))`,
     and if it has push, `CocoPush.init(this, DocsPush)`; with the own connection also `own = listOf(SocketTransport(...), NoPush(...))`
     and `NotificationSetupScreen` at first start (see messenger). An app with one transport uses it without asking.
   - `DocsApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account)` built on
     `CocoHttp.client(...)`. Every call then carries a fresh token.
   - `MainActivity`: `CocoTheme(DocsBrand) { if signed out CocoSignInScreen(...) else NavDisplay(...) }`. Settings is
     a `SettingsScaffold` with your sections + `SyncRow` + `AboutSection`; the row opens a destination with
     `AccountPage` (core:onboarding), whose `onSignOut` does the app's cleanup and then calls `CocoAuth.account.signOut()`.
   - Manifest: `android:name=".DocsApp"`, `android:theme="@style/Theme.Coco"`. INTERNET, notifications, the
     messaging service, backup exclusions and network security come from `core`.
6. Server side: Coco Auth must know the app id (`docs`) and grant it to users. See ARCHITECTURE.md §3/§4.
7. Push to `main`: CI tests it and publishes it as the GitHub release `docs`, with `coco-docs.apk`.

## Notes

- **Coco Auth.** Every app signs in with the same Coco account at `https://auth.cocoparrot.com` (changeable
  in the "Server" row of the sign-in screen; https only, plain http to `localhost`/`10.0.2.2` in debug builds only). Tokens
  are AES-256-GCM encrypted with an Android Keystore key and excluded from backups and device transfer.
- **Firebase.** One Firebase project for every app. `coco.firebase` adds `core:push-fcm` and writes `google-services.json`
  into its string resources; that module starts Firebase by hand (no google-services Gradle plugin).
- **A new way to deliver notifications**: a module `core/push-<name>` with one
  `PushTransport` (its `id`, texts, `registration()` = the address to tell the server, `start`/`stop`, and
  `CocoPush.dispatch` for each message), and one sender with the same id in `packages/push`. The setup screen, settings,
  registration and notifications then have it without a change. See docs/SHARED.md §5.
- **Keystores.** Every app is signed with **one key**, which is how the apps know each other on a phone and sign each other
  in (docs/auth/API.md). It is never in this repo, which is public: see "Secrets". Never sign a release with another key,
  and never change or delete it: without it no installed app can be updated again. Whoever has it can sign a false Coco
  app.
- **Secrets.** The owner's release key and Firebase settings are GitHub secrets of the repo (Settings → Secrets and
  variables → Actions), which only the Release step of CI reads, on `main` of the owner's repo: `COCO_KEYSTORE_BASE64`
  (the keystore, `base64 -w0 coco.keystore`), `COCO_KEYSTORE_PASSWORD` and `GOOGLE_SERVICES_<APP>` (the whole
  `google-services.json` of each app with Google push). The step writes each into `apps/<app>/google-services.json`, which
  git ignores, and `release.sh` signs with the key. Without them you can still build everything: debug builds use
  `debug.keystore`, and an app without `google-services.json` has no Google push. A fork brings its own key and Firebase
  project; it can keep the application ids (a Firebase app id is not unique across projects) but then can't be installed
  beside the owner's builds.
- `signing/<app>.lineage`: the apps that once had a key of their own carry its approval of the shared one, so installed
  copies update in place. They are not secret and never change. A new app has none.
- `debug.keystore` (password `android`) is the shared key of debug builds and of release builds made without
  `release.sh` (by anyone but CI). It is not a secret. Such a build can't be installed over a published one.
- **Version code** comes from the `VERSION_CODE` environment variable: `release.sh` passes a number that
  grows by one a minute, so a later build installs over an earlier one whoever made it; it is 1 otherwise.
