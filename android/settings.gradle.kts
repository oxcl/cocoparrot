pluginManagement {
  includeBuild("build-logic")
  repositories {
    google {
      content {
        includeGroupByRegex("androidx.*")
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google {
      content {
        includeGroupByRegex("androidx.*")
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
      }
    }
    mavenCentral()
  }
}

rootProject.name = "coco-android"

// Every module in core/ (shared code) and apps/. By what is there: F-Droid builds an app without the ones it may not have (fdroid/recipe.py).
for (group in listOf("core", "apps")) {
  file(group).listFiles().orEmpty().filter { File(it, "build.gradle.kts").exists() }.sorted().forEach { include(":$group:${it.name}") }
}
