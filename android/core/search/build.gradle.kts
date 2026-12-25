plugins {
  alias(libs.plugins.coco.android.library)
}

android {
  namespace = "app.coco.core.search"
  sourceSets.getByName("test").kotlin.srcDir("../store/src/testShared/kotlin")
}

dependencies {
  api(project(":core:items"))
  api(project(":core:store"))
  api(project(":core:network"))
  testImplementation(libs.ktor.client.mock)
  testImplementation(libs.sqlite.jdbc)
}
