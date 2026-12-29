package app.coco.assistant.call

import android.os.SystemClock
import android.util.Log
import app.coco.assistant.AssistantApp
import app.coco.assistant.account.LimitReached
import app.coco.assistant.account.NotConnected
import app.coco.assistant.voice.Levels
import app.coco.assistant.voice.Line
import app.coco.assistant.voice.Talk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/** The conversation by voice, from the moment the card opens until it closes. */
class CallModel(private val app: AssistantApp) {
  private val scope = MainScope()
  private val oneAtATime = Mutex()
  private val _state = MutableStateFlow(CallState())
  val state: StateFlow<CallState> = _state
  val levels = Levels()
  private var call: Job? = null
  @Volatile private var talk: Talk? = null

  /** Listens at once and connects meanwhile. Does nothing while a call is running. */
  fun start() {
    if (call?.isActive == true) return
    _state.value = CallState()
    call = scope.launch(Dispatchers.Default) {
      // The one before may still be putting everything away.
      oneAtATime.withLock {
        _state.value = CallState()
        run()
      }
    }
  }

  fun stop() {
    call?.cancel()
    _state.update { it.ended().copy(over = false) }
  }

  fun toggleMute() {
    _state.update { it.copy(muted = !it.muted) }
    talk?.mute(_state.value.muted)
  }

  private class Lost : Exception()

  private suspend fun run() {
    val id = UUID.randomUUID().toString()
    val began = System.currentTimeMillis()
    val worker = Executors.newSingleThreadExecutor()
    val route = AudioRoute(app)
    val gpt = GptLive(app.http, app.chatGpt)
    val helping = AtomicReference<Job>()
    val recognise = app.voice.recogniser()
    if (recognise != null) worker.execute { runCatching { app.voice.print() }.onFailure { Log.w("Coco", "The voice can't be recognised", it) } }
    val now = Talk(
      SystemClock::elapsedRealtime, levels, recognise, worker,
      onLines = { lines -> _state.update { it.copy(lines = lines) } },
      onCut = { heard ->
        helping.get()?.cancel()
        gpt.tell(interrupted(heard))
      },
    )
    talk = now
    now.mute(_state.value.muted)
    var audio: CallAudio? = null
    var link: VoiceLink? = null
    var problem: Problem? = null
    try {
      coroutineScope {
        val running = this
        launch { app.chatGpt.headers() } // meanwhile, if Coco Cloud has to be asked; without a live model that is all there is to say
        route.open()
        val sound = CallAudio(app, now).also { audio = it }
        sound.listen()
        val lost = Job()
        val voice = VoiceLink(
          app, sound,
          onConnected = {
            now.connected()
            _state.update { if (it.phase == Phase.Connecting) it.copy(phase = Phase.Live) else it }
          },
          onLost = { lost.complete() },
        ).also { link = it }
        launch {
          lost.join()
          throw Lost()
        }
        launch {
          val since = SystemClock.elapsedRealtime()
          while (minOf(now.quiet, SystemClock.elapsedRealtime() - since) < FORGOTTEN_MS) delay(1_000)
          // Forgotten on the table: don't keep listening.
          stop()
        }
        val helper = Helper(app.http, app.chatGpt, app.phone.tools + goodbye(running))
        val name = app.settings.name
        gpt.call(voice.offer(), voiceInstructions(name), object : GptLive.Listener {
          override suspend fun onAnswer(sdp: String) = voice.answer(sdp)
          override fun onText(mine: Boolean, text: String) = now.wrote(mine, text)
          override fun onTurn(mine: Boolean, whole: String) {
            now.finished(mine, whole)
            app.history.keep(id, began, _state.value.lines)
          }

          /** A newer request takes the place of the last. */
          override fun onRequest(id: String, text: String) {
            val before = helping.get()
            helping.set(running.launch {
              before?.cancelAndJoin()
              _state.update { it.copy(working = true) }
              try {
                helper.help(text, _state.value.lines, helperInstructions(name)) { gpt.answer(id, it) }
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                Log.w("Coco", "The helper failed", e)
                gpt.answer(id, if (e is LimitReached) "The ChatGPT plan's limit is used up for now." else "This failed because of a technical problem.")
              } finally {
                _state.update { it.copy(working = false) }
              }
            })
          }
        })
        throw Lost() // it hung up
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      Log.w("Coco", "The call ended", e)
      problem = problemOf(e)
    } finally {
      talk = null
      val lines = now.over()
      _state.update { it.ended(problem) }
      audio?.stop()
      link?.close()
      audio?.close()
      route.close()
      worker.shutdown()
      app.history.keep(id, began, lines)
      app.chatGpt.check() // for the next time: something else may have been chosen
    }
  }

  private fun problemOf(e: Exception): Problem = when (e) {
    is LimitReached -> Problem.Limit(e.until)
    is NotConnected -> Problem.NoModel(e.message)
    is MicrophoneBusy -> Problem.MicrophoneBusy
    is Lost -> Problem.Lost
    is IOException -> Problem.Offline
    else -> Problem.Failed(e.message)
  }

  private fun goodbye(running: CoroutineScope) = Tool("end_conversation", "Ends this conversation. For when the user says goodbye or has finished; write nothing then.") {
    running.launch { _state.update { it.copy(over = true) } }
    "It is over"
  }

  private companion object {
    const val FORGOTTEN_MS = 180_000L
  }
}

internal fun interrupted(heard: String) =
  (if (heard.isBlank()) "What you said last was not heard by the user." else "The user interrupted you. Of your last answer they heard only: \"$heard\". They don't know the rest of it.") +
    " Say no more of it, and answer what they say now."
