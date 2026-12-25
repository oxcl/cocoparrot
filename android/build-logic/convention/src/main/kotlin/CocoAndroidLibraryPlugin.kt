import com.android.build.api.dsl.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * `coco.android.library`: a core module. Namespace is set by the module (app.coco.core.<name>).
 * Applies kotlinx.serialization too: nearly every core module speaks JSON.
 */
class CocoAndroidLibraryPlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = with(target) {
    pluginManager.apply("com.android.library")
    pluginManager.apply("org.jetbrains.kotlin.plugin.serialization")
    extensions.configure<LibraryExtension> {
      configureAndroidCommon(this)
      // Keep rules a module needs at runtime travel with it into every app's R8 run.
      defaultConfig.consumerProguardFiles("consumer-rules.pro")
    }
  }
}
