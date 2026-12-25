package app.coco.assistant.call

import android.app.KeyguardManager
import android.content.Intent
import android.os.LocaleList
import android.os.SystemClock
import android.util.Log
import app.coco.assistant.AssistActivity
import app.coco.assistant.AssistantApp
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
import app.coco.assistant.screen.Floating
import app.coco.core.network.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.TimeZone
import java.util.UUID

/**
 * The conversation by voice, from the moment the card opens. It goes on without the card, as a bar over the other apps, where
 * [ScreenService][app.coco.assistant.screen.ScreenService] allows that.
 */
class CallModel(private val app: AssistantApp) {
  private val scope = MainScope()
  private val _state = MutableStateFlow(CallState())
  val state: StateFlow<CallState> = _state
  val levels = Levels()
  private var call: Job? = null
  @Volatile private var audio: VoiceAudio? = null
  @Volatile private var simple: SimpleVoice? = null
  @Volatile private var lastSign = 0L

  /** What the phone does for a call ends with it. */
  @Volatile private var calling: CoroutineScope? = null
  private val once = Once(SystemClock::elapsedRealtime)
  private var waiting: Job? = null
  private val attention = Attention(SystemClock::elapsedRealtime)

  /** The one that is or was talked in. */
  var conversation: String? = null
    private set

  /** Whether the card is on the screen. */
  val card = MutableStateFlow(false)

  /** How many things the phone is doing for Coco right now. */
  private val acting = MutableStateFlow(0)

  private val _running = MutableStateFlow(false)
  val running: StateFlow<Boolean> = _running

  val floating: Flow<Floating?> = combine(_state, card, acting, _running) { state, card, acting, running ->
    when {
      card || state.over || (!running && state.problem == null) -> null
      state.problem != null -> Floating(Floating.Status.Done, "Coco has stopped. Tap to see why.", ::open, ::dismiss)
      else -> Floating(
        when {
          acting > 0 || state.working || state.simple?.step == Simple.Step.Thinking -> Floating.Status.Working
          state.muted -> Floating.Status.Muted
          state.resting -> Floating.Status.Resting
          state.simple?.step == Simple.Step.Speaking || state.turns.any { it.live && it.role == Role.Assistant } -> Floating.Status.Speaking
          else -> Floating.Status.Listening
        },
        onOpen = if (state.resting && !state.muted) ::wake else ::open,
        onStop = ::stop,
      )
    }
  }.distinctUntilChanged { a, b -> a?.status == b?.status && a?.note == b?.note }
  private val answered = Channel<Unit>(Channel.CONFLATED)

  /** Listens at once and connects meanwhile. Goes on with the [conversation], or begins one. Does nothing while a call is running. */
  fun start(conversation: String?) {
    if (call?.isActive == true) return
    _state.value = CallState()
    val id = conversation ?: UUID.randomUUID().toString()
    this.conversation = id
    _running.value = true
    val started = scope.launch(Dispatchers.Default) { oneAtATime.withLock {
      _state.value = CallState() // the one before has only now ended
      run(id)
    } }
    call = started
    started.invokeOnCompletion { if (call === started) _running.value = false }
  }

  /** The card again, with this conversation; a call that has ended begins anew in it. */
  private fun open() = (app.screen.service.value ?: app).startActivity(
    Intent(app, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(AssistActivity.CONVERSATION, conversation),
  )

  /** The card has closed. The user has seen why the call ended, if it has. */
  fun cardClosed(goOn: Boolean) {
    if (!goOn) stop()
    if (!goOn || _state.value.phase == Phase.Ended) dismiss()
    card.value = false
  }

  private fun dismiss() {
    _state.value = CallState(Phase.Ended)
  }

  fun stop() {
    waiting?.cancel()
    call?.cancel()
  }

  fun toggleMute() {
    _state.update { it.copy(muted = !it.muted) }
    listenOrNot()
  }

  private fun listenOrNot() = _state.value.let { audio?.mute(it.muted || it.resting) }

  /** The user turns to Coco again. */
  private fun wake() {
    attention.renew()
    lastSign = SystemClock.elapsedRealtime()
    _state.update { it.copy(resting = false) }
    listenOrNot()
  }

  /** The user goes on with something else: what they say now isn't for Coco. */
  private fun rest() {
    if (_state.value.resting) return
    _state.update { it.copy(resting = true) }
    listenOrNot()
  }

  /** Coco is in the middle of something, or its last words are still being heard. */
  private fun busy() = _state.value.let { state ->
    acting.value > 0 || state.working || state.simple?.step.let { it == Simple.Step.Thinking || it == Simple.Step.Speaking } || state.turns.any { it.live && it.role == Role.Assistant } || levels.coco > AUDIBLE
  }

  /** Has the card do something, unless it did for this very sentence. */
  private fun act(action: Action, source: Source) = once.run(action, source) { outcome ->
    lastSign = SystemClock.elapsedRealtime()
    acting.update { it + 1 }
    (calling ?: scope).launch(Dispatchers.Main.immediate) {
      try {
        outcome.complete(app.phone.run(action))
        lastSign = SystemClock.elapsedRealtime()
        attention.renew()
        // A video needs the microphone.
        if (action == Action.Close || action is Action.Camera && action.mode == Action.Camera.Mode.Video) goodbye()
      } finally {
        acting.update { it - 1 }
      }
    }
  }

  private fun goodbye() {
    _state.update { it.ended().copy(over = true) }
    // The server still hears what came of it.
    scope.launch {
      delay(GOODBYE_MS)
      if (_state.value.over) stop()
    }
  }

  /** The server has recognised a command: does it, tells what came of it, and keeps the sentence if it is always to mean this. */
  private fun obey(event: CallEvent.Do) {
    val outcome = act(event.action, Source.Server)
    // Also when it ends the call.
    scope.launch { app.keepPicture(event, outcome.await()) }
    (calling ?: scope).launch(Dispatchers.Main.immediate) {
      val (ok, text, picture) = outcome.await()
      if (ok && event.learn != null) app.learned.add(event.learn, event.action)
      try {
        app.api.done(event.id, ok, text, picture)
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
    app.learned.all.value[plain(event.text)]?.let { act(it, Source.Transcript) }
  }

  /** For when it is too loud around for the pause that an answer waits for. */
  fun answerNow() {
    simple?.let { return it.finish() }
    val sound = audio ?: return
    if (_state.value.phase == Phase.Ended || waiting?.isActive == true) return
    answered.tryReceive() // an earlier answer isn't this one
    waiting = scope.launch {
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
        calling = this
        val listening = launch(Dispatchers.IO) {
          route.open()
          sound.listen()
          listenOrNot()
        }
        launch { app.api.warmUp() }
        launch { instant.run { act(it, Source.Phone) } }
        lastSign = SystemClock.elapsedRealtime()
        launch { card.collect { wake() } }
        launch {
          // Forgotten on the table: don't keep listening.
          while (SystemClock.elapsedRealtime() - lastSign < if (card.value) IDLE_MS else IDLE_AWAY_MS) {
            delay(1_000)
            // A long answer or a long question isn't idleness.
            if (simple?.hearing == true) attention.heard(finished = false)
            if (busy()) attention.renew() else if (!card.value && attention.isOver()) rest()
            if (simple?.hearing == true || acting.value > 0 || _state.value.simple?.step.let { it == Simple.Step.Thinking || it == Simple.Step.Speaking }) lastSign = SystemClock.elapsedRealtime()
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
              event is CallEvent.Mood -> {
                sound.quiet(event.quiet)
                _state.update { it.after(event) }
              }
              else -> {
                attend(event)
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
      calling = null
      _state.update { it.ended() }
      audio = null
      sound.stop()
      link?.close()
      sound.close()
      route.close()
    }
  }

  private fun attend(event: CallEvent) = when {
    event is CallEvent.Speaking && event.role == Role.User -> attention.heard(finished = false)
    event is CallEvent.Said && event.role == Role.User -> attention.heard(finished = true)
    else -> attention.renew()
  }

  private suspend fun talkSimply(app: AssistantApp, conversation: String, sound: VoiceAudio, until: Long?) {
    val speaker = Speaker(app)
    val voice = SimpleVoice(
      sound,
      speaker,
      Listener(app, levels),
      _state.map { it.muted || it.resting },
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

  private fun locked() = app.getSystemService(KeyguardManager::class.java).isDeviceLocked

  private companion object {
    /** An answer that takes longer isn't coming. */
    const val ANSWER_MS = 20_000L
    const val IDLE_MS = 60_000L
    /** Using another app, one talks less. */
    const val IDLE_AWAY_MS = 180_000L
    const val GOODBYE_MS = 500L

    /** Louder than nothing at all ([Levels]). */
    const val AUDIBLE = 0.05f

    /** The microphone and the phone's sound settings are shared: a card opened right after another waits for its end. */
    val oneAtATime = Mutex()
  }
}
