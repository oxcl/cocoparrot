// Google's mirror of Maven Central, for builds in the cloud containers: Central answers them with 429 (too many requests).
// ./gradlew -I central-mirror.init.gradle.kts …  (CI doesn't need it)
val mirror = "https://maven-central.storage-download.googleapis.com/maven2"

gradle.settingsEvaluated {
  dependencyResolutionManagement.repositories.withType(MavenArtifactRepository::class.java).configureEach {
    if (url.host == "repo.maven.apache.org") setUrl(mirror)
  }
}
allprojects {
  tasks.withType(Test::class.java).configureEach { systemProperty("robolectric.dependency.repo.url", mirror) }
}
