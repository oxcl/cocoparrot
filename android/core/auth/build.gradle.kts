plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android { namespace = "app.coco.core.auth" }

dependencies {
  api(project(":core:network"))
  api(project(":core:common"))
  implementation(project(":core:model"))
  implementation(project(":core:ui"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.compose.material.icons.extended)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.robolectric)
  testImplementation(platform(libs.androidx.compose.bom))
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
