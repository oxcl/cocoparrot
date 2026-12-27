plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android {
  namespace = "app.coco.core.voice"
  buildFeatures.aidl = true
}

dependencies {
  implementation(project(":core:auth"))
  implementation(project(":core:common"))
  implementation(project(":core:network"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:ui"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
