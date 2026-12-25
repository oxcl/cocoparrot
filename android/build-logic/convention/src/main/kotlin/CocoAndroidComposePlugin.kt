import com.android.build.api.dsl.CommonExtension
import org.gradle.api.Plugin
import org.gradle.api.Project

/** `coco.android.compose`: Compose compiler + the Compose BOM and the basics every UI module uses. */
class CocoAndroidComposePlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = with(target) {
    pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
    extensions.getByType(CommonExtension::class.java).buildFeatures.compose = true
    val bom = dependencies.platform(libs.findLibrary("androidx-compose-bom").get())
    dependencies.add("implementation", bom)
    dependencies.add("androidTestImplementation", bom)
    dependencies.add("implementation", libs.findLibrary("androidx-compose-ui").get())
    dependencies.add("implementation", libs.findLibrary("androidx-compose-material3").get())
    dependencies.add("implementation", libs.findLibrary("androidx-compose-ui-tooling-preview").get())
    dependencies.add("debugImplementation", libs.findLibrary("androidx-compose-ui-tooling").get())
  }
}
