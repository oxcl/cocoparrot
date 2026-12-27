plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
  alias(libs.plugins.coco.server)
}

android {
  namespace = "app.coco.birthday"
  defaultConfig {
    applicationId = "com.cocoparrot.birthday"
    minSdk = 28
  }
  // core:store's JdbcSqlDb: the local database tested on a real SQLite.
  sourceSets.getByName("test").kotlin.srcDir("../../core/store/src/testShared/kotlin")
}

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:calendar"))
  implementation(project(":core:items"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:handover"))
  implementation(project(":core:store"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))
  implementation(project(":core:voice"))

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.sqlite.jdbc)
  // The screens on a simulated Android.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
