package app.coco.messenger.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.coco.messenger.cloud.Cloud
import app.coco.messenger.data.Attachment
import app.coco.messenger.data.AttachmentKind
import app.coco.messenger.mms.MmsFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Loaded(val picture: ImageBitmap?)

/** A picture is shown, everything else is a line with its kind; a tap opens it in the phone's own app for it. Also what the server has. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AttachmentView(a: Attachment, onClick: (() -> Unit)?, onLongClick: (() -> Unit)?) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val tap = Modifier.clip(MaterialTheme.shapes.small)
    .combinedClickable(onClickLabel = "Open", onLongClick = onLongClick, onClick = { if (onClick != null) onClick() else scope.launch { open(context, a) } })
  if (a.state != Attachment.STORED) {
    return Text("${a.kind.one}: " + if (a.state == Attachment.WAITING) "still coming from the other phone…" else "only on the other phone")
  }
  if (a.kind == AttachmentKind.Picture) {
    val loaded by produceState<Loaded?>(null, a.uri, a.id) {
      val file = try {
        Cloud.file(context, a)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        null // a line then: a tap tries again
      }
      value = Loaded(file?.let { withContext(Dispatchers.IO) { picture(context, it, LONGEST) } })
    }
    val picture = loaded?.picture
    if (loaded == null) return Box(Modifier.fillMaxWidth().height(180.dp))
    // Its own shape, so that the corners are the picture's.
    if (picture != null) return Image(picture, "Picture", Modifier.heightIn(max = 380.dp).aspectRatio(picture.width.toFloat() / picture.height).then(tap))
  }
  Row(tap.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
    Icon(
      when (a.kind) {
        AttachmentKind.Picture -> Icons.Outlined.Image
        AttachmentKind.Video -> Icons.Outlined.PlayArrow
        AttachmentKind.Audio -> Icons.Outlined.GraphicEq
        AttachmentKind.Contact -> Icons.Outlined.Person
        AttachmentKind.File -> Icons.Outlined.AttachFile
      },
      null,
    )
    Text(a.kind.one)
  }
}

/** No longer than [most] pixels. Null for one Android can't read. */
internal fun picture(context: Context, uri: Uri, most: Int): ImageBitmap? = runCatching {
  ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
    val longest = maxOf(info.size.width, info.size.height)
    if (longest > most) decoder.setTargetSize(maxOf(1, info.size.width * most / longest), maxOf(1, info.size.height * most / longest))
  }.asImageBitmap()
}.getOrNull()

/** As a bubble needs it. */
private const val LONGEST = 1200

/** Hands a copy to the app for it. Not files of other kinds: anyone can send one, also an app to install. */
private suspend fun open(context: Context, a: Attachment) {
  try {
    if (a.kind == AttachmentKind.File && a.type != "application/pdf" && !a.type.endsWith("calendar")) throw ActivityNotFoundException()
    val from = Cloud.file(context, a)
    val file = withContext(Dispatchers.IO) {
      val ending = MimeTypeMap.getSingleton().getExtensionFromMimeType(a.type) ?: "bin"
      MmsFiles.new(context, "${a.kind.one}.$ending").also { f ->
        context.contentResolver.openInputStream(from)!!.use { data -> f.outputStream().use { data.copyTo(it) } }
      }
    }
    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(MmsFiles.uri(context, file), a.type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
  } catch (e: ActivityNotFoundException) {
    Toast.makeText(context, "No app here opens this kind of file", Toast.LENGTH_LONG).show()
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Toast.makeText(context, "Couldn't open it: ${e.message}", Toast.LENGTH_LONG).show()
  }
}
