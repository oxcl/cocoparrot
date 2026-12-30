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
│   ├── cloud/     app.coco.core.cloud    Coco Cloud as the other apps see it: signing in through it, what works on the server (docs/OPEN.md)
│   ├── alarm/     app.coco.core.alarm    alarms: notification, nag or full screen, snooze, ringing again
│   ├── push/        app.coco.core.push         how notifications arrive (transports), dispatch, notification helpers
│   ├── push-fcm/    app.coco.core.push.fcm     transport: Google push. The only module with Google code
│   ├── push-unified/ app.coco.core.push.unified transport: another app receives (Coco Cloud, ntfy…)
│   ├── onboarding/  app.coco.core.onboarding   the first start of every app (docs/OPEN.md §5)
│   ├── voice/       app.coco.core.voice        the microphone of every shared field, and the way to Coco Dictation
│   ├── speech/      app.coco.core.speech       voice to text on the phone: TinyASR (in rust/) and its languages
│   └── push-socket/ app.coco.core.push.socket  transport: the app's own, always open connection
└── apps/
    ├── mail/        Coco Mail       namespace app.coco.mail, applicationId com.cocoparrot.cocomail, minSdk 28
    ├── messenger/   Coco Messenger  namespace app.coco.messenger, applicationId com.cocoparrot.messenger, minSdk 29 (SMS role APIs)
    ├── dialer/      Coco Dialer     namespace app.coco.dialer, applicationId com.cocoparrot.dialer, minSdk 29
    ├── dictation/   Coco Dictation  namespace app.coco.dictation, applicationId com.cocoparrot.dictation (no server)
    ├── assistant/   Coco Assistant  namespace app.coco.assistant, applicationId com.cocoparrot.assistant, minSdk 29 (no server)
    ├── birthday/    Coco Birthday   namespace app.coco.birthday, applicationId com.cocoparrot.birthday, minSdk 28
    ├── pills/       Coco Pills      namespace app.coco.pills, applicationId com.cocoparrot.pills, minSdk 28
    ├── calendar/    Coco Calendar   namespace app.coco.calendar, applicationId com.cocoparrot.calendar, minSdk 28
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
| `core:handover` | What an app needs to have its reminders rung by Coco Cloud (`docs/SHARED.md` §12): `CloudReminders`, `ReminderSource`, `ReminderAppProvider`, `CloudBanner`, the calls between the two apps (`AppLink`), and `AlarmRule` with `AlarmStylePicker` and `AlarmNumberFields` (snooze, repeats) | The ringing itself (`core:alarm`) |
| `core:cloud` | Being signed in to the person's server by Coco Cloud (`CocoCloud`, `CloudSync`), what works on it (`ServerInfo`), and `CloudRow` and `CloudScreen` for the settings. Setting up and updating the server is in `apps/cloud` (`app.coco.cloud.server`, docs/OPEN.md) | Screens of one app, anything of Cloudflare's |
| `core:update` | Looking on GitHub once a day for a newer build (`NewVersionDialog`, `AboutSection`); not when a store installed the app | Screens |
| `core:alarm` | `CocoAlarms` (what rings, the one exact alarm, channels, receivers, snooze and dismiss), `AlarmPlanner`, `AlarmSource` (what an app provides), `SqlAlarmStates`, `CocoAlarmActivity`, `AskAlarmPermissions`, `AlarmBanner`, `AlarmSetupActivity`, `AlarmSettingsSection`; its manifest brings the permissions, receivers and activities. Only Calendar has it | What is due, how it is shown and what its buttons do: that is the app's `AlarmSource` |
| `core:speech` | Voice to text on the phone itself: `Recognizer` and `SpeechText` (TinyASR in `rust/`), `Languages` and `PACKS` (what is downloaded) | Microphone, screens |
| `core:ai` | Translation: `TranslateClient` (the product's `/translate` route), `LanguageDetector`, `TranslationPrefs` (target language, always/never rules per language and per contact), `ConversationTranslation` + `TranslateBar` (the Chrome-style bar), `TranslationSettingsSection`, `PushTranslation` (notifications are translated wherever an "always" rule matches) | network, items, ui |
| `core:settings` | What a person set, the same on all their phones through their server (`SavedSettings`, `TranslationSettingsHere`; `docs/SHARED.md` §14) | network, ai |
| `core:store` | `CocoStore` (items with full bodies, list orders, small JSON values; FTS4 search; eviction by size), `SqlDb` (`AndroidSqlDb`; JVM tests use `src/testShared` `JdbcSqlDb`) | What an app's lists mean |
| `core:search` | `CocoSearch` (tiers device → index → upstream → agent on `AppendOnlySearch`), `SearchTiers`, `SearchClient` (`GET …/search`) | Screens |
| `core:network` | `CocoHttp.client(...)` (base URL re-read per request, bearer from a `BearerTokenProvider`, one retry after 401, non-2xx becomes `ApiException`), `CocoJson`, `pathSegment`, `liveTextFrames` (reconnecting WebSocket) | Auth logic, endpoints |
| `core:auth` | `AuthApi`, `CocoAccount` (state, 2-step sign-in, refresh, sign-out), `SecureTokenStore` + `KeystoreTokenCipher`, `ServerUrlRule`, `PhoneSignIn` (one tap when another Coco app is signed in), `CocoSignInScreen` (with the server row and form; `ServerCheck` looks at the server's address before it is kept), `CocoAccountRow` and `CocoAccountScreen` (who is signed in, and the account's own page), backup and network-security rules | Product endpoints |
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

Release APKs: `apps/<app>/build/outputs/apk/release/<app>-release-unsigned.apk` (R8-shrunk; `release.sh` signs them). Every app is one build, for GitHub and F-Droid: no Google code, and no servers (the app
sets them up or they are entered at sign-in). Only Coco Cloud has two flavors, `full` with Google push and `foss` without Google code
(`assembleFullDebug`, `testFossDebugUnitTest`…; `testDebugUnitTest` runs both). `release.sh` checks all of this in the APKs.
The core modules ship consumer R8 rules (`core/*/consumer-rules.pro`) for kotlinx.serialization, Ktor and
OkHttp, so an app's `proguard-rules.pro` stays nearly empty.

Live test against real servers (skipped unless set): `COCO_AUTH_URL`, `COCOMAIL_URL`, `COCOMAIL_USER`,
`COCOMAIL_PASS` then `./gradlew :apps:mail:testDebugUnitTest`.

## Rust

`core:speech` understands speech with TinyASR, a Rust crate by Telegram (GPL 3, as its languages are), for Coco Dictation and the
assistant's speed test; `coco.rust` builds `core/speech/rust` for it. That takes cargo, `rustup target add aarch64-linux-android x86_64-linux-android` and
`sdkmanager --install "ndk;28.2.13676358"`. The languages aren't in the APK: the app downloads those one wants from Hugging Face, each
pinned by its checksum in `Packs.kt`. For a new version of them, change the commit there and all checksums.

The other apps reach Coco Dictation through `core:voice` (`IDictation`): they record and send the sound, it answers the text so far. It only
listens to apps with Coco's signature.

## Adding an app

Example: Coco Docs.

1. A folder `apps/docs`: `settings.gradle.kts` takes every module that is there.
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
     }
   }
   dependencies {
     implementation(project(":core:common")); implementation(project(":core:network"))
     implementation(project(":core:auth"));   implementation(project(":core:ui"))
     implementation(project(":core:push"))    // only with push
     // implementation(project(":core:push-unified")); implementation(project(":core:push-socket"))  // its ways (docs/SHARED.md §5)
   }
   ```
3. Keys: nothing to do. Every app is signed with the same key ("Keystores" below); never make one for an app.
4. Code:
   - `val DocsBrand = CocoBrand("Coco Docs", accent, accentDark)`: the name and one accent colour, light and dark (DESIGN.md).
   - `class DocsApp : Application` that calls `CrashReporter.install(this)` in `attachBaseContext`, then
     `CocoAuth.init(this, CocoAuthConfig(app = "docs", appName = "Coco Docs", debug = BuildConfig.DEBUG))`,
     and if it has push, `CocoPush.init(this, DocsPush)`; with the own connection also `own = listOf(SocketTransport(...), NoPush(...))`
     and `NotificationSetupScreen` at first start (see messenger). An app with one transport uses it without asking.
   - `DocsApi(serverUrl = { CocoAuth.account.servers.serverUrl }, auth = CocoAuth.account)` built on
     `CocoHttp.client(...)`. Every call then carries a fresh token.
   - `MainActivity`: `CocoTheme(DocsBrand) { if signed out CocoSignInScreen(...) else NavDisplay(...) }`. Settings is
     a `SettingsScaffold` with your sections + `CloudRow` + `AboutSection`; the row opens a destination with
     `AccountPage` (core:onboarding), whose `onSignOut` does the app's cleanup and then calls `CocoAuth.account.signOut()`.
   - Manifest: `android:name=".DocsApp"`, `android:theme="@style/Theme.Coco"`. INTERNET, notifications, the
     messaging service, backup exclusions and network security come from `core`.
5. Server side: Coco Auth must know the app id (`docs`) and grant it to users. See ARCHITECTURE.md §3/§4.
6. Push to `main`: CI tests it and publishes it as the GitHub release `docs`, with `coco-docs.apk`.

## Notes

- **Coco Auth.** Every app signs in with the same Coco account at the person's own Coco Auth (entered
  in the "Server" row of the sign-in screen; https only, plain http to `localhost`/`10.0.2.2` in debug builds only). Tokens
  are AES-256-GCM encrypted with an Android Keystore key and excluded from backups and device transfer.
- **Firebase.** Only Coco Cloud uses it, with a project the person brings while it runs (docs/push/API.md). No build holds any settings.
- **A new way to deliver notifications**: a module `core/push-<name>` with one
  `PushTransport` (its `id`, texts, `registration()` = the address to tell the server, `start`/`stop`, and
  `CocoPush.dispatch` for each message), and one sender with the same id in `packages/push`. The setup screen, settings,
  registration and notifications then have it without a change. See docs/SHARED.md §5.
- **Keystores.** Every app is signed with **one key**, which is how the apps know each other on a phone and sign each other
  in (docs/auth/API.md). It is never in this repo, which is public: see "Secrets". Never sign a release with another key,
  and never change or delete it: without it no installed app can be updated again. Whoever has it can sign a false Coco
  app.
- **Secrets.** The owner's release key is a GitHub secret of the repo (Settings → Secrets and
  variables → Actions), which only the Release step of CI reads, on `main` of the owner's repo: `COCO_KEYSTORE_BASE64`
  (the keystore, `base64 -w0 coco.keystore`), `COCO_KEYSTORE_PASSWORD`; `release.sh` signs with it. Without them you can still build everything: debug builds use
  `debug.keystore`. A fork brings its own key; it can keep the application ids but then can't be installed
  beside the owner's builds.
- `signing/<app>.lineage`: the apps that once had a key of their own carry its approval of the shared one, so installed
  copies update in place. They are not secret and never change. A new app has none.
- `debug.keystore` (password `android`) is the shared key of debug builds. It is not a secret. Such a build can't be installed over a
  published one.
- **Versions.** `0.1.<code>`, and the code is the time in minutes, so a later build installs over an earlier one.
  - **Every push** to `main` releases the apps it changed, with the time as the version (`VERSION_CODE`), at the release `<app>`, which is
    replaced each time: the owner's links.
  - **A version for everybody** (F-Droid): right before a push, `./release.sh version <app>` writes the next one into `apps/<app>/VERSION`, and
    `apps/<app>/fastlane/metadata/android/en-US/changelogs/<code>.txt` says what is new (500 characters at most). CI publishes that build at the
    release `<app>-v<code>` too, which never changes or goes away. The app's session does this when there is something worth it, not with every push.
    A build without `VERSION_CODE` has the version in that file.
- **F-Droid** builds the tag `<app>-v<code>` itself and compares it with ours byte for byte; only then it ships ours, with the key by which
  the Coco apps know each other. So the same sources must always give the same APK: no time, path, or order of files in it. Its recipe for an
  app comes from `fdroid/recipe.py <app>`, once; new versions it finds by the tags. The store page is `apps/<app>/fastlane/`.