plugins {
  alias(libs.plugins.coco.android.library)
}

android {
  namespace = "app.coco.core.store"
  // JdbcSqlDb: the store's SQL on a real SQLite in JVM tests, shared with the modules built on the store.
  sourceSets.getByName("test").kotlin.srcDir("src/testShared/kotlin")
}

dependencies {
  api(project(":core:items"))
  testImplementation(libs.sqlite.jdbc)
}
