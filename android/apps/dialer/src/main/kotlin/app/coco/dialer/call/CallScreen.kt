@file:Suppress("DEPRECATION") // CallAudioState: its successor needs Android 14.

package app.coco.dialer.call

import android.telecom.CallAudioState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CallEnd
import androidx.compose.material.icons.outlined.CallMerge
import androidx.compose.material.icons.outlined.Dialpad
import androidx.compose.material.icons.outlined.Headset
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PhoneInTalk
import androidx.compose.material.icons.outlined.SwapCalls
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.coco.core.ui.CocoAvatar
import app.coco.core.ui.CocoTheme
import app.coco.core.ui.NoticeCard
import app.coco.core.ui.PaddedCard
import app.coco.core.ui.PrimaryButton
import app.coco.core.ui.SecondaryButton
import app.coco.core.ui.SettingsNote
import app.coco.core.ui.Tones
import app.coco.core.ui.breakable
import app.coco.core.ui.colors
import app.coco.dialer.data.PeopleIndex
import app.coco.dialer.ui.Keypad
import app.coco.dialer.ui.lengthText
import kotlinx.coroutines.delay

/** The calls of this moment: who it is at the top, everything to do within the thumb's reach. */
@Composable
fun CallScreen(calls: List<OneCall>, sound: Sound, people: PeopleIndex?, control: CallControl, sims: () -> List<Sim>, onAddCall: () -> Unit) {
  val call = calls.main()
  Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    if (call != null) Column(Modifier.safeDrawingPadding().padding(16.dp).fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
      Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        calls.filter { it.id != call.id }.forEach { Other(it, callerName(it, people)) }
        Caller(call, people)
      }
      Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (call.phase) {
          Phase.Ringing, Phase.Waiting -> Ringing(call, control)
          Phase.ChooseSim -> ChooseSim(call, control, sims)
          Phase.Ended -> {}
          else -> Talking(call, calls, sound, control, onAddCall)
        }
      }
    }
  }
}

@Composable
private fun Caller(call: OneCall, people: PeopleIndex?) {
  val name = callerName(call, people)
  val person = people?.byNumber(call.number)
  CocoAvatar(name, Modifier.padding(top = 32.dp), size = 96.dp)
  Text(name.breakable(), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
  if (call.number.isNotEmpty() && name != call.number) {
    val label = person?.card?.phones?.firstOrNull { app.coco.dialer.data.sameNumber(it.value, call.number) }?.label.orEmpty()
    Text(listOf(label, call.number).filter { it.isNotEmpty() }.joinToString(" · "), textAlign = TextAlign.Center)
  }
  person?.card?.company?.takeIf { it.isNotEmpty() && it != name }?.let { Text(it, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) }
  Text(if (call.phase == Phase.Active && call.since > 0) sinceText(call.since) else phaseText(call), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  call.onSim?.let { SettingsNote(it) }
}

@Composable
private fun sinceText(since: Long): String {
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(since) {
    while (true) {
      now = System.currentTimeMillis()
      delay(1_000 - (now - since).coerceAtLeast(0) % 1_000)
    }
  }
  return lengthText((now - since).coerceAtLeast(0) / 1_000)
}

@Composable
private fun Other(call: OneCall, name: String) = PaddedCard {
  Text(name.breakable(), style = MaterialTheme.typography.titleMedium)
  Text(phaseText(call), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Ringing(call: OneCall, control: CallControl) {
  if (call.phase == Phase.Waiting) SettingsNote("Answering puts the other call on hold.", modifier = Modifier.fillMaxWidth())
  Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    BigButton("Decline", Icons.Outlined.CallEnd, red = true) { control.decline(call.id) }
    BigButton("Answer", Icons.Outlined.Call, red = false) { control.answer(call.id) }
  }
}

@Composable
private fun RowScope.BigButton(label: String, icon: ImageVector, red: Boolean, onClick: () -> Unit) {
  val (fill, ink) = if (red) MaterialTheme.colorScheme.run { errorContainer to onErrorContainer } else CocoTheme.colors.run { this.fill to onFill }
  Surface(onClick, Modifier.weight(1f).semantics { role = Role.Button }, shape = RoundedCornerShape(18.dp), color = fill, contentColor = ink) {
    Column(Modifier.heightIn(min = 96.dp).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
      Icon(icon, null, Modifier.size(34.dp))
      Text(label, style = MaterialTheme.typography.titleMedium)
    }
  }
}

@Composable
private fun ColumnScope.ChooseSim(call: OneCall, control: CallControl, sims: () -> List<Sim>) {
  sims().forEach { sim -> PrimaryButton({ control.chooseSim(call.id, sim) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Call) { Text(sim.name) } }
  SecondaryButton({ control.end(call.id) }, Modifier.fillMaxWidth()) { Text("Cancel") }
}

@Composable
private fun Talking(call: OneCall, calls: List<OneCall>, sound: Sound, control: CallControl, onAddCall: () -> Unit) {
  var keypad by rememberSaveable { mutableStateOf(false) }
  var typed by rememberSaveable(call.id) { mutableStateOf("") }
  val held = calls.firstOrNull { it.id != call.id && it.phase == Phase.Held }

  call.waitingDigits?.let { digits ->
    NoticeCard("Send $digits?", text = "The number has a pause before these.", tone = Tones.Amber)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
      SecondaryButton({ control.sendWaiting(call.id, false) }, Modifier.weight(1f)) { Text("Don't send") }
      PrimaryButton({ control.sendWaiting(call.id, true) }, Modifier.weight(1f)) { Text("Send") }
    }
  }
  val active = call.phase == Phase.Active
  Surface(shape = RoundedCornerShape(18.dp), color = CocoTheme.colors.card) {
    Column(Modifier.fillMaxWidth().padding(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      if (keypad) {
        if (typed.isNotEmpty()) Text(typed, Modifier.fillMaxWidth().padding(top = 6.dp), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Keypad(onKey = { typed += it; control.tone(call.id, it) })
      }
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Switch("Mute", Icons.Outlined.MicOff, sound.muted) { control.mute(!sound.muted) }
        Switch("Keypad", Icons.Outlined.Dialpad, keypad) { keypad = !keypad }
        Audio(sound, control)
      }
      if (!keypad) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (held != null) {
          Switch("Swap", Icons.Outlined.SwapCalls, false, enabled = active) { control.hold(held.id, false) }
          Switch("Merge", Icons.Outlined.CallMerge, false, enabled = call.canMerge) { control.merge(call.id) }
        } else {
          val onHold = call.phase == Phase.Held
          Switch("Hold", Icons.Outlined.Pause, onHold, enabled = onHold || (active && call.canHold)) { control.hold(call.id, !onHold) }
          Switch("Add call", Icons.Outlined.Add, false, enabled = active || onHold, onClick = onAddCall)
        }
      }
    }
  }
  Row(Modifier.padding(bottom = 12.dp)) { BigButton("End call", Icons.Outlined.CallEnd, red = true) { control.end(call.id) } }
}

/** Where the sound goes: a switch for the speaker, a menu when there is a headset to choose too. */
@Composable
private fun RowScope.Audio(sound: Sound, control: CallControl) {
  val near = listOf(
    Triple(CallAudioState.ROUTE_BLUETOOTH, "Bluetooth", Icons.Outlined.Bluetooth),
    Triple(CallAudioState.ROUTE_WIRED_HEADSET, "Headset", Icons.Outlined.Headset),
    Triple(CallAudioState.ROUTE_EARPIECE, "Phone", Icons.Outlined.PhoneInTalk),
    Triple(CallAudioState.ROUTE_SPEAKER, "Speaker", Icons.AutoMirrored.Outlined.VolumeUp),
  ).filter { sound.routes and it.first != 0 }
  if (sound.routes and CallAudioState.ROUTE_BLUETOOTH == 0) {
    val on = sound.route == CallAudioState.ROUTE_SPEAKER
    Switch("Speaker", Icons.AutoMirrored.Outlined.VolumeUp, on) { control.route(if (on) CallAudioState.ROUTE_WIRED_OR_EARPIECE else CallAudioState.ROUTE_SPEAKER) }
  } else {
    var open by remember { mutableStateOf(false) }
    val now = near.firstOrNull { it.first == sound.route } ?: near.first()
    Box(Modifier.weight(1f)) {
      Row { Switch(now.second, now.third, now.first == CallAudioState.ROUTE_SPEAKER) { open = true } }
      DropdownMenu(open, { open = false }) {
        near.forEach { (route, name, icon) -> DropdownMenuItem({ Text(name) }, { open = false; control.route(route) }, leadingIcon = { Icon(icon, null) }) }
      }
    }
  }
}

@Composable
private fun RowScope.Switch(label: String, icon: ImageVector, on: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
  val (fill, ink) = if (on) CocoTheme.colors.run { this.fill to onFill } else Color.Transparent to MaterialTheme.colorScheme.onSurface
  Surface(
    onClick, Modifier.weight(1f).semantics { role = Role.Button; selected = on }, enabled = enabled, shape = MaterialTheme.shapes.medium, color = fill,
    contentColor = if (enabled) ink else CocoTheme.colors.onAvatar.copy(alpha = 0.5f),
  ) {
    Column(Modifier.heightIn(min = 68.dp).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
      Icon(icon, null, Modifier.size(26.dp))
      Text(label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
    }
  }
}
