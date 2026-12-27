package app.coco.jobs.ui

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.SecondaryButton
import app.coco.jobs.data.Change
import app.coco.jobs.data.Photos
import app.coco.jobs.data.failure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The photo for CVs, saved at once and apart from the form around it. [photo] names the file the server has; "" for none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhotoCard(photo: String) {
  val context = LocalContext.current
  val repo = LocalServer.current.profile
  val undo = LocalUndo.current
  val scope = rememberCoroutineScope()
  var busy by remember { mutableStateOf(false) }
  var error by remember { mutableStateOf<String?>(null) }
  var picture by remember(photo) { mutableStateOf<ImageBitmap?>(null) }

  LaunchedEffect(photo) {
    if (photo.isNotEmpty()) error = failure {
      val bytes = repo.photoFile()
      picture = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
    }?.let { "The photo can't be shown: $it" }
  }

  fun run(done: String, change: suspend () -> Change) {
    busy = true
    error = null
    scope.launch {
      error = failure { undo.offer(done, change()) }?.let { "Not saved: $it" }
      busy = false
    }
  }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
    if (uri != null) run("Photo saved") { repo.savePhoto(Photos.read(context, uri)) }
  }

  PaddedCard {
    Text("Photo", style = MaterialTheme.typography.titleMedium)
    picture?.let {
      Image(it, "Your photo for CVs", Modifier.width(120.dp).aspectRatio(Photos.WIDTH / Photos.HEIGHT.toFloat()).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
    }
    Hint("It goes on a resume only where you want one: tell Coco on a job, like “put my photo on resumes for jobs in Armenia”. It is never on your website.")
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (!keepsFiles()) Hint(NO_FILES)
    else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      SecondaryButton(enabled = !busy, onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
        Text(if (busy) "Saving…" else if (photo.isEmpty()) "Choose a photo" else "Choose another")
      }
      if (photo.isNotEmpty()) SecondaryButton(enabled = !busy, onClick = { run("Photo taken away") { repo.deletePhoto() } }) { Text("Take it away") }
    }
  }
}
