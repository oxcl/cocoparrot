plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.network" }

dependencies {
  api(libs.ktor.client.core)
  api(libs.ktor.client.okhttp)
  api(libs.ktor.client.content.negotiation)
  api(libs.ktor.serialization.kotlinx.json)
  api(libs.kotlinx.serialization.json)
  api(libs.kotlinx.coroutines.android)
  testImplementation(libs.ktor.client.mock)
}
