package app.coco.assistant.account

import android.util.Log
import app.coco.core.auth.TokenCipher
import app.coco.core.cloud.LiveAccess
import app.coco.core.cloud.NoLiveModelException
import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Whether there is a live model to talk with. [Out.why]: in words for the user, if that is known. */
sealed interface LiveState {
  data object Asking : LiveState
  data object In : LiveState
  data class Out(val why: String? = null) : LiveState
}

/** Live conversation has to be set up in Coco Cloud first. The message says what is missing, if that is known. */
class NotConnected(why: String? = null) : Exception(why)

/**
 * The user's ChatGPT plan, as Coco Cloud lends it for some days ([ask]): the sign-in is there, once for all apps, and is renewed on their
 * server. What was lent is kept on this phone, sealed with a key that never leaves it, so that a conversation begins without asking.
 */
class ChatGpt(
  private val store: KeyValueStore,
  private val cipher: TokenCipher,
  private val scope: CoroutineScope,
  private val clock: () -> Long = System::currentTimeMillis,
  private val ask: suspend (refused: String?) -> LiveAccess,
) {
  private val oneAtATime = Mutex()
  private val _state = MutableStateFlow(if (read() == null) LiveState.Asking else LiveState.In)
  val state: StateFlow<LiveState> = _state

  /** Asks Coco Cloud again, where something else may have been chosen meanwhile. Without an answer things stay as they are. */
  fun check() {
    scope.launch {
      oneAtATime.withLock {
        try {
          borrow(null)
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Log.w("Coco", "Coco Cloud didn't lend ChatGPT", e)
        }
      }
    }
  }

  /**
   * What a call on the plan carries. [refused]: the `Authorization` ChatGPT just didn't take, which can happen long before its time is
   * over. Throws [NotConnected] when there is no live model.
   */
  suspend fun headers(refused: String? = null): Map<String, String> {
    // Kept even if whoever asked leaves meanwhile.
    val access = scope.async {
      oneAtATime.withLock {
        val kept = read()
        val good = kept != null && refused != "Bearer ${kept.access}" && kept.until.let { it == null || it - clock() > SPARE_MS }
        if (good) kept else borrow(refused?.removePrefix("Bearer "))
      }
    }.await()
    return mapOf("Authorization" to "Bearer ${access!!.access}", "chatgpt-account-id" to access.account)
  }

  private suspend fun borrow(refused: String?): LiveAccess = try {
    ask(refused).also {
      write(it)
      _state.value = LiveState.In
    }
  } catch (e: NoLiveModelException) {
    write(null)
    _state.value = LiveState.Out(e.message)
    throw NotConnected(e.message)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    if (read() == null) _state.value = LiveState.Out(if (e is IOException) "Coco Cloud can't be reached right now." else e.message)
    throw e
  }

  /** Also null when it can't be opened: a backup from another phone. */
  private fun read(): LiveAccess? =
    runCatching { store.getString(KEY)?.let { CocoJson.decodeFromString<LiveAccess>(cipher.decrypt(Base64.getDecoder().decode(it)).decodeToString()) } }.getOrNull()

  private fun write(access: LiveAccess?) =
    store.putString(KEY, access?.let { Base64.getEncoder().encodeToString(cipher.encrypt(CocoJson.encodeToString(it).encodeToByteArray())) })

  private companion object {
    const val SPARE_MS = 5 * 60_000L
    const val KEY = "login"
  }
}
