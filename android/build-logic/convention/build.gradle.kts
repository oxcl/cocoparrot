plugins {
  `kotlin-dsl`
}

group = "app.coco.buildlogic"

java {
  sourceCompatibility = JavaVersion.VERSION_17
  targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
  compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
  compileOnly(libs.android.gradlePlugin)
}

gradlePlugin {
  plugins {
    register("androidApplication") {
      id = "coco.android.application"
      implementationClass = "CocoAndroidApplicationPlugin"
    }
    register("androidLibrary") {
      id = "coco.android.library"
      implementationClass = "CocoAndroidLibraryPlugin"
    }
    register("androidCompose") {
      id = "coco.android.compose"
      implementationClass = "CocoAndroidComposePlugin"
    }
    register("server") {
      id = "coco.server"
      implementationClass = "CocoServerPlugin"
    }
    register("firebase") {
      id = "coco.firebase"
      implementationClass = "CocoFirebasePlugin"
    }
  }
}
