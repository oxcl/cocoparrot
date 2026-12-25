plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.reminders" }

dependencies {
  api(project(":core:common"))
}
