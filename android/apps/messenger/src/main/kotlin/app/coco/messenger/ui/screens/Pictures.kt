package app.coco.messenger.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoTheme
import app.coco.messenger.mms.MmsPictures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The pictures that go with the message being written. */
class PickedPictures(private val get: () -> List<String>, private val set: (List<String>) -> Unit, val pick: () -> Unit) {
  var uris: List<Uri>
    get() = get().map(Uri::parse)
    set(value) = set(value.map { it.toString() })
}

/** Android's own picker gives them, so the app needs no permission for the rest. */
@Composable
fun rememberPickedPictures(vararg keys: Any?): PickedPictures {
  var picked by rememberSaveable(*keys) { mutableStateOf(emptyList<String>()) }
  val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(MmsPictures.MOST)) { new ->
    picked = (picked + new.map { it.toString() }).distinct().take(MmsPictures.MOST)
  }
  return PickedPictures({ picked }, { picked = it }) { picker.launch(PickVisualMediaRequest(ImageOnly)) }
}

/** Each with a button to take it out again. */
@Composable
fun PickedRow(pictures: PickedPictures, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    pictures.uris.forEach { uri ->
      val shown by produceState<ImageBitmap?>(null, uri) { value = withContext(Dispatchers.IO) { picture(context, uri, 400) } }
      Box(Modifier.size(84.dp).clip(MaterialTheme.shapes.medium).background(CocoTheme.colors.quiet)) {
        shown?.let { Image(it, "Picture to send", Modifier.matchParentSize(), contentScale = ContentScale.Crop) }
        IconButton({ pictures.uris -= uri }, Modifier.align(Alignment.TopEnd).size(40.dp)) {
          Icon(Icons.Outlined.Close, "Remove", Modifier.background(CocoTheme.colors.card, CircleShape).padding(4.dp).size(16.dp))
        }
      }
    }
  }
}
