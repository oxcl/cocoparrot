plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.items" }

dependencies {
  api(libs.kotlinx.serialization.json)
}

// The folding and query vectors shared with the TypeScript side (docs/SHARED.md §2).
tasks.withType<Test>().configureEach {
  systemProperty("coco.fixtures", rootProject.file("../packages/items/fixtures").absolutePath)
}
