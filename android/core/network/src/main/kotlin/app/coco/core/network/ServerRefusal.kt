package app.coco.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why the server answers nothing this app asks, whatever it is (workers/coco). OnboardingGate says it, the same in every app. */
enum class ServerRefusal(private val status: Int, private val code: String) {
  /** The server doesn't speak with a version this old any more. */
  TooOld(426, "app_too_old"),

  /** The app is turned off on the server. */
  Off(404, "app_off");

  companion object {
    private val _now = MutableStateFlow<ServerRefusal?>(null)
    val now: StateFlow<ServerRefusal?> = _now.asStateFlow()

    internal fun hear(e: ApiException) {
      _now.value = entries.find { it.status == e.status && it.code == e.code } ?: return
    }

    /** The app was turned on again. */
    fun over() {
      _now.value = null
    }
  }
}
