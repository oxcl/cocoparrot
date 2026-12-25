plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android { namespace = "app.coco.core.ai" }

dependencies {
  api(project(":core:common"))
  api(project(":core:network"))
  api(project(":core:items"))
  api(project(":core:ui"))
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.kotlinx.coroutines.test)
}

// The language detection cases shared with the web (packages/ai-sdk/web, docs/ai/API.md).
tasks.withType<Test>().configureEach {
  val fixtures = rootProject.file("../packages/ai-sdk/fixtures")
  inputs.dir(fixtures).withPathSensitivity(PathSensitivity.RELATIVE) // a changed case runs the tests again
  systemProperty("coco.fixtures", fixtures.absolutePath)
}
