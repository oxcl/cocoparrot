plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
  alias(libs.plugins.coco.server)
}

cocoServer { worker = "push" }

android {
  namespace = "app.coco.coco"
  defaultConfig {
    applicationId = "com.cocoparrot.coco"
    minSdk = 28
    buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://push.cocoparrot.com\"")
  }
  flavorDimensions += "distribution"
  productFlavors {
    // With Google's push, from a Firebase project the person brings; and the owner's servers.
    create("full") {
      dimension = "distribution"
      isDefault = true
    }
    // For F-Droid: no Google code and no servers of the owner's.
    create("foss") {
      dimension = "distribution"
      buildConfigField("String", "DEFAULT_AUTH_URL", "\"\"")
      buildConfigField("String", "DEFAULT_SERVER_URL", "\"\"")
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = false
  }
}

// The name every other module has for its unit tests, so that `./gradlew testDebugUnitTest` runs these too.
tasks.register("testDebugUnitTest") { dependsOn("testFullDebugUnitTest", "testFossDebugUnitTest") }

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:alarm"))
  implementation(project(":core:handover"))
  implementation(project(":core:store"))
  implementation(project(":core:items"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:push"))
  implementation(project(":core:push-socket"))
  "fullImplementation"(project(":core:push-fcm"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))

  implementation(libs.androidx.browser)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)

  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.kotlinx.coroutines.test)
  // The receivers and screens on a simulated Android.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
