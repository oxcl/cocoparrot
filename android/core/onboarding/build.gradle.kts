plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android { namespace = "app.coco.core.onboarding" }

dependencies {
  api(project(":core:auth"))
  api(project(":core:cloud"))
  implementation(project(":core:common"))
  implementation(project(":core:network"))
  implementation(project(":core:push"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.compose.material.icons.extended)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
