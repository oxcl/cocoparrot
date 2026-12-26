plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
}

android {
  namespace = "app.coco.mail"
  // core:store's JdbcSqlDb: the cache tested on a real SQLite.
  sourceSets.getByName("test").kotlin.srcDir("../../core/store/src/testShared/kotlin")
  defaultConfig {
    // The id Cocomail was released under: installed builds update in place.
    applicationId = "com.cocoparrot.cocomail"
    minSdk = 28
    buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://mail.cocoparrot.com\"")
    // Where an event opens when Coco Calendar isn't on the phone; empty: nowhere.
    buildConfigField("String", "CALENDAR_URL", "\"https://calendar.cocoparrot.com\"")
  }
  flavorDimensions += "distribution"
  productFlavors {
    // The owner's build: Google push and the owner's servers.
    create("full") {
      dimension = "distribution"
      isDefault = true
    }
    // For F-Droid: no Google code, and no servers (whoever installs it enters their own when signing in).
    create("foss") {
      dimension = "distribution"
      buildConfigField("String", "DEFAULT_AUTH_URL", "\"\"")
      buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
      buildConfigField("String", "CALENDAR_URL", "\"\"")
    }
  }
}

// The name every other module has for its unit tests, so that `./gradlew testDebugUnitTest` runs these too.
tasks.register("testDebugUnitTest") { dependsOn("testFullDebugUnitTest", "testFossDebugUnitTest") }

// After android {}: Google push for the full flavor, from google-services.json.
apply(plugin = "coco.firebase")

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:model"))
  implementation(project(":core:items"))
  implementation(project(":core:store"))
  implementation(project(":core:search"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:ui"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:update"))
  implementation(project(":core:ai"))
  implementation(project(":core:push"))
  implementation(project(":core:push-socket"))
  implementation(project(":core:push-unified"))

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.browser)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)

  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.sqlite.jdbc)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
