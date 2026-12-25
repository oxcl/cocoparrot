plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android { namespace = "app.coco.core.handover" }

dependencies {
  api(project(":core:common"))
  api(project(":core:ui"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.work.runtime.ktx)

  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
