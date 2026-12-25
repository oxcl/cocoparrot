package app.coco.assistant.call

import android.app.Application
import android.app.KeyguardManager
import android.os.LocaleList
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.coco.assistant.AssistantApp
import app.coco.assistant.Phone
import app.coco.assistant.data.Action
import app.coco.assistant.data.CallEvent
import app.coco.assistant.data.Offer
import app.coco.assistant.data.Question
import app.coco.assistant.data.Role
import app.coco.assistant.installedApps
import app.coco.assistant.instant.Instant
import app.coco.assistant.instant.Once
import app.coco.assistant.instant.Source
import app.coco.assistant.instant.plain
import app.coco.core.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.TimeZone
import java.util.UUID

/** One conversation with the assistant, from the moment the card opens until it closes. */
class CallModel(app: Application) : AndroidViewModel(app) {
  private val _state = MutableStateFlow(CallState())
  val state: StateFlow<CallState> = _state
  val levels = Levels()
  private var call: Job? = null
  @Volatile private var audio: VoiceAudio? = null
  @Volatile private var simple: SimpleVoice? = null
  @Volatile private var lastSign = 0L
  private val _tasks = Channel<Phone.Task>(Channel.BUFFERED)
  private val once = Once(SystemClock::elapsedRealtime)
  val tasks = _tasks.receiveAsFlow()
  private var waiting: Job? = null
  private val answered = Channel<Unit>(Channel.CONFLATED)

  /** Listens at once and connects meanwhile. Goes on with the [conversation], or begins one. Does nothing while a call is running. */
  fun start(conversation: String?) {
    if (call?.isActive == true) return
    _state.value = CallState()
    call = viewModelScope.launch(Dispatchers.Default) { oneAtATime.withLock { run(conversation ?: UUID.randomUUID().toString()) } }
  }

  fun stop() {
    waiting?.cancel()
    call?.cancel()
  }

  fun toggleMute() {
    _state.update { it.copy(muted = !it.muted) }
    audio?.mute(_state.value.muted)
  }

  /** Has the card do something, unless it did for this very sentence. */
  private fun act(action: Action, source: Source) = once.run(action, source) { outcome ->
    lastSign = SystemClock.elapsedRealtime()
    _tasks.trySend(Phone.Task(action, outcome))
  }

  /** The server has recognised a command: does it, tells what came of it, and keeps the sentence if it is always to mean this. */
  private fun obey(event: CallEvent.Do) {
    val app = getApplication<AssistantApp>()
    val outcome = act(event.action, Source.Server)
    viewModelScope.launch(Dispatchers.Main.immediate) {
      val (ok, text) = outcome.await()
      if (ok && event.learn != null) app.learned.add(event.learn, event.action)
      try {
        app.api.done(event.id, ok, text)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Log.w("Coco", "The outcome wasn't told", e) // the server goes on without it
      }
    }
  }

  /** What was written down may be a learned command that the phone's own ears have missed. */
  private fun recall(event: CallEvent) {
    if (event !is CallEvent.Said || event.role != Role.User) return
    getApplication<AssistantApp>().learned.all.value[plain(event.text)]?.let { act(it, Source.Transcript) }
  }

  /** For when it is too loud around for the pause that an answer waits for. */
  fun answerNow() {
    simple?.let { return it.finish() }
    val sound = audio ?: return
    if (_state.value.phase == Phase.Ended || waiting?.isActive == true) return
    answered.tryReceive() // an earlier answer isn't this one
    waiting = viewModelScope.launch {
      sound.hushed = true
      _state.update { it.copy(answering = true) }
      try {
        withTimeoutOrNull(ANSWER_MS) { answered.receive() }
      } finally {
        sound.hushed = false
        _state.update { it.copy(answering = false) }
      }
    }
  }

  /** Ends what the simple voice is saying, to speak oneself. */
  fun interrupt() {
    simple?.interrupt()
  }

  private suspend fun run(conversation: String) {
    val app = getApplication<AssistantApp>()
    val route = AudioRoute(app)
    val sound = VoiceAudio(app, levels, app.settings.onlyNear)
    audio = sound
    val instant = Instant(app.speech, { installedApps(app).map { it.first } }, app.learned.all::value)
    sound.tap = instant::hear
    var link: VoiceLink? = null
    try {
      // Everything that takes time starts now, side by side.
      coroutineScope {
        val me = currentCoroutineContext().job
        val listening = launch(Dispatchers.IO) {
          route.open()
          sound.listen()
          sound.mute(_state.value.muted)
        }
        launch { app.api.warmUp() }
        launch { instant.run { act(it, Source.Phone) } }
        lastSign = SystemClock.elapsedRealtime()
        launch {
          // Forgotten on the table: don't keep listening.
          while (SystemClock.elapsedRealtime() - lastSign < IDLE_MS) {
            delay(1_000)
            // A long answer or a long question isn't idleness.
            if (simple?.hearing == true || _state.value.simple?.step.let { it == Simple.Step.Thinking || it == Simple.Step.Speaking }) lastSign = SystemClock.elapsedRealtime()
          }
          _state.update { it.ended() }
          me.cancel()
        }
        var limit: CallEvent.Failed? = null
        if (!app.settings.alwaysSimple) {
          val voice = VoiceLink(
            app,
            sound,
            onConnected = {
              sound.connected()
              _state.update { if (it.phase == Phase.Connecting) it.copy(phase = Phase.Live) else it }
            },
            onLost = {
              if (_state.value.simple == null) {
                _state.update { it.ended(Problem.Lost) }
                me.cancel()
              }
            },
          )
          link = voice
          val offer = voice.offer()
          listening.join() // WebRTC must find the microphone running, not open it a second time
          app.api.call(Offer(conversation, offer, TimeZone.getDefault().id, locked(), app.settings.voice, app.settings.prompt.ifBlank { null }, languages())) { event ->
            lastSign = SystemClock.elapsedRealtime()
            when {
              event is CallEvent.Failed && event.reason == CallEvent.Reason.Limit -> limit = event
              event is CallEvent.Answer -> voice.answer(event.sdp)
              event is CallEvent.Do -> obey(event)
              else -> {
                recall(event)
                _state.update { it.after(event) }
                if (event is CallEvent.Said && event.role == Role.Assistant) answered.trySend(Unit)
              }
            }
          }
        }
        // The plan's voice time is used up: go on with what was said so far, in the simple voice.
        if (app.settings.alwaysSimple || limit != null) talkSimply(app, conversation, sound, limit?.until)
        me.cancel() // the server hung up
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      _state.update { it.ended(Problem.Offline) }
    } catch (e: MicrophoneBusy) {
      _state.update { it.ended(Problem.MicrophoneBusy) }
    } catch (e: Exception) {
      Log.w("Coco", "The call failed", e)
      _state.update { it.ended(if ((e as? ApiException)?.isUnauthorized == true) Problem.SignIn else Problem.Failed) }
    } finally {
      _state.update { it.ended() }
      audio = null
      sound.stop()
      link?.close()
      sound.close()
      route.close()
    }
  }

  private suspend fun talkSimply(app: AssistantApp, conversation: String, sound: VoiceAudio, until: Long?) {
    val speaker = Speaker(app)
    val voice = SimpleVoice(
      sound,
      speaker,
      Listener(app, levels),
      _state.map { it.muted },
      levels,
      ask = { recording, text, onEvent ->
        app.api.ask(recording, Question(conversation, TimeZone.getDefault().id, locked(), app.settings.prompt.ifBlank { null }, text, languages())) { event ->
          if (event is CallEvent.Do) obey(event) else recall(event)
          if (event !is CallEvent.Failed || event.reason != CallEvent.Reason.Dictation) _state.update { it.after(event) }
          onEvent(event)
        }
      },
      show = { step, note ->
        lastSign = SystemClock.elapsedRealtime()
        _state.update { if (it.phase == Phase.Ended) it else it.copy(phase = Phase.Live, simple = Simple(until, step, note)) }
      },
    )
    simple = voice
    if (_state.value.answering) {
      // Asked for before it was clear which voice answers.
      waiting?.cancel()
      voice.finish()
    }
    try {
      voice.run()
    } finally {
      simple = null
      speaker.close()
    }
  }

  /** What the phone is set to: a hint when it is hard to hear which language is spoken. */
  private fun languages() = LocaleList.getDefault().let { all -> List(all.size()) { all[it].language }.distinct() }

  private fun locked() = getApplication<Application>().getSystemService(KeyguardManager::class.java).isDeviceLocked

  private companion object {
    /** An answer that takes longer isn't coming. */
    const val ANSWER_MS = 20_000L
    const val IDLE_MS = 60_000L

    /** The microphone and the phone's sound settings are shared: a card opened right after another waits for its end. */
    val oneAtATime = Mutex()
  }
}
