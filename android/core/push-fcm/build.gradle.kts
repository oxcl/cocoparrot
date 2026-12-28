plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.push.fcm" }

// The only module with Google code. Only Coco Cloud has it, in its `full` build.
dependencies {
  implementation(project(":core:push"))
  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.messaging)
  implementation(libs.androidx.core.ktx)
  implementation(libs.kotlinx.coroutines.play.services)
}
