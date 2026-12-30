plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
}

android {
  namespace = "app.coco.dictation"
  defaultConfig {
    applicationId = "com.cocoparrot.dictation"
    minSdk = 28
    // Phones, and the simulators the screens are looked at in: core:speech has no 32-bit version.
    ndk.abiFilters += listOf("arm64-v8a", "x86_64")
  }
}

dependencies {
  implementation(project(":core:auth"))
  implementation(project(":core:common"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:speech"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))
  implementation(project(":core:voice"))

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)

  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
