import com.android.build.api.dsl.ApplicationExtension
import groovy.json.JsonSlurper
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * `coco.firebase`: Google push for an app. Adds core:push-fcm and fills its settings from the app's google-services.json
 * (optional: the build works without the file, Google push is then off). No google-services Gradle plugin.
 *
 * In an app with a `full` flavor only that flavor gets it; the others have no Google code at all.
 */
class CocoFirebasePlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = with(target) {
    var configuration = "implementation"
    extensions.configure<ApplicationExtension> {
      val packageName = defaultConfig.applicationId ?: error("coco.firebase: set applicationId before applying")
      val full = productFlavors.findByName("full")
      if (full != null) configuration = "fullImplementation"
      buildFeatures.resValues = true
      for ((name, value) in readFirebase(file("google-services.json"), packageName)) (full ?: defaultConfig).resValue("string", name, value)
    }
    dependencies.add(configuration, project(":core:push-fcm"))
  }

  private companion object {
    /** The string resources of core:push-fcm. */
    @Suppress("UNCHECKED_CAST")
    fun readFirebase(f: java.io.File, packageName: String): Map<String, String> {
      if (!f.exists()) return emptyMap()
      val json = JsonSlurper().parse(f) as Map<String, Any?>
      val project = json["project_info"] as Map<String, Any?>
      val client = (json["client"] as List<Map<String, Any?>>).firstOrNull {
        ((it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == packageName
      } ?: return emptyMap()
      return mapOf(
        "coco_fcm_project_id" to project["project_id"].toString(),
        "coco_fcm_sender_id" to project["project_number"].toString(),
        "coco_fcm_app_id" to (client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"].toString(),
        "coco_fcm_api_key" to ((client["api_key"] as List<Map<String, Any?>>).first()["current_key"]).toString(),
      )
    }
  }
}
