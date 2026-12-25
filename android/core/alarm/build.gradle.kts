plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android { namespace = "app.coco.core.alarm" }

dependencies {
  api(project(":core:common"))
  api(project(":core:handover"))
  api(project(":core:store"))
  api(project(":core:ui"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)

  // The engine on a simulated Android: notifications, the exact alarm, the receivers and the phone's own SQLite.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
