package app.coco.core.push.fcm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirebaseSettingsTest {
  private fun client(name: String, id: String) =
    """{"client_info":{"mobilesdk_app_id":"$id","android_client_info":{"package_name":"$name"}},"api_key":[{"current_key":"key-$id"}]}"""

  private val file = Json.parseToJsonElement(
    """{"project_info":{"project_number":"123","project_id":"mine"},"client":[${client("com.example.other", "1:1")},${client("com.cocoparrot.cloud", "1:2")}]}""",
  ).jsonObject

  @Test fun theApp_isFoundInTheFile() {
    assertEquals(FirebaseSettings("1:2", "key-1:2", "mine", "123"), FirebaseSettings.parse(file, "com.cocoparrot.cloud"))
  }

  @Test fun anotherFile_orOneWithoutTheApp_isRefused() {
    assertNull(FirebaseSettings.parse(file, "com.cocoparrot.mail"))
    assertNull(FirebaseSettings.parse(Json.parseToJsonElement("""{"type":"service_account"}""").jsonObject, "com.cocoparrot.cloud"))
    assertNull(FirebaseSettings.parse(Json.parseToJsonElement("""{"project_info":[],"client":{}}""").jsonObject, "com.cocoparrot.cloud"))
  }
}
