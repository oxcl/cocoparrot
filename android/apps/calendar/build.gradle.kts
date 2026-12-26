plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
  alias(libs.plugins.coco.server)
}

android {
  namespace = "app.coco.calendar"
  // core:store's JdbcSqlDb: the local database tested on a real SQLite.
  sourceSets.getByName("test").kotlin.srcDir("../../core/store/src/testShared/kotlin")
  defaultConfig {
    applicationId = "com.cocoparrot.calendar"
    minSdk = 28
    buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://calendar.cocoparrot.com\"")
  }
}

// After android {}: Google push, from google-services.json (off without it).
apply(plugin = "coco.firebase")

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:alarm"))
  implementation(project(":core:calendar"))
  implementation(project(":core:items"))
  implementation(project(":core:store"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:push"))
  implementation(project(":core:push-socket"))
  implementation(project(":core:push-unified"))
  implementation(project(":core:reminders"))
  implementation(project(":core:handover"))

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.sqlite.jdbc)
  // The alarm code on a simulated Android: notifications, alarms and the phone's own SQLite.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true

// The .ics files and what is in them, shared with the server's side (docs/SHARED.md §7).
tasks.withType<Test>().configureEach {
  systemProperty("coco.fixtures", rootProject.file("../packages/calendar/fixtures").absolutePath)
}
