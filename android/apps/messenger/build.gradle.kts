plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
  alias(libs.plugins.coco.server)
}

android {
  namespace = "app.coco.messenger"
  // core:store's JdbcSqlDb: the cache tested on a real SQLite.
  sourceSets.getByName("test").kotlin.srcDir("../../core/store/src/testShared/kotlin")
  defaultConfig {
    applicationId = "com.cocoparrot.messenger"
    minSdk = 29
    buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://messenger.cocoparrot.com\"")
  }
  flavorDimensions += "distribution"
  productFlavors {
    // The owner's build: Google push and the owner's servers.
    create("full") {
      dimension = "distribution"
      isDefault = true
    }
    // For F-Droid: no Google code, and no servers of the owner's.
    create("foss") {
      dimension = "distribution"
      buildConfigField("String", "DEFAULT_AUTH_URL", "\"\"")
      buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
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
  implementation(project(":core:store"))
  implementation(project(":core:search"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))
  implementation(project(":core:ai"))
  implementation(project(":core:onboarding"))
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
}
