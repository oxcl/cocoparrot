// Google's mirror of Maven Central, for builds in the cloud containers: Central answers them with 429 (too many requests).
// ./gradlew -I central-mirror.init.gradle.kts …  (CI doesn't need it)
val mirror = "https://maven-central.storage-download.googleapis.com/maven2"

// The plugin portal sends what it doesn't have itself to Central, so the mirror is asked before it.
gradle.beforeSettings {
  pluginManagement.repositories {
    maven(mirror)
    gradlePluginPortal()
  }
}
gradle.settingsEvaluated {
  dependencyResolutionManagement.repositories.withType(MavenArtifactRepository::class.java).configureEach {
    if (url.host == "repo.maven.apache.org") setUrl(mirror)
  }
}
allprojects {
  tasks.withType(Test::class.java).configureEach { systemProperty("robolectric.dependency.repo.url", mirror) }
}
