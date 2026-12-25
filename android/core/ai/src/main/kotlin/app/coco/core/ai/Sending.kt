package app.coco.core.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import app.coco.core.ui.CheckRow
import app.coco.core.ui.FormDialog
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString

/**
 * What one typed, by the translation that was sent instead: the chat shows both. Kept on this phone only, the last
 * [MAX] of them; the others show just what was sent.
 */
class SentTranslations(private val kv: KeyValueStore) {
  private val typed = mutableStateMapOf<String, String>()
  private var order: List<String> = emptyList()

  init {
    val saved = kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString<List<Pair<String, String>>>(it) }.getOrNull() }.orEmpty()
    typed.putAll(saved)
    order = saved.map { it.first }
  }

  /** What was typed for [sent], or null when it went out as typed. */
  fun typedFor(sent: String): String? = typed[sent]

  @Synchronized
  fun remember(sent: String, asTyped: String) {
    typed[sent] = asTyped
    order = (order - sent + sent).takeLast(MAX)
    (typed.keys - order.toSet()).forEach { typed.remove(it) }
    kv.putString(KEY, CocoJson.encodeToString(order.map { it to typed.getValue(it) }))
  }

  /** For signing out. */
  @Synchronized
  fun clear() {
    typed.clear()
    order = emptyList()
    kv.remove(KEY)
  }

  internal companion object {
    const val MAX = 300
    private const val KEY = "sent"
  }
}

/** A message on its way out of a translated conversation: see [ConversationTranslation.send]. */
data class Outgoing(
  val typed: String,
  /** The language of the conversation. */
  val into: String,
  /** Null until it is there. */
  val translation: String? = null,
  val error: String? = null,
  /** The person decides, in the [SendDialog]; otherwise it goes out as soon as it is translated. */
  val asks: Boolean,
)

/** Whether [typed] says something that isn't [into] already. Reading in [target], nobody is written to in it by translating. */
internal fun worthTranslating(typed: String, into: String, target: String): Boolean =
  into != target && typed.replace(LINK, " ").any { it.isLetter() } && LanguageDetector.dominant(listOf(typed)) != into

private val LINK = Regex("https?://\\S+|www\\.\\S+")

/** Longer than this, and Android may stop the process that handles a reply from a notification. */
private const val REPLY_TIMEOUT_MS = 7_000L

/**
 * What to send for a reply [typed] where nothing can be asked (a notification): its translation if that was chosen for
 * [contact] once and for all, else as typed. Throws when the translation doesn't come: another language than
 * the one chosen must not go out silently. The error holds the text, which would be lost otherwise.
 */
suspend fun replyText(typed: String, client: TranslateClient, prefs: TranslationPrefs, sent: SentTranslations, contact: String): String {
  val settings = prefs.settings.value
  val into = settings.sending[contact]?.into ?: return typed
  if (!settings.autoTranslates(into, contact) || !worthTranslating(typed, into, settings.target)) return typed
  val answer = withTimeoutOrNull(REPLY_TIMEOUT_MS) { orNull { client.translate(listOf(typed), into).single().text.trim() } }
  if (answer.isNullOrEmpty()) error("it couldn't be translated to ${Languages.name(into)}. You wrote: $typed")
  if (answer != typed) sent.remember(answer, typed)
  return answer
}

/** "Send in Armenian?": shows the translation before it goes out. Tapping outside goes back to writing. */
@Composable
fun SendDialog(t: ConversationTranslation, note: (String) -> String?) {
  val out = t.outgoing?.takeIf { it.asks } ?: return
  val language = Languages.name(out.into)
  var remember by remember { mutableStateOf(false) }
  FormDialog(
    title = "Send in $language?",
    confirm = if (out.error != null) "Try again" else "Send",
    onConfirm = { if (out.error != null) t.retrySending() else t.sendTranslated(remember) },
    onDismiss = t::cancelSending,
    dismiss = "Send as typed",
    onDismissButton = { t.sendAsTyped(remember) },
    enabled = out.translation != null || out.error != null,
  ) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Text(out.typed, style = MaterialTheme.typography.bodyMedium, color = quiet)
    when {
      out.translation != null -> {
        Text(out.translation, style = MaterialTheme.typography.bodyLarge)
        note(out.translation)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = quiet) }
      }
      out.error != null -> Text("Couldn't translate: ${out.error}", color = MaterialTheme.colorScheme.error)
      else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Text("Translating…")
      }
    }
    CheckRow("Remember my choice for this chat", remember, { remember = it })
  }
}
