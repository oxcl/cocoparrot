plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
  alias(libs.plugins.coco.server)
}

android {
  namespace = "app.coco.pills"
  // core:store's JdbcSqlDb: the local database tested on a real SQLite.
  sourceSets.getByName("test").kotlin.srcDir("../../core/store/src/testShared/kotlin")
  defaultConfig {
    applicationId = "com.cocoparrot.pills"
    minSdk = 28
    buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://pills.cocoparrot.com\"")
  }
  flavorDimensions += "distribution"
  productFlavors {
    // The owner's build: Google push and the owner's servers.
    create("full") {
      dimension = "distribution"
      isDefault = true
      buildConfigField("String", "CALENDAR_DOWNLOAD", "\"https://github.com/oxcl/cocoparrot/releases/download/calendar/coco-calendar.apk\"")
    }
    // For F-Droid: no Google code, and no servers of the owner's.
    create("foss") {
      dimension = "distribution"
      buildConfigField("String", "DEFAULT_AUTH_URL", "\"\"")
      buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
      buildConfigField("String", "CALENDAR_DOWNLOAD", "\"\"")
    }
  }
}

// The name every other module has for its unit tests, so that `./gradlew testDebugUnitTest` runs these too.
tasks.register("testDebugUnitTest") { dependsOn("testFullDebugUnitTest", "testFossDebugUnitTest") }

// After android {}: Google push for the full flavor, from google-services.json.
apply(plugin = "coco.firebase")

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:handover"))
  implementation(project(":core:items"))
  implementation(project(":core:store"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))
  implementation(project(":core:push"))
  implementation(project(":core:push-socket"))
  implementation(project(":core:push-unified"))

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
  // The screens on a simulated Android, with the phone's own SQLite.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true

// The schedule cases shared with the TypeScript side (docs/pills/API.md).
tasks.withType<Test>().configureEach {
  systemProperty("coco.fixtures", rootProject.file("../workers/pills/fixtures").absolutePath)
}
