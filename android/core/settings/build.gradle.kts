plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.settings" }

dependencies {
  api(project(":core:common"))
  api(project(":core:network"))
  api(project(":core:ai"))
}
