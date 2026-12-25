plugins {
  alias(libs.plugins.coco.android.application)
  alias(libs.plugins.coco.android.compose)
}

android {
  namespace = "app.coco.assistant"
  defaultConfig {
    applicationId = "com.cocoparrot.assistant"
    minSdk = 29
    buildConfigField("String", "DEFAULT_SERVER_URL", "\"https://assistant.cocoparrot.com\"")
    // WebRTC is native code, about 10 MB for each kind of processor: phones only…
    ndk.abiFilters += listOf("arm64-v8a", "armeabi-v7a")
  }
  // Compressed, as the APK's host takes at most 25 MB a file.
  packaging.jniLibs.useLegacyPackaging = true
  // …and the simulators of a development machine.
  buildTypes.getByName("debug") { ndk.abiFilters += "x86_64" }
}

dependencies {
  implementation(project(":core:common"))
  implementation(project(":core:network"))
  implementation(project(":core:auth"))
  implementation(project(":core:ui"))

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.webrtc)
  // Recognises commands on the phone itself (instant/).
  implementation(libs.vosk)

  testImplementation(libs.ktor.client.mock)
  // The screens on a simulated Android.
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}

android.testOptions.unitTests.isIncludeAndroidResources = true
