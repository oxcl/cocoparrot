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

// Shared code: every app depends on these.
include(":core:common", ":core:model", ":core:items", ":core:store", ":core:search", ":core:network", ":core:auth", ":core:ui", ":core:push", ":core:push-fcm", ":core:push-socket", ":core:push-unified", ":core:calendar", ":core:ai", ":core:alarm", ":core:reminders", ":core:handover", ":core:cloud", ":core:update", ":core:onboarding")

// Apps. A new app is one more line here (see README.md "Adding an app").
include(":apps:mail", ":apps:messenger", ":apps:birthday", ":apps:pills", ":apps:calendar", ":apps:assistant", ":apps:jobs", ":apps:dialer", ":apps:push")
