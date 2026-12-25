plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.common" }

dependencies {
  api(project(":core:calendar"))
  implementation(libs.androidx.core.ktx)
  api(libs.kotlinx.coroutines.android)
  api(libs.kotlinx.serialization.json)
}
