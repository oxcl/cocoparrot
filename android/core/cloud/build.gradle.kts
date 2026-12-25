plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.cloud" }

dependencies {
  api(project(":core:common"))
  api(project(":core:network"))
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.kotlinx.coroutines.test)
}
