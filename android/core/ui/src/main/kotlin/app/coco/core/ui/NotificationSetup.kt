package app.coco.core.ui

import android.content.ActivityNotFoundException
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.coco.core.push.CocoPush
import app.coco.core.push.PushAvailability
import app.coco.core.push.PushOption
import app.coco.core.push.PushRequest

/**
 * The first start of an app with more than one way to get notifications: a card for each, the best one that works here
 * already picked. [text] says what the notifications are for in this app. Shown while [CocoPush.choice] is null.
 */
@Composable
fun NotificationSetupScreen(text: String, onDone: () -> Unit) {
  val context = LocalContext.current
  // The server may say what it can do only after this has opened.
  val server by CocoPush.registrar.server.collectAsStateWithLifecycle()
  var visits by remember { mutableIntStateOf(0) } // back from installing Coco Push: look again
  LifecycleResumeEffect(Unit) {
    visits++
    onPauseOrDispose {}
  }
  val options = remember(server, visits) { CocoPush.options(context) }
  var tapped by rememberSaveable { mutableStateOf<String?>(null) }
  val picked = (options.firstOrNull { it.isAvailable && it.transport.id == tapped } ?: options.firstOrNull { it.isAvailable })?.transport?.id
  var request by remember { mutableStateOf<PushRequest?>(null) }

  Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
    Column(
      Modifier.weight(1f).widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      BrandName(Modifier.padding(bottom = 8.dp))
      Text("How should notifications arrive?", style = MaterialTheme.typography.headlineSmall)
      Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
      TransportCards(options, picked, onPick = { tapped = it })
      SettingsNote("You can change this in Settings at any time.")
    }
    PrimaryButton(
      enabled = picked != null,
      onClick = {
        CocoPush.choose(context, picked!!)
        request = CocoPush.request(context, onlyOnce = true)
        if (request == null) onDone()
      },
      modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
    ) { Text("Continue") }
  }
  request?.let { RequestDialog(it, onClose = { request = null; onDone() }) }
}

/**
 * "Notifications" in Settings: the same choice (kept as it is tapped), what the chosen way is doing now, and what to do
 * when the server can't deliver it. [summaries]: this app's own words for a way, by its id.
 */
@Composable
fun NotificationSettingsSection(text: String, summaries: Map<String, String> = emptyMap()) {
  val context = LocalContext.current
  val choice by CocoPush.choice.collectAsStateWithLifecycle()
  val server by CocoPush.registrar.server.collectAsStateWithLifecycle()
  var request by remember { mutableStateOf<PushRequest?>(null) }
  var visits by remember { mutableIntStateOf(0) } // back from Android's settings: look again
  LifecycleResumeEffect(Unit) {
    visits++
    onPauseOrDispose {}
  }
  val options = remember(server, visits) { CocoPush.options(context) }
  val pending = remember(choice, visits) { CocoPush.request(context) }
  // What couldn't be asked at first start (nobody was signed in) is asked here, once.
  LaunchedEffect(pending != null) { if (pending != null) request = CocoPush.request(context, onlyOnce = true) }

  fun choose(id: String) {
    CocoPush.choose(context, id)
    request = CocoPush.request(context, onlyOnce = true)
  }

  SettingsSection("Notifications") {
    SettingsNote(text)
    TransportCards(options, choice, onPick = ::choose, summaries)
    val current = options.firstOrNull { it.transport.id == choice }
    if (current != null && !current.isAvailable) {
      val other = options.firstOrNull { it.isAvailable }
      SettingsNote("${current.transport.title} doesn't work here, so notifications may not arrive.", error = true)
      if (other != null) SecondaryButton(onClick = { choose(other.transport.id) }) { Text("Use “${other.transport.title}” instead") }
    } else if (current != null && server.has?.transport == choice) {
      val status by current.transport.status.collectAsStateWithLifecycle()
      SettingsNote("Now: ${status.text}")
    }
    if (pending != null) {
      SettingsNote(pending.text)
      SecondaryButton(onClick = { request = pending }) { Text(pending.button) }
    }
  }
  request?.let { RequestDialog(it, onClose = { request = null }) }
}

/**
 * Asks once, with the reason, for what the chosen way still needs from the person. For a screen only somebody signed in
 * sees: at first start, before sign-in, there may have been nothing to ask yet.
 */
@Composable
fun PushRequestPrompt() {
  val context = LocalContext.current
  val choice by CocoPush.choice.collectAsStateWithLifecycle()
  var request by remember { mutableStateOf<PushRequest?>(null) }
  LaunchedEffect(choice) { request = CocoPush.request(context, onlyOnce = true) }
  request?.let { RequestDialog(it, onClose = { request = null }) }
}

/** One card per way, best first; one that can't be used here says why and can't be picked. */
@Composable
private fun TransportCards(options: List<PushOption>, picked: String?, onPick: (String) -> Unit, summaries: Map<String, String> = emptyMap()) {
  val context = LocalContext.current
  Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    options.forEach {
      val missing = it.availability as? PushAvailability.Unavailable
      ChoiceCard(
        it.transport.title, summaries[it.transport.id] ?: it.transport.summary, selected = it.transport.id == picked, onClick = { onPick(it.transport.id) },
        unavailable = missing?.reason,
      )
      missing?.remedy?.let { (button, intent) ->
        SecondaryButton({
          try {
            context.startActivity(intent)
          } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "This phone has no browser.", Toast.LENGTH_LONG).show()
          }
        }) { Text(button) }
      }
    }
  }
}

/** The explanation before Android's own question. */
@Composable
private fun RequestDialog(request: PushRequest, onClose: () -> Unit) {
  val context = LocalContext.current
  fun close() {
    CocoPush.asked()
    onClose()
  }
  AlertDialog(
    onDismissRequest = ::close,
    title = { Text(request.title) },
    text = { Text(request.text) },
    confirmButton = {
      TextButton(onClick = {
        try {
          context.startActivity(request.intent)
        } catch (_: ActivityNotFoundException) {
          // A phone without this screen: nothing to allow.
        }
        close()
      }) { Text(request.button) }
    },
    dismissButton = { TextButton(onClick = ::close) { Text("Not now") } },
  )
}
