plugins {
  alias(libs.plugins.coco.android.library)
  alias(libs.plugins.coco.rust)
}

android.namespace = "app.coco.core.speech"

dependencies {
  api(project(":core:common"))
}
