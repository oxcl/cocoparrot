import com.android.build.api.dsl.CommonExtension
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

/** Settings every Coco Android module shares: SDK levels, Java 17 bytecode, unit-test defaults. */
internal object Coco {
  const val COMPILE_SDK = 37
  const val COMPILE_SDK_MINOR = 2
  const val TARGET_SDK = 37
  /** Core libraries' minSdk; an app may need more. Below 28 Android can't take over an app's new signing key (release.sh). */
  const val CORE_MIN_SDK = 28
}

internal val Project.libs: VersionCatalog
  get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun Project.configureAndroidCommon(android: CommonExtension) {
  android.apply {
    compileSdk {
      version = release(Coco.COMPILE_SDK) { minorApiLevel = Coco.COMPILE_SDK_MINOR }
    }
    defaultConfig.minSdk = Coco.CORE_MIN_SDK
    compileOptions.sourceCompatibility = JavaVersion.VERSION_17
    compileOptions.targetCompatibility = JavaVersion.VERSION_17
    // android.util.Log & co. return defaults in JVM unit tests instead of throwing.
    testOptions.unitTests.isReturnDefaultValues = true
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    lint.abortOnError = true
    lint.checkReleaseBuilds = false
  }
  dependencies.add("testImplementation", libs.findLibrary("junit").get())
  dependencies.add("testImplementation", libs.findLibrary("kotlinx-coroutines-test").get())
}
