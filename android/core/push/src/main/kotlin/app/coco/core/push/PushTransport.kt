package app.coco.core.push

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.util.ServiceLoader

/** How the server reaches this phone, as the server is told: the transport's id, and its address when it has one. */
@Serializable
data class PushRegistration(val transport: String, val token: String? = null)

/** Whether a transport can be used on this phone, in this build. */
sealed interface PushAvailability {
  data object Available : PushAvailability
  /** [reason] is a whole sentence, shown to the person. [remedy]: what they can do about it, and its button. */
  data class Unavailable(val reason: String, val remedy: Pair<String, Intent>? = null) : PushAvailability
}

/** What a transport is doing now. [ok] is false when notifications don't arrive at the moment. */
data class PushStatus(val text: String, val ok: Boolean = true)

/** Something Android lets only the person allow, which a transport works better with. Asked once, with [text] as the why. */
data class PushRequest(val title: String, val text: String, val button: String, val intent: Intent)

/**
 * One way messages from the server reach this phone. Everything around it (the choice, telling the server, reading a
 * message, showing the notification) is shared: [CocoPush] holds it, and a transport hands each message to
 * [CocoPush.dispatch]. A new way is one more implementation here and one more sender in
 * `packages/push` on the server, under the same [id].
 */
interface PushTransport {
  /** What the server calls it: "fcm", "unified", "socket", "none". */
  val id: String

  val title: String

  /** One or two plain sentences: how it works and what it costs. */
  val summary: String

  /** The recommended one is the available one with the highest rank. */
  val rank: Int

  /** Needs nothing from the server, so every server can do it. */
  val withoutServer: Boolean get() = false

  /** Left out for the rest of the process when the app starts right after a crash. */
  val skippedAfterCrash: Boolean get() = false

  val status: StateFlow<PushStatus>

  fun availability(context: Context): PushAvailability = PushAvailability.Available

  /** What to tell the server; null when this phone can't be reached this way right now (asked again at the next start). */
  suspend fun registration(context: Context): PushRegistration?

  /** Listen. Called when the server uses this transport, at every start of the app and whenever it is opened: harmless when running. */
  fun start(context: Context)

  /** Stop listening and give up the address. */
  fun stop(context: Context)

  /** What the person could still allow to make it reliable, or null. */
  fun request(context: Context): PushRequest? = null

  companion object {
    /**
     * The transports that come with the build as their own module (core:push-fcm, core:push-unified). They are found, not named: a build
     * without the module simply doesn't have the option.
     */
    fun discover(): List<PushTransport> =
      // Exactly this form: R8 replaces it with direct constructor calls.
      ServiceLoader.load(PushTransport::class.java, PushTransport::class.java.classLoader).iterator().asSequence().toList()
  }
}
