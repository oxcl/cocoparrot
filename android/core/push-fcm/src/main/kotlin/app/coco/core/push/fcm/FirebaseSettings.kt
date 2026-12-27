package app.coco.core.push.fcm

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The Firebase project the person brought ([save]), from which Google's push comes. None of it is secret. */
@Serializable
data class FirebaseSettings(val appId: String, val apiKey: String, val projectId: String, val senderId: String) {
  companion object {
    private const val KEY = "settings"
    private fun prefs(context: Context) = context.getSharedPreferences("coco_push_fcm", Context.MODE_PRIVATE)

    /** Null until the person brought one. */
    fun of(context: Context): FirebaseSettings? =
      prefs(context).getString(KEY, null)?.let { runCatching { Json.decodeFromString(serializer(), it) }.getOrNull() }

    fun save(context: Context, settings: FirebaseSettings?) =
      prefs(context).edit().run { if (settings == null) remove(KEY) else putString(KEY, Json.encodeToString(serializer(), settings)) }.apply()

    /** The app named [packageName] in a google-services.json; null when that app isn't in it. */
    fun parse(json: JsonObject, packageName: String): FirebaseSettings? {
      val project = json["project_info"] ?: return null
      val client = (json["client"] as? JsonArray)?.firstOrNull {
        it.at("client_info")?.at("android_client_info")?.at("package_name")?.text() == packageName
      } ?: return null
      return FirebaseSettings(
        appId = client.at("client_info")?.at("mobilesdk_app_id")?.text() ?: return null,
        apiKey = (client.at("api_key") as? JsonArray)?.firstOrNull()?.at("current_key")?.text() ?: return null,
        projectId = project.at("project_id")?.text() ?: return null,
        senderId = project.at("project_number")?.text() ?: return null,
      )
    }

    private fun JsonElement.at(name: String) = (this as? JsonObject)?.get(name)
    private fun JsonElement.text() = (this as? JsonPrimitive)?.contentOrNull
  }
}
