package app.coco.assistant.quick

import android.os.SystemClock
import android.util.Log
import app.coco.assistant.AssistantApp
import app.coco.assistant.account.LimitReached
import app.coco.assistant.account.NotConnected
import app.coco.assistant.call.AudioRoute
import app.coco.assistant.call.CallAudio
import app.coco.assistant.call.GptLive
import app.coco.assistant.call.MicrophoneBusy
import app.coco.assistant.call.VoiceLink
import app.coco.assistant.voice.Levels
import app.coco.assistant.voice.Speech
import app.coco.assistant.voice.Talk
import app.coco.core.speech.Recognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.IOException
import java.util.concurrent.Executor

/** One of the two that write down the same. All times are in ms since the button was pressed. */
data class Side(val text: String = "", val ready: Long? = null, val first: Long? = null, val last: Long? = null, val problem: String? = null) {
  /** Only another word counts as news, not another comma. */
  fun wrote(now: String, at: Long): Side {
    val new = words(now)
    return if (new == words(text)) copy(text = now) else copy(text = now, first = first ?: at, last = at)
  }
}

/** [began], [ended]: when the user spoke. [flashlight]: when it was switched, after the phone's words. */
data class SpeedState(
  val running: Boolean = false, val warm: Boolean = true, val began: Long? = null, val ended: Long? = null,
  val phone: Side = Side(), val live: Side = Side(), val flashlight: Long? = null, val problem: String? = null,
)

/** An experiment: how soon Telegram's TinyASR on the phone writes down what is said, next to GPT Live, from the same press and the same sound. */
class SpeedTest(private val app: AssistantApp) {
  private val scope = MainScope()
  private val oneAtATime = Mutex()
  private val _state = MutableStateFlow(SpeedState())
  val state: StateFlow<SpeedState> = _state
  val levels = Levels()
  private var test: Job? = null
  private var kept: Recognizer? = null

  /** The page is open, with the model on the phone: it is loaded before the button is pressed. */
  fun enter() = keep(_state.value.warm)

  /** Whether the model is in memory while the page is open. */
  fun keep(on: Boolean) {
    _state.update { it.copy(warm = on) }
    scope.launch(Dispatchers.Default) {
      oneAtATime.withLock {
        if (_state.value.warm) try {
          kept = kept ?: load()
        } catch (e: Exception) {
          Log.w("Coco", "The speech model doesn't load", e)
        } else forget()
      }
    }
  }

  /** [pressed]: when, as [SystemClock.elapsedRealtime]. */
  fun start(pressed: Long) {
    if (_state.value.running) return
    _state.update { SpeedState(running = true, warm = it.warm) }
    test = scope.launch(Dispatchers.Default) {
      try {
        oneAtATime.withLock { run(pressed) }
      } finally {
        levels.user = 0f
        _state.update { it.copy(running = false) }
      }
    }
  }

  /** Another can begin once the call is put away: its times would be wrong otherwise. */
  fun stop() {
    test?.cancel()
  }

  /** The page is left. */
  fun leave() {
    stop()
    scope.launch(Dispatchers.Default) { oneAtATime.withLock { forget() } }
  }

  private fun load() = app.languages.ready()?.let { Recognizer(it.asr, it.finder) } ?: throw IOException("The model isn't on this phone.")

  private fun forget() {
    kept?.close()
    kept = null
  }

  private suspend fun run(pressed: Long) {
    val clock = { SystemClock.elapsedRealtime() - pressed }
    val route = AudioRoute(app)
    val talk = Talk(SystemClock::elapsedRealtime, levels, null, Executor { it.run() }, {}, {})
    val ear = QuickEar { said -> wrote(said, clock()) }
    val spoken = Spoken(clock)
    var audio: CallAudio? = null
    var link: VoiceLink? = null
    try {
      coroutineScope {
        val running = launch(Dispatchers.IO) { onPhone(ear, clock) }
        route.open()
        val sound = CallAudio(app, talk, silent = true) { piece ->
          spoken.hear(piece)
          ear.hear(piece)
        }.also { audio = it }
        sound.listen()
        val voice = VoiceLink(
          app, sound,
          onConnected = {
            talk.connected()
            _state.update { it.copy(live = it.live.copy(ready = it.live.ready ?: clock())) }
          },
          onLost = { _state.update { it.copy(live = it.live.copy(problem = LOST)) } },
        ).also { link = it }
        val calling = launch { live(voice, clock) }
        while (!over(clock())) delay(50)
        running.cancel()
        calling.cancel()
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Coco", "The speed test failed", e)
      _state.update { it.copy(problem = if (e is MicrophoneBusy) "Another app is using the microphone." else e.message ?: "It didn't work.") }
    } finally {
      audio?.stop()
      link?.close()
      audio?.close()
      route.close()
    }
  }

  private suspend fun onPhone(ear: QuickEar, clock: () -> Long) {
    var model: Recognizer? = null
    try {
      model = kept ?: load()
      _state.update { it.copy(phone = it.phone.copy(ready = clock())) }
      model.start(ENGLISH, quick = true).use { speech -> runInterruptible { ear.run(speech::hear) } }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Coco", "The speech model failed", e)
      _state.update { it.copy(phone = it.phone.copy(problem = e.message ?: "It didn't work.")) }
    } finally {
      if (_state.value.warm) kept = model else {
        model?.close()
        kept = null
      }
    }
  }

  private suspend fun live(voice: VoiceLink, clock: () -> Long) = try {
    val turns = StringBuilder()
    var turn = ""
    fun show() = _state.update { it.copy(live = it.live.wrote("$turns $turn".trim(), clock())) }
    GptLive(app.http, app.chatGpt).call(voice.offer(), SILENT, object : GptLive.Listener {
      override suspend fun onAnswer(sdp: String) = voice.answer(sdp)
      override fun onText(mine: Boolean, text: String) {
        if (!mine) return
        turn += text
        show()
      }

      override fun onTurn(mine: Boolean, whole: String) {
        if (!mine) return
        turns.append(' ').append(whole.ifBlank { turn })
        turn = ""
        show()
      }

      override fun onRequest(id: String, text: String) = Unit
    })
    throw IOException("It hung up")
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    Log.w("Coco", "GPT Live failed", e)
    val why = when (e) {
      is NotConnected -> e.message ?: "Set up Live conversation in Coco Cloud first."
      is LimitReached -> "The ChatGPT plan's limit is used up for now."
      is IOException -> LOST
      else -> e.message ?: "It didn't work."
    }
    _state.update { it.copy(live = it.live.copy(problem = why)) }
  }

  private fun wrote(said: String, at: Long) {
    _state.update { it.copy(phone = it.phone.wrote(said, at)) }
    val on = flashlight(said) ?: return
    if (_state.value.flashlight != null) return
    _state.update { it.copy(flashlight = at) }
    scope.launch { app.phone.tools.first { it.name == "flashlight" }.run(buildJsonObject { put("on", JsonPrimitive(on)) }) }
  }

  /** One sentence is enough, once both have written it down. */
  private fun over(now: Long): Boolean {
    val state = _state.value
    val ended = state.ended ?: return now > PATIENCE_MS
    fun Side.done() = problem != null || last.let { it != null && now - it > SETTLED_MS }
    return now - ended > if (state.phone.done() && state.live.done()) SETTLED_MS else GIVEN_UP_MS
  }

  /** When the user speaks: from the first of a few loud pieces, as the touch on the button can be heard too, to the last loud one. */
  private inner class Spoken(private val clock: () -> Long) {
    private val speech = Speech(clock)
    private val louds = ArrayDeque<Long>()

    fun hear(piece: ShortArray) {
      val now = clock()
      val before = speech.spoke
      speech.hear(piece)
      if (speech.spoke == before) return
      louds += now
      while (now - louds.first() > 400) louds.removeFirst()
      if (louds.size < 12 && _state.value.began == null) return
      _state.update { it.copy(began = it.began ?: louds.first(), ended = now) }
    }
  }

  private companion object {
    /** The model knows more languages, and would have to find out each time which one it is. */
    val ENGLISH = listOf("en")
    const val SILENT = "You only write down what you hear, in English. Never say anything, never answer, and never hand anything over."
    const val LOST = "No connection to GPT Live."
    const val PATIENCE_MS = 20_000L
    const val SETTLED_MS = 1_800L
    const val GIVEN_UP_MS = 10_000L
  }
}
