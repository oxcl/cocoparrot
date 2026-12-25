package app.coco.mail

import android.content.Context
import app.coco.core.ai.Document
import app.coco.core.ai.DocumentTranslation
import app.coco.core.ai.PushTranslation
import app.coco.core.ai.TranslateClient
import app.coco.core.ai.TranslationPrefs
import app.coco.core.common.TextCleanup
import app.coco.core.items.CocoItem
import app.coco.core.push.CocoNotifier

/** The address inside "Name <address>" (or "address (Name)"), lower-cased. */
fun emailOf(from: String?): String {
  val inside = from.orEmpty().substringAfterLast('<').substringBefore('>').trim()
  return (inside.split(' ').firstOrNull { '@' in it } ?: inside).lowercase()
}

/** The addresses in a To or Cc line, without the names. A comma inside a quoted name doesn't part two of them. */
fun emailsOf(line: String?): String =
  line.orEmpty().split(Regex(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)")).map(::emailOf).filter { '@' in it }.distinct().joinToString(", ")

/** Who a mail's "always / never translate this sender" rule is about: the address, whatever name it is sent under. */
fun senderKey(from: String?): String? = emailOf(from).takeIf { it.isNotEmpty() }?.let { "mail:$it" }

/** Who [m] is from. Its row can't always say: a notification without previews opens a mail with no sender in it. */
fun senderKey(m: FullMessage, item: MailItem): String? = senderKey(m.from) ?: senderKey(item.from_addr)

/** The mail as shown, for translating it as a whole: its HTML, or its text without a PGP wrapper. */
fun FullMessage.document(): Document {
  val page = html?.takeIf { it.isNotBlank() }
  return Document(
    subject = subject?.takeIf { it.isNotBlank() },
    html = page,
    text = if (page == null) stripPgpSigned(text.orEmpty()).takeIf { it.isNotBlank() } else null,
  )
}

/** A mail's one-line preview as people read it: entities decoded, no PGP header. */
fun readableSnippet(snippet: String?): String = TextCleanup.decodeEntities(stripPgpSigned(snippet.orEmpty()))

/**
 * A new mail's notification, and its translation wherever an "always translate" rule matches the sender or the
 * language. The original is posted at once and updated in place (quietly, and only if it is still there).
 */
class MailNotifications(
  private val client: TranslateClient,
  private val prefs: TranslationPrefs,
  private val post: (item: CocoItem, update: Boolean) -> Unit,
) {
  constructor(context: Context, client: TranslateClient, prefs: TranslationPrefs) :
    this(client, prefs, { item, update -> CocoNotifier.show(context, item, update = update) })

  fun show(item: CocoItem) = post(readable(item), false)

  /** Translates the notification [show] posted, if a rule asks for it; true when it did. */
  suspend fun translate(item: CocoItem): Boolean {
    val translated = PushTranslation.translate(readable(item), client, prefs, senderKey(item.who), title = true) ?: return false
    post(translated, true)
    return true
  }

  private fun readable(item: CocoItem) = item.copy(snippet = readableSnippet(item.snippet))
}

/** How much of a mail Peek shows. */
private const val PEEK_CHARS = 6_000

/** What Peek shows of a mail: the start of its readable text. */
fun peekBody(m: FullMessage): String = plainBody(m).trim().take(PEEK_CHARS)

/**
 * [peekBody] translated because an "always" rule asks for it, else null. A mail with a text part sends just what Peek
 * shows of it; one that is only HTML goes as the reading screen sends it, so opening it afterwards costs nothing.
 */
suspend fun translatedPeekBody(m: FullMessage, client: TranslateClient, prefs: TranslationPrefs, from: String?): String? {
  val doc = if (m.text.isNullOrBlank()) m.document() else Document(text = peekBody(m))
  val answer = DocumentTranslation.automatic(client, prefs, senderKey(from), doc) ?: return null
  return (answer.html?.let(TextCleanup::htmlToText) ?: answer.text)?.trim()?.take(PEEK_CHARS)
}
