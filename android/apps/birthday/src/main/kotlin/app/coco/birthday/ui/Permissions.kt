package app.coco.birthday.ui

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

private fun granted(context: Context, permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/**
 * Runs an action once [permissions] are granted: at once when they are, else after asking. Declined: a short note, and
 * the action is dropped.
 */
@Composable
fun rememberPermissionGate(vararg permissions: String, whyNeeded: String): (() -> Unit) -> Unit {
  val context = LocalContext.current
  val messages = LocalMessages.current
  var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    val action = pending
    pending = null
    if (action != null) {
      if (permissions.all { p -> granted(context, p) }) action() else messages.tell(whyNeeded, problem = true)
    }
  }
  return { action ->
    if (permissions.all { granted(context, it) }) action()
    else {
      pending = action
      launcher.launch(arrayOf(*permissions))
    }
  }
}
