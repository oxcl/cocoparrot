package app.coco.messenger.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.core.ui.Accents
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.WithAccent
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.data.ChatLook
import app.coco.messenger.data.PrefsStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A chat in the colour the person gave it. */
@Composable
fun ChatLooks(look: ChatLook?, content: @Composable () -> Unit) = WithAccent(Accents.choices[look?.color], content)

/** What can stand behind a chat: nothing (""), one of these, drawn in the chat's colour, or a picture of the person's own. */
object Backgrounds {
  val drawn = listOf("" to "Plain", "soft" to "Soft", "dusk" to "Dusk", "circles" to "Circles", "dots" to "Dots", "waves" to "Waves")
  private const val PICTURE = "picture:"
  private const val LONGEST = 2000

  /** The most the server takes of one. */
  private const val MOST_SAVED = 1_400_000
  private val ID = Regex("[0-9a-f-]{36}")

  /** Another phone may have named it: only what is an id is a file of ours. */
  fun file(context: Context, background: String): File? =
    background.takeIf { it.startsWith(PICTURE) }?.removePrefix(PICTURE)?.takeIf { ID.matches(it) }?.let { File(folder(context), it) }

  fun has(context: Context, id: String) = file(context, PICTURE + id)?.exists() == true

  /** The picture as it goes to the server; null when it isn't here. */
  fun toSave(context: Context, id: String): ByteArray? {
    val file = file(context, PICTURE + id)?.takeIf { it.exists() } ?: return null
    if (file.length() <= MOST_SAVED) return file.readBytes()
    val image = picture(context, Uri.fromFile(file), LONGEST)?.asAndroidBitmap() ?: return null
    return listOf(75, 60, 40, 20).firstNotNullOfOrNull { quality -> jpeg(image, quality).takeIf { it.size <= MOST_SAVED } }
  }

  /** One that comes from the server; whole or not at all. */
  fun keepSaved(context: Context, id: String, picture: ByteArray) {
    val file = file(context, PICTURE + id) ?: return
    val part = File(file.path + ".part")
    part.writeBytes(picture)
    part.renameTo(file)
  }

  private fun jpeg(image: Bitmap, quality: Int) = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

  private fun folder(context: Context) = File(context.filesDir, "backgrounds").apply { mkdirs() }

  /** Keeps a copy of [uri], no larger than a screen needs. Those no chat has any more go. */
  suspend fun keep(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val used = (Cloud.looks.value.values.mapNotNull { it.background } + PrefsStore.current.value.background).mapNotNull { file(context, it)?.name }
    folder(context).listFiles()?.filter { it.name !in used }?.forEach { it.delete() }
    val image = picture(context, uri, LONGEST) ?: return@withContext null
    val name = UUID.randomUUID().toString()
    File(folder(context), name).writeBytes(jpeg(image.asAndroidBitmap(), 88))
    PICTURE + name
  }

  suspend fun load(context: Context, file: File, most: Int = LONGEST): ImageBitmap? = withContext(Dispatchers.IO) { picture(context, Uri.fromFile(file), most) }
}

/** Whether messages stand on something else than the plain page: theirs are then on a card, to be told from it. */
val LocalOnBackground = compositionLocalOf { false }

/** [content] with a chat's [background] behind it. */
@Composable
fun OnBackground(background: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Box(modifier) {
  ChatBackground(background, Modifier.matchParentSize())
  CompositionLocalProvider(LocalOnBackground provides background.isNotEmpty(), content = content)
}

/** Fills its place with [background]. [small]: in a sample of it. */
@Composable
fun ChatBackground(background: String, modifier: Modifier = Modifier, small: Boolean = false) {
  val context = LocalContext.current
  val page = MaterialTheme.colorScheme.background
  val accent = MaterialTheme.colorScheme.primary
  val file = remember(background) { Backgrounds.file(context, background) }
  if (file != null) {
    val image by produceState<ImageBitmap?>(null, file) { value = Backgrounds.load(context, file, if (small) 400 else 2000) }
    Box(modifier.background(page)) {
      // A little of the page over it, so that it stays behind the messages.
      val veil = page.copy(alpha = if (CocoTheme.colors.dark) 0.35f else 0.12f)
      image?.let { Image(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
      Box(Modifier.matchParentSize().background(veil))
    }
    return
  }
  Box(modifier.drawBehind { pattern(background, page, accent, if (small) 0.5f else 1f) })
}

private fun DrawScope.pattern(background: String, page: Color, accent: Color, scale: Float) {
  val faint = lerp(page, accent, 0.05f)
  val drawn = lerp(page, accent, 0.16f)
  when (background) {
    "soft" -> drawRect(Brush.verticalGradient(listOf(page, lerp(page, accent, 0.22f))))
    "dusk" -> drawRect(Brush.linearGradient(listOf(lerp(page, Accents.choices.getValue("purple").fill, 0.24f), lerp(page, accent, 0.10f), lerp(page, Accents.Orange.fill, 0.26f)), Offset.Zero, Offset(size.width, size.height)))
    "circles" -> {
      drawRect(faint)
      // Always the same ones, wherever the chat is as large.
      val spots = listOf(0.1f to 0.08f, 0.85f to 0.16f, 0.45f to 0.32f, 0.02f to 0.5f, 0.95f to 0.55f, 0.35f to 0.7f, 0.8f to 0.86f, 0.12f to 0.93f)
      spots.forEachIndexed { i, (x, y) -> drawCircle(drawn, (46 + 23 * (i % 4)).dp.toPx() * scale * scale, Offset(x * size.width, y * size.height), alpha = 0.55f) }
    }
    "dots" -> {
      drawRect(faint)
      val step = 22.dp.toPx() * scale
      var y = step / 2
      var odd = false
      while (y < size.height) {
        var x = if (odd) step else step / 2
        while (x < size.width) {
          drawCircle(drawn, 2.dp.toPx() * scale, Offset(x, y))
          x += step
        }
        y += step
        odd = !odd
      }
    }
    "waves" -> {
      drawRect(faint)
      val apart = 34.dp.toPx() * scale
      val long = 120.dp.toPx() * scale
      val high = 7.dp.toPx() * scale
      var y = apart / 2
      while (y < size.height + high) {
        val line = Path().apply {
          moveTo(0f, y)
          var x = 0f
          while (x < size.width) {
            x += 6.dp.toPx() * scale
            lineTo(x, y + high * sin(x / long * 2 * PI).toFloat())
          }
        }
        drawPath(line, drawn, style = Stroke(1.5.dp.toPx() * scale))
        y += apart
      }
    }
    else -> drawRect(page)
  }
}

/** The backgrounds as small chats, side by side, and a tile for a picture of one's own. With [usual] the first is the one every chat has, [selected] null. */
@Composable
fun BackgroundPicker(selected: String?, onSelect: (String?) -> Unit, usual: String? = null, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri -> if (uri != null) scope.launch { Backgrounds.keep(context, uri)?.let(onSelect) } }
  Row(modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    if (usual != null) Sample("Like the others", selected == null, { onSelect(null) }, plain = usual.isEmpty()) { ChatBackground(usual, Modifier.matchParentSize(), small = true) }
    Backgrounds.drawn.forEach { (id, name) -> Sample(name, selected == id, { onSelect(id) }, plain = id.isEmpty()) { ChatBackground(id, Modifier.matchParentSize(), small = true) } }
    val own = selected?.takeIf { Backgrounds.file(context, it) != null }
    Sample("Your picture", own != null, { picker.launch(PickVisualMediaRequest(ImageOnly)) }, messages = own != null) {
      if (own != null) ChatBackground(own, Modifier.matchParentSize(), small = true)
      else Icon(Icons.Outlined.AddPhotoAlternate, null, Modifier.align(Alignment.Center), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun Sample(name: String, selected: Boolean, onClick: () -> Unit, messages: Boolean = true, plain: Boolean = false, background: @Composable BoxScope.() -> Unit) {
  val shape = RoundedCornerShape(14.dp)
  Column(Modifier.width(78.dp).clip(shape).selectable(selected, role = Role.RadioButton, onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(
      Modifier.fillMaxWidth().height(104.dp).clip(shape).background(MaterialTheme.colorScheme.background)
        .border(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else CocoTheme.colors.divider, shape),
    ) {
      background()
      if (messages) Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom)) {
        Box(Modifier.size(34.dp, 14.dp).background(if (plain) CocoTheme.colors.quiet else CocoTheme.colors.card, RoundedCornerShape(7.dp)))
        Box(Modifier.align(Alignment.End).size(40.dp, 14.dp).background(CocoTheme.colors.mine, RoundedCornerShape(7.dp)))
      }
    }
    Text(name, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
