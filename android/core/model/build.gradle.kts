plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.model" }

dependencies {
  api(libs.kotlinx.serialization.json)
}
