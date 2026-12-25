plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.push.unified" }

dependencies {
  implementation(project(":core:push"))
  implementation(project(":core:network"))
  implementation(libs.androidx.core.ktx)
  testImplementation(libs.robolectric)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
