plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.android.compose)
}

android { namespace = "app.coco.core.ui" }

dependencies {
  api(project(":core:model"))
  api(project(":core:common"))
  api(project(":core:items"))
  api(project(":core:calendar"))
  // The search filters and the agentic search states the shared search views draw.
  api(project(":core:search"))
  // Peek runs its buttons through the shared action engine (CocoActions).
  api(project(":core:push"))
  api(platform(libs.androidx.compose.bom))
  api(libs.androidx.compose.material3)
  api(libs.androidx.compose.material.icons.extended)
  api(libs.androidx.activity.compose)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)

  // The search views on a simulated Android (rotation, what a screen reader is told).
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true

// The colours the web has too: TokensTest compares them.
tasks.withType<Test>().configureEach {
  val theme = rootProject.file("../packages/web-ui/src/theme.ts")
  inputs.file(theme)
  systemProperty("coco.webTheme", theme.absolutePath)
}
