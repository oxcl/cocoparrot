plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
}

android {
  namespace = "app.coco.assistant"
  defaultConfig {
    applicationId = "com.cocoparrot.assistant"
    minSdk = 29
    // WebRTC and ONNX Runtime are native code, about 25 MB for each kind of processor: phones only…
    ndk.abiFilters += listOf("arm64-v8a", "armeabi-v7a")
  }
  packaging.jniLibs.useLegacyPackaging = true
  // …and the simulators of a development machine.
  buildTypes.getByName("debug") { ndk.abiFilters += "x86_64" }
  // core:store's JdbcSqlDb: the local database tested on a real SQLite.
  sourceSets.getByName("test").kotlin.srcDir("../../core/store/src/testShared/kotlin")
}

dependencies {
  implementation(project(":core:auth"))
  implementation(project(":core:cloud"))
  implementation(project(":core:common"))
  implementation(project(":core:network"))
  implementation(project(":core:onboarding"))
  implementation(project(":core:speech"))
  implementation(project(":core:store"))
  implementation(project(":core:ui"))
  implementation(project(":core:update"))

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.webrtc)
  // Recognises the user's voice.
  implementation(libs.onnxruntime)

  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.sqlite.jdbc)
  // The screens on a simulated Android.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
