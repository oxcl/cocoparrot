plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android { namespace = "app.coco.core.update" }

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:network"))
  implementation(project(":core:ui"))
  implementation(libs.androidx.core.ktx)
  testImplementation(libs.ktor.client.mock)
}
