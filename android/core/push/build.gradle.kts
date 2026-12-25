plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.push" }

dependencies {
  api(project(":core:common"))
  api(project(":core:items"))
  implementation(project(":core:network"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.work.runtime.ktx)
  testImplementation(libs.robolectric)
}

// The receiver of the buttons is in the manifest.
android.testOptions.unitTests.isIncludeAndroidResources = true
