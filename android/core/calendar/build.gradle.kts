plugins {
  alias(libs.plugins.coco.android.library)
}

android { namespace = "app.coco.core.calendar" }

dependencies {
  api(libs.kotlinx.serialization.json)
}

// The conversion and recurrence vectors shared with the TypeScript side (docs/SHARED.md §7).
tasks.withType<Test>().configureEach {
  systemProperty("coco.fixtures", rootProject.file("../packages/calendar/fixtures").absolutePath)
}
