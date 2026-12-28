import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * `coco.android.application`: an app in apps/. Sets SDK levels, the version ([versionCodeOf]), the shared test key
 * android/debug.keystore for debug builds, and an R8-shrunk release build without a signature: release.sh signs it, and F-Droid
 * compares its own build with that.
 */
class CocoAndroidApplicationPlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = with(target) {
    pluginManager.apply("com.android.application")
    pluginManager.apply("org.jetbrains.kotlin.plugin.serialization")
    extensions.configure<ApplicationExtension> {
      configureAndroidCommon(this)
      defaultConfig {
        targetSdk = Coco.TARGET_SDK
        val code = versionCodeOf(this@with).get()
        versionCode = code
        versionName = "0.1.$code"
      }
      buildFeatures.buildConfig = true
      // The dependency list AGP hides in the APK, encrypted for Google Play: only the Play Store reads it, F-Droid refuses it.
      dependenciesInfo {
        includeInApk = false
        includeInBundle = false
      }
      signingConfigs.getByName("debug") {
        // One for every app, so that debug builds take each other for Coco apps (PhoneSignIn.kt). Not a secret.
        storeFile = rootProject.file("debug.keystore")
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
      buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      }
    }
  }
}
