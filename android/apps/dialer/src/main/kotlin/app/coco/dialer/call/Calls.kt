@file:Suppress("DEPRECATION") // Call.state and CallAudioState: their successors need Android 12 and 14.

package app.coco.dialer.call

import android.net.Uri
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Phase { Ringing, Waiting, ChooseSim, Dialing, Active, Held, Ended }

/** One call as the screen shows it. */
data class OneCall(
  val id: Int,
  val number: String,
  /** What the network says about who it is; the contacts know better. */
  val networkName: String,
  val phase: Phase,
  /** Since when it is connected; 0 before that. */
  val since: Long = 0,
  /** Several calls that were merged into one. */
  val conference: Boolean = false,
  val canHold: Boolean = false,
  val canMerge: Boolean = false,
  /** The rest of a number with a pause in it ("…;123"), waiting to be sent. */
  val waitingDigits: String? = null,
  /** Why it ended, when there is something to say. */
  val ending: String? = null,
  val onSim: String? = null,
)

data class Sim(val handle: PhoneAccountHandle, val name: String)

data class Sound(val muted: Boolean = false, val route: Int = CallAudioState.ROUTE_EARPIECE, val routes: Int = CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER)

/** What the call screen can do to the calls: the phone's, or a test's. */
interface CallControl {
  fun answer(id: Int)
  fun decline(id: Int)
  fun end(id: Int)
  fun hold(id: Int, on: Boolean)
  fun merge(id: Int)
  fun tone(id: Int, key: Char)
  fun sendWaiting(id: Int, send: Boolean)
  fun chooseSim(id: Int, sim: Sim)
  fun mute(on: Boolean)
  fun route(route: Int)
}

/** The calls of this moment. [CallService] fills it; the call screen, the notification and the bar on the home screen show it. */
object Calls : CallControl {
  private val _all = MutableStateFlow<List<OneCall>>(emptyList())
  val all: StateFlow<List<OneCall>> = _all.asStateFlow()

  private val _sound = MutableStateFlow(Sound())
  val sound: StateFlow<Sound> = _sound.asStateFlow()

  var service: CallService? = null
  private val calls = LinkedHashMap<Int, Call>()
  private val waiting = HashMap<Int, String>()
  private var nextId = 1

  private val callback = object : Call.Callback() {
    override fun onStateChanged(call: Call, state: Int) = publish()
    override fun onDetailsChanged(call: Call, details: Call.Details) = publish()
    override fun onParentChanged(call: Call, parent: Call?) = publish()
    override fun onChildrenChanged(call: Call, children: MutableList<Call>) = publish()
    override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) = publish()
    override fun onPostDialWait(call: Call, remainingPostDialSequence: String) {
      calls.entries.firstOrNull { it.value == call }?.let { waiting[it.key] = remainingPostDialSequence }
      publish()
    }
  }

  fun added(call: Call) {
    calls[nextId++] = call
    call.registerCallback(callback)
    publish()
  }

  fun removed(call: Call) {
    call.unregisterCallback(callback)
    calls.entries.firstOrNull { it.value == call }?.key?.let { calls -= it; waiting -= it }
    publish()
  }

  /** The phone let go of the service: whatever it didn't say any more, there is no call left. */
  fun over() {
    calls.values.forEach { it.unregisterCallback(callback) }
    calls.clear()
    waiting.clear()
    publish()
  }

  fun soundChanged(state: CallAudioState?) {
    if (state != null) _sound.value = Sound(state.isMuted, state.route, state.supportedRouteMask)
  }

  private fun publish() {
    // The parts of a conference are shown as the conference.
    _all.value = calls.filterValues { it.parent == null }.map { (id, call) -> show(id, call) }
    service?.changed()
  }

  private fun show(id: Int, call: Call): OneCall {
    val details = call.details
    val phase = when (call.state) {
      Call.STATE_RINGING, Call.STATE_SIMULATED_RINGING -> if (calls.values.any { it != call && it.state in setOf(Call.STATE_ACTIVE, Call.STATE_HOLDING, Call.STATE_DIALING) }) Phase.Waiting else Phase.Ringing
      Call.STATE_SELECT_PHONE_ACCOUNT -> Phase.ChooseSim
      Call.STATE_ACTIVE -> Phase.Active
      Call.STATE_HOLDING -> Phase.Held
      Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING -> Phase.Ended
      else -> Phase.Dialing
    }
    return OneCall(
      id = id,
      number = details.handle?.takeIf { details.handlePresentation == TelecomManager.PRESENTATION_ALLOWED && it.scheme == "tel" }?.schemeSpecificPart.orEmpty(),
      networkName = when {
        details.handle?.scheme == "voicemail" -> "Voicemail"
        details.callerDisplayNamePresentation == TelecomManager.PRESENTATION_ALLOWED -> details.callerDisplayName.orEmpty()
        else -> ""
      },
      phase = phase,
      since = details.connectTimeMillis.coerceAtLeast(0),
      conference = details.hasProperty(Call.Details.PROPERTY_CONFERENCE),
      canHold = details.can(Call.Details.CAPABILITY_HOLD),
      canMerge = call.conferenceableCalls.isNotEmpty() || details.can(Call.Details.CAPABILITY_MERGE_CONFERENCE),
      waitingDigits = waiting[id]?.takeIf { phase == Phase.Active },
      ending = details.disconnectCause?.takeIf { phase == Phase.Ended }?.let(::describe),
      onSim = details.accountHandle?.let { service?.simName(it) },
    )
  }

  private fun describe(cause: DisconnectCause): String? = when (cause.code) {
    DisconnectCause.BUSY -> "Busy"
    DisconnectCause.ERROR, DisconnectCause.CONNECTION_MANAGER_NOT_SUPPORTED, DisconnectCause.RESTRICTED ->
      cause.description?.toString()?.ifEmpty { null } ?: cause.label?.toString()?.ifEmpty { null } ?: "The call didn't go through"
    else -> null
  }

  override fun answer(id: Int) { calls[id]?.answer(VideoProfile.STATE_AUDIO_ONLY) }
  override fun decline(id: Int) { calls[id]?.reject(false, null) }
  override fun end(id: Int) { calls[id]?.disconnect() }
  override fun hold(id: Int, on: Boolean) { calls[id]?.run { if (on) hold() else unhold() } }
  override fun merge(id: Int) {
    val call = calls[id] ?: return
    call.conferenceableCalls.firstOrNull()?.let(call::conference) ?: call.mergeConference()
  }
  override fun tone(id: Int, key: Char) { calls[id]?.run { playDtmfTone(key); stopDtmfTone() } }
  override fun sendWaiting(id: Int, send: Boolean) {
    waiting -= id
    calls[id]?.postDialContinue(send)
    publish()
  }
  override fun chooseSim(id: Int, sim: Sim) { calls[id]?.phoneAccountSelected(sim.handle, false) }
  override fun mute(on: Boolean) { service?.setMuted(on) }
  override fun route(route: Int) { service?.setAudioRoute(route) }

  fun sims(): List<Sim> = service?.sims().orEmpty()
}

/** The call the big part of the screen is about: the one that rings, else the one that is talked on, else what there is. */
fun List<OneCall>.main(): OneCall? =
  firstOrNull { it.phase == Phase.Ringing || it.phase == Phase.Waiting } ?: firstOrNull { it.phase == Phase.ChooseSim || it.phase == Phase.Dialing }
    ?: firstOrNull { it.phase == Phase.Active } ?: firstOrNull { it.phase == Phase.Held } ?: firstOrNull()

/** "tel:" with everything a number can hold: # would otherwise end it. */
fun telUri(number: String): Uri = Uri.fromParts("tel", number, null)
