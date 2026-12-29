package app.coco.messenger.data

import android.content.Context
import androidx.compose.runtime.Immutable
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The corners of the messages in a chat. */
enum class BubbleShape(val label: String) { Round("With a tail"), Even("Round"), Square("Square") }

/** What a swipe to the left does with a conversation in the list. */
enum class SwipeTo(val label: String) { Nothing("Nothing"), Archive("Archive"), Delete("Delete"), Read("Mark read") }

/**
 * How the person wants Messenger to be. [textSize]: of the messages, 1 as the phone has it. [background]: behind every chat ([Backgrounds]).
 * [undoSeconds]: how long a text waits before it goes out, 0 for not at all. [newSim]: the SIM card (its subscription) of a new
 * conversation, null to be asked; [answerSim]: that of an answer, null for the one they wrote to. [shamsi]: dates can be chosen in that calendar too.
 */
@Immutable
data class Prefs(
  val textSize: Float = 1f,
  val background: String = "",
  val bubbles: BubbleShape = BubbleShape.Round,
  val tightList: Boolean = false,
  val swipe: SwipeTo = SwipeTo.Nothing,
  val enterSends: Boolean = false,
  val undoSeconds: Int = 0,
  val newSim: Int? = null,
  val answerSim: Int? = null,
  val copyButton: Boolean = true,
  val copyCodes: Boolean = false,
  val shamsi: Boolean = false,
)

/** The [Prefs] kept on this phone. */
object PrefsStore {
  val TEXT_SIZES = 0.8f..2f
  val UNDO_SECONDS = listOf(0, 3, 5, 10)

  private val _current = MutableStateFlow(Prefs())
  val current: StateFlow<Prefs> = _current.asStateFlow()
  private var kv: KeyValueStore? = null

  fun init(context: Context) = init(SharedPreferencesStore(context, "prefs"))

  internal fun init(store: KeyValueStore) {
    kv = store
    val usual = Prefs()
    _current.value = Prefs(
      textSize = store.getInt("textSize")?.let { it / 100f }?.coerceIn(TEXT_SIZES) ?: usual.textSize,
      background = store.getString("background").orEmpty(),
      bubbles = BubbleShape.entries.firstOrNull { it.name == store.getString("bubbles") } ?: usual.bubbles,
      tightList = store.getBoolean("tightList") == true,
      swipe = SwipeTo.entries.firstOrNull { it.name == store.getString("swipe") } ?: usual.swipe,
      enterSends = store.getBoolean("enterSends") == true,
      undoSeconds = store.getInt("undoSeconds") ?: 0,
      newSim = store.getInt("newSim"),
      answerSim = store.getInt("answerSim"),
      copyButton = store.getBoolean("copyButton") != false,
      copyCodes = store.getBoolean("copyCodes") == true,
      shamsi = store.getBoolean("shamsi") == true,
    )
  }

  /** While the fingers are still on the screen: kept with the next [change]. */
  fun showTextSize(size: Float) = _current.update { it.copy(textSize = size.coerceIn(TEXT_SIZES)) }

  fun change(change: (Prefs) -> Prefs) {
    _current.update(change)
    val p = _current.value
    kv?.edit {
      putInt("textSize", Math.round(p.textSize * 100))
      putString("background", p.background)
      putString("bubbles", p.bubbles.name)
      putBoolean("tightList", p.tightList)
      putString("swipe", p.swipe.name)
      putBoolean("enterSends", p.enterSends)
      putInt("undoSeconds", p.undoSeconds)
      p.newSim?.let { putInt("newSim", it) } ?: remove("newSim")
      p.answerSim?.let { putInt("answerSim", it) } ?: remove("answerSim")
      putBoolean("copyButton", p.copyButton)
      putBoolean("copyCodes", p.copyCodes)
      putBoolean("shamsi", p.shamsi)
    }
  }
}
