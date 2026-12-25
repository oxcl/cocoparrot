import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * `coco.android.application`: an app in apps/. Sets SDK levels, versionCode from the VERSION_CODE environment variable
 * (release.sh passes one that grows by the minute, so every build installs as an update over the one before), the shared test
 * key android/debug.keystore, and an R8-shrunk release build. release.sh signs what it publishes with the release key instead.
 */
class CocoAndroidApplicationPlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = with(target) {
    pluginManager.apply("com.android.application")
    pluginManager.apply("org.jetbrains.kotlin.plugin.serialization")
    extensions.configure<ApplicationExtension> {
      configureAndroidCommon(this)
      defaultConfig {
        targetSdk = Coco.TARGET_SDK
        val code = providers.environmentVariable("VERSION_CODE").orNull?.toIntOrNull() ?: 1
        versionCode = code
        versionName = "0.1.$code"
        // Coco Auth, shared by every app; changeable on the sign-in screen ("Server").
        buildConfigField("String", "DEFAULT_AUTH_URL", "\"https://auth.cocoparrot.com\"")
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
        signingConfig = signingConfigs.getByName("debug")
      }
    }
  }
}
