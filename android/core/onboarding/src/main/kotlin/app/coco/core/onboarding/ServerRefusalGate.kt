package app.coco.core.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.cloud.CloudSync
import app.coco.core.cloud.CocoCloud
import app.coco.core.cloud.openCloud
import app.coco.core.network.ServerRefusal
import app.coco.core.update.UpdatePage

/** The app, or why its server doesn't answer it any more: it is too old, or turned off there. Either can wait; what is on the phone goes on. */
@Composable
internal fun ServerRefusalGate(appName: String, content: @Composable () -> Unit) {
  val refusal by ServerRefusal.now.collectAsStateWithLifecycle()
  var later by remember(refusal) { mutableStateOf(false) }
  if (refusal == ServerRefusal.TooOld && !later) {
    BackHandler { later = true }
    return UpdatePage(appName, "Your server is newer than this app and doesn't speak with this version any more.") { later = true }
  }
  content()
  if (refusal != ServerRefusal.Off || later) return
  val context = LocalContext.current
  // Back from Coco Cloud, where it may be on by now.
  LifecycleResumeEffect(Unit) {
    CloudSync.sharedOrNull?.check()
    onPauseOrDispose {}
  }
  AlertDialog(
    onDismissRequest = { later = true },
    title = { Text("$appName is turned off") },
    text = { Text("It is off on your server, so nothing is synced. Turn it on in Coco Cloud, under Apps. What you have stays.") },
    confirmButton = { TextButton({ openCloud(context, CocoCloud.APPS) }) { Text("Open Coco Cloud") } },
    dismissButton = { TextButton({ later = true }) { Text("Not now") } },
  )
}
