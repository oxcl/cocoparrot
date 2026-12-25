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
import app.coco.assistant.data.Hearing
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
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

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
  @Volatile private var microphone: Microphone? = null
  @Volatile private var speech: Speech? = null
  @Volatile private var lastSign = 0L

  /** What the phone does for a conversation ends with it. */
  @Volatile private var calling: CoroutineScope? = null
  private val once = Once(SystemClock::elapsedRealtime)

  /** The sentences that the server is still busy with. */
  private val asking: MutableSet<Job> = ConcurrentHashMap.newKeySet()

  /** The one that the text model is working on. */
  @Volatile private var worked: Job? = null

  /** What the phone has done by itself, and when. */
  private val byItself = ConcurrentLinkedQueue<Pair<Long, String>>()
  @Volatile private var spokeAt = 0L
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
          acting > 0 || state.working -> Floating.Status.Working
          state.muted -> Floating.Status.Muted
          state.resting -> Floating.Status.Resting
          state.speaking -> Floating.Status.Speaking
          else -> Floating.Status.Listening
        },
        onOpen = if (state.resting && !state.muted) ::wake else ::open,
        onStop = ::stop,
      )
    }
  }.distinctUntilChanged { a, b -> a?.status == b?.status && a?.note == b?.note }

  /** Listens at once. Goes on with the [conversation], or begins one. Does nothing while one is running. */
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

  /** The card again, with this conversation; one that has ended goes on in it. */
  private fun open() = (app.screen.service.value ?: app).startActivity(
    Intent(app, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(AssistActivity.CONVERSATION, conversation),
  )

  /** The card has closed. The user has seen why it ended, if it has. */
  fun cardClosed(goOn: Boolean) {
    if (!goOn) stop()
    if (!goOn || _state.value.phase == Phase.Ended) dismiss()
    card.value = false
  }

  private fun dismiss() {
    _state.value = CallState(Phase.Ended)
  }

  fun stop() {
    call?.cancel()
  }

  fun toggleMute() {
    _state.update { it.copy(muted = !it.muted) }
    listenOrNot()
  }

  private fun listenOrNot() = _state.value.let { microphone?.muted = it.muted || it.resting }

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

  /** Coco is in the middle of something. */
  private fun busy() = _state.value.let { acting.value > 0 || it.working || it.speaking }

  /** Has the card do something, unless it did for this very sentence. */
  private fun act(action: Action, source: Source) = once.run(action, source) { outcome ->
    lastSign = SystemClock.elapsedRealtime()
    acting.update { it + 1 }
    (calling ?: scope).launch(Dispatchers.Main.immediate) {
      try {
        val came = app.phone.run(action)
        outcome.complete(came)
        if (source == Source.Phone && came.ok) byItself += SystemClock.elapsedRealtime() to came.text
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
    // Also when it ends the conversation.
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
  private fun recall(text: String) {
    app.learned.all.value[plain(text)]?.let { act(it, Source.Transcript) }
  }

  /** For when it is too loud around for the pause that ends a sentence. */
  fun answerNow() {
    microphone?.finish()
  }

  /** Ends what Coco is saying or working on. */
  fun interrupt() {
    speech?.stop()
    asking.forEach(Job::cancel)
  }

  private suspend fun run(conversation: String) {
    val route = AudioRoute(app)
    val speaker = Speaker(app)
    val instant = Instant(app.speech, { installedApps(app).map { it.first } }, app.learned.all::value)
    val said = Channel<Recording>(Channel.UNLIMITED)
    val lost = Channel<Unit>(Channel.CONFLATED)
    val sound = Microphone(
      levels,
      app.settings.onlyNear,
      // Coco itself says things like "open the camera".
      onPiece = { if (!_state.value.speaking) instant.hear(it) },
      onSaid = said::trySend,
      onLost = { lost.trySend(Unit) },
    )
    val voice = Speech(
      speaker::say,
      speaker::stop,
      levels,
      onSpeaking = { on ->
        spokeAt = SystemClock.elapsedRealtime()
        _state.update { if (it.phase == Phase.Ended) it else it.copy(speaking = on) }
      },
      onNoVoice = { _state.update { it.copy(note = CallState.Note.NoVoice) } },
    )
    microphone = sound
    speech = voice
    byItself.clear()
    try {
      // Everything that takes time starts now, side by side.
      coroutineScope {
        val me = currentCoroutineContext().job
        calling = this
        launch(Dispatchers.IO) {
          route.open()
          listenOrNot()
          sound.open()
        }
        launch {
          lost.receive()
          throw MicrophoneBusy()
        }
        launch { app.api.warmUp() }
        launch { instant.run { act(it, Source.Phone) } }
        launch { voice.run() }
        val apps = async(Dispatchers.IO) { installedApps(app).map { it.first }.distinct() }
        lastSign = SystemClock.elapsedRealtime()
        launch { card.collect { wake() } }
        launch {
          // Forgotten on the table: don't keep listening. A long question or a long answer isn't that.
          while (SystemClock.elapsedRealtime() - lastSign < (if (card.value) IDLE_MS else IDLE_AWAY_MS) || sound.hearing || _state.value.asked > 0) {
            delay(1_000)
            if (sound.hearing) attention.heard(finished = false)
            if (busy()) {
              attention.renew()
              lastSign = SystemClock.elapsedRealtime()
            } else if (!card.value && _state.value.asked == 0 && attention.isOver()) rest()
          }
          _state.update { it.ended() }
          me.cancel()
        }
        for (recording in said) {
          val job = launch { ask(conversation, recording, apps.await(), voice) }
          asking += job
          job.invokeOnCompletion { asking -= job }
        }
      }
    } catch (e: CancellationException) {
      throw e
    } catch (e: IOException) {
      _state.update { it.ended(Problem.Offline) }
    } catch (e: MicrophoneBusy) {
      _state.update { it.ended(Problem.MicrophoneBusy) }
    } catch (e: Exception) {
      Log.w("Coco", "The conversation failed", e)
      _state.update { it.ended(if ((e as? ApiException)?.isUnauthorized == true) Problem.SignIn else Problem.Failed) }
    } finally {
      calling = null
      _state.update { it.ended() }
      microphone = null
      speech = null
      speaker.close()
      sound.close()
      route.close()
    }
  }

  /** Has the server make something of a sentence. The microphone stays open meanwhile, for the next one. */
  private suspend fun ask(conversation: String, recording: Recording, apps: List<String>, voice: Speech) {
    val me = currentCoroutineContext().job
    val about = Hearing(
      conversation,
      TimeZone.getDefault().id,
      locked = locked(),
      away = !card.value,
      speaking = _state.value.speaking || spokeAt >= recording.began,
      prompt = app.settings.prompt.ifBlank { null },
      languages = languages(),
      apps = apps,
      did = byItself.filter { (at) -> at >= recording.began }.map { it.second },
    )
    _state.update { it.copy(asked = it.asked + 1) }
    try {
      app.api.hear(recording.wav, about) { event ->
        if (event == CallEvent.Ignored) attention.heard(finished = true) else {
          attention.renew()
          lastSign = SystemClock.elapsedRealtime()
        }
        _state.update { if (it.phase == Phase.Ended) it else it.after(event) }
        when (event) {
          is CallEvent.Do -> obey(event)
          is CallEvent.Said -> if (event.role == Role.User) {
            voice.stop() // the user has cut in
            recall(event.text)
          }
          CallEvent.Working -> worked = me
          is CallEvent.Speaking -> voice.add(event)
          CallEvent.Stop -> voice.stop()
          is CallEvent.Failed -> if (Problem.of(event) != null) calling?.coroutineContext?.job?.cancel()
          CallEvent.Ignored, is CallEvent.Unfinished -> Unit
        }
      }
    } finally {
      _state.update { it.copy(asked = maxOf(0, it.asked - 1), working = it.working && worked !== me) }
    }
  }

  /** What the phone is set to: a hint when it is hard to hear which language is spoken. */
  private fun languages() = LocaleList.getDefault().let { all -> List(all.size()) { all[it].language }.distinct() }

  private fun locked() = app.getSystemService(KeyguardManager::class.java).isDeviceLocked

  private companion object {
    const val IDLE_MS = 60_000L
    /** Using another app, one talks less. */
    const val IDLE_AWAY_MS = 180_000L
    const val GOODBYE_MS = 500L

    /** The microphone and the phone's sound settings are shared: a card opened right after another waits for its end. */
    val oneAtATime = Mutex()
  }
}
