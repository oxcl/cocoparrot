plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
  alias(libs.plugins.coco.server)
}

android {
  namespace = "app.coco.jobs"
  // core:store's JdbcSqlDb: the offline copy tested on a real SQLite.
  sourceSets.getByName("test").kotlin.srcDir("../../core/store/src/testShared/kotlin")
  defaultConfig {
    applicationId = "com.cocoparrot.jobs"
    minSdk = 29 // saving to Downloads without a permission
    buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://jobs.cocoparrot.com\"")
  }
  flavorDimensions += "distribution"
  productFlavors {
    // The owner's build: Google push and the owner's servers.
    create("full") {
      dimension = "distribution"
      isDefault = true
      buildConfigField("String", "CALENDAR_DOWNLOAD", "\"https://github.com/oxcl/cocoparrot/releases/download/calendar/coco-calendar.apk\"")
    }
    // For F-Droid and GitHub: no Google code, and no servers (whoever installs it enters their own when signing in).
    create("foss") {
      dimension = "distribution"
      buildConfigField("String", "DEFAULT_AUTH_URL", "\"\"")
      buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
      buildConfigField("String", "CALENDAR_DOWNLOAD", "\"\"")
    }
  }
  // No block of dependency metadata (signed for Google) in the APK.
  dependenciesInfo {
    includeInApk = false
    includeInBundle = false
  }
}

// The name every other module has for its unit tests, so that `./gradlew testDebugUnitTest` runs these too.
tasks.register("testDebugUnitTest") { dependsOn("testFullDebugUnitTest", "testFossDebugUnitTest") }

// After android {}: Google push for the full flavor, from google-services.json.
apply(plugin = "coco.firebase")

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:calendar"))
  implementation(project(":core:items"))
  implementation(project(":core:store"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))
  implementation(project(":core:push"))
  implementation(project(":core:handover"))
  implementation(project(":core:alarm"))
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
  // The screens on a simulated Android.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
