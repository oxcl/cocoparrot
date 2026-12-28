package app.coco.cloud.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.push.CocoPush
import app.coco.core.push.fcm.FirebaseSettings
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.SettingsSection
import app.coco.cloud.CloudApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A person's own Firebase project: two files from Google's site turn on Google's push. */
@Composable
fun FirebaseSection(app: CloudApp) {
  val context = LocalContext.current
  val uris = LocalUriHandler.current
  val scope = rememberCoroutineScope()
  val onServer by app.registration.firebaseProject.collectAsStateWithLifecycle()
  var onPhone by remember { mutableStateOf(FirebaseSettings.of(context)?.projectId) }
  var said by remember { mutableStateOf<String?>(null) }
  var working by remember { mutableStateOf(false) }

  fun work(block: suspend () -> String?) = scope.launch {
    working = true
    said = runCatching { block() }.getOrElse { it.message ?: "That didn't work." }
    onPhone = FirebaseSettings.of(context)?.projectId
    working = false
  }

  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { files ->
    if (files.isNotEmpty()) work { takeFirebase(app, files.map { readJson(context, it) }) }
  }

  SettingsSection("Google push with your Firebase") {
    if (onPhone != null && onPhone == onServer) {
      Text("Project $onPhone")
      TextButton({
        work {
          CocoPush.choose(context, "socket")
          app.api.removeFirebase()
          FirebaseSettings.save(context, null)
          app.register()
          null
        }
      }, enabled = !working) { Text("Remove") }
    } else {
      SettingsNote("Google push needs a project of your own at Google. It is free, and there is no permanent notification then.")
      Text("1. At Firebase, make a project and add an Android app to it, named ${context.packageName}. Download google-services.json.")
      SecondaryButton({ uris.openUri("https://console.firebase.google.com") }) { Text("Open Firebase") }
      Text("2. There, under Project settings, Service accounts, tap Generate new private key.")
      Text("3. Choose both files here.")
      if (onPhone != null) SettingsNote("Still missing: the private key of $onPhone.")
      else if (onServer != null) SettingsNote("Still missing: the google-services.json of $onServer.")
      SecondaryButton({
        try {
          picker.launch(arrayOf("application/json", "application/octet-stream", "text/plain"))
        } catch (_: ActivityNotFoundException) {
          said = "This phone has no app to choose files with."
        }
      }, enabled = !working) { Text(if (working) "One moment…" else "Choose files") }
    }
    said?.let { SettingsNote(it, error = true) }
  }
}

/** Takes one of the two files or both. Null when that went well; Google's push is used once both are there. */
internal suspend fun takeFirebase(app: CloudApp, files: List<JsonObject>): String? {
  for (file in files) {
    if ("project_info" in file) {
      val settings = FirebaseSettings.parse(file, app.packageName) ?: return "That project has no app named ${app.packageName}. Add it there, and download the file again."
      FirebaseSettings.save(app, settings)
    } else if ((file["type"] as? JsonPrimitive)?.content == "service_account") {
      app.api.setFirebase(file)
    } else {
      return "That is neither google-services.json nor the private key."
    }
  }
  app.registration.register()
  val phone = FirebaseSettings.of(app)?.projectId
  val server = app.registration.firebaseProject.value
  if (phone == null || server == null) return null
  if (phone != server) return "The two files are of different projects: $phone and $server."
  CocoPush.choose(app, "fcm")
  return null
}

private suspend fun readJson(context: Context, uri: Uri): JsonObject = withContext(Dispatchers.IO) {
  val text = context.contentResolver.openInputStream(uri)?.use { input ->
    val bytes = ByteArray(200_000)
    var size = 0
    while (size < bytes.size) size += input.read(bytes, size, bytes.size - size).also { if (it < 0) return@use bytes.decodeToString(0, size) }
    null
  }
  runCatching { Json.parseToJsonElement(text!!) as JsonObject }.getOrElse { throw IllegalArgumentException("That isn't one of the two files.") }
}
