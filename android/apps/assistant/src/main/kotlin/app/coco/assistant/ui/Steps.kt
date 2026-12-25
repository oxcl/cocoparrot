package app.coco.assistant.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.coco.assistant.data.Step
import app.coco.core.network.CocoJson
import app.coco.core.ui.Inset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.Locale

/** What Coco did between two sentences, a quiet line each. Tapping one shows all about it, with the screen after it. */
@Composable
internal fun StepsView(steps: List<Step>, picture: suspend (String) -> ByteArray) = Column(Modifier.fillMaxWidth()) { steps.forEach { StepView(it, picture) } }

@Composable
private fun StepView(step: Step, picture: suspend (String) -> ByteArray) {
  var open by rememberSaveable(step.id) { mutableStateOf(false) }
  val quiet = MaterialTheme.colorScheme.onSurfaceVariant
  Column(Modifier.fillMaxWidth().animateContentSize()) {
    Row(
      Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClickLabel = if (open) "Show less" else "Show more") { open = !open }.heightIn(min = 40.dp).padding(vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (step.ok) Icon(Icons.Outlined.Check, "Done", Modifier.size(18.dp), quiet) else Icon(Icons.Outlined.ErrorOutline, "Failed", Modifier.size(18.dp), MaterialTheme.colorScheme.error)
      Text(titleOf(step), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = quiet)
      Text(step.ms?.let(::duration) ?: "not finished", style = MaterialTheme.typography.bodySmall, color = quiet)
    }
    if (open) Column(Modifier.padding(start = 26.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      SelectionContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          if (step.input != "{}") Inset("Asked for") { Text(step.input, style = MaterialTheme.typography.bodySmall) }
          Inset("Result") { Text(step.output.ifBlank { if (step.ms == null) "It never finished" else "Nothing to say" }, style = MaterialTheme.typography.bodySmall) }
        }
      }
      if (step.picture) Picture(step.id, picture)
    }
  }
}

@Composable
private fun Picture(step: String, load: suspend (String) -> ByteArray) {
  val image by produceState<Result<ImageBitmap>?>(null, step) {
    value = try {
      val jpeg = load(step)
      Result.success(withContext(Dispatchers.Default) { checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)).asImageBitmap() })
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Result.failure(e)
    }
  }
  image?.getOrNull()?.let { Image(it, "The screen after this", Modifier.widthIn(max = 280.dp).fillMaxWidth().clip(MaterialTheme.shapes.small), contentScale = ContentScale.FillWidth) }
    ?: Text(if (image == null) "Loading the picture…" else "The picture couldn't be loaded.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun duration(ms: Long) = if (ms < 1000) "$ms ms" else String.format(Locale.US, "%.1f s", ms / 1000f)

/** One step in a few words. */
internal fun titleOf(step: Step): String {
  val input = runCatching { CocoJson.parseToJsonElement(step.input) as JsonObject }.getOrDefault(JsonObject(emptyMap()))
  fun of(key: String) = (input[key] as? JsonPrimitive)?.content.orEmpty()
  return when (step.name) {
    "voice__ignore" -> "Not for Coco: ${of("heard")}"
    "voice__unfinished" -> "Waited for the rest of \"${of("heard")}\""
    "voice__act", "voice__tap" -> "Understood by itself"
    "voice__think" -> "Handed to ChatGPT"
    "voice__done" -> "Already done by the phone"
    "voice__stop" -> "Stop"
    "voice__choose" -> "Find it on the screen"
    "phone__open_app" -> "Open ${of("name")}"
    "phone__camera" -> "Open the camera"
    "phone__flashlight" -> if (of("on") == "true") "Flashlight on" else "Flashlight off"
    "phone__toggle_flashlight" -> "Flashlight on or off"
    "phone__timer" -> "Timer for ${of("seconds")} seconds"
    "phone__volume" -> "Volume to ${of("percent")}%"
    "phone__unlock" -> "Have the phone unlocked"
    "phone__close" -> "End the conversation"
    "phone__see" -> "Look at the screen"
    "phone__tap" -> Regex("^Done: tapped \"(.*?)\"\\. ").find(step.output)?.let { "Tap \"${it.groupValues[1]}\"" } ?: "Tap"
    "phone__type" -> "Write \"${of("text")}\""
    "phone__scroll" -> "Scroll ${of("direction")}"
    "phone__key" -> "Press ${of("key")}"
    else -> step.name.split("__", limit = 2).joinToString(": ") { it.replace('_', ' ') }.replaceFirstChar(Char::uppercase)
  }
}

/** Hands the [page] of a conversation to another app. */
internal suspend fun share(context: Context, page: ByteArray) {
  val file = withContext(Dispatchers.IO) { File(context.cacheDir, "shared").apply { mkdirs() }.resolve("coco-conversation.html").apply { writeBytes(page) } }
  val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
  val send = Intent(Intent.ACTION_SEND).setType("text/html").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
  send.clipData = ClipData.newRawUri(null, uri)
  context.startActivity(Intent.createChooser(send, null))
}
