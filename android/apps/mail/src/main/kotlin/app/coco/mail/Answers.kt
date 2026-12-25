package app.coco.mail

import app.coco.core.common.TextCleanup
import java.net.URLDecoder
import java.util.UUID

fun newDraftId(): String = UUID.randomUUID().toString()

private fun prefixed(subject: String, prefix: String, has: Regex) = if (has.containsMatchIn(subject)) subject else "$prefix $subject"
fun replySubject(subject: String?) = prefixed(subject.orEmpty(), "Re:", Regex("^re:", RegexOption.IGNORE_CASE))
fun forwardSubject(subject: String?) = prefixed(subject.orEmpty(), "Fwd:", Regex("^fwd?:", RegexOption.IGNORE_CASE))

/** An answer to [m], with what it answers under it; [all] when everyone gets it. [sentAt] is its date in words. */
fun replyTo(item: MailItem, m: FullMessage, all: Boolean, sentAt: String): Draft {
  val people = m.reply.all.takeIf { all }
  return Draft(
    id = newDraftId(),
    to = people?.to ?: m.reply.to,
    cc = people?.cc.orEmpty(),
    subject = replySubject(m.subject ?: item.subject),
    quote = Quote("reply", senderName(m.from ?: item.from_addr), "On $sentAt, ${m.from ?: item.from_addr ?: ""} wrote:", words(m)),
    inReplyTo = m.messageId,
    references = m.references,
    threadId = m.threadId ?: item.thread_id,
  )
}

/** [m] to someone else, with its files. */
fun forwardOf(item: MailItem, m: FullMessage, sentAt: String): Draft {
  val head = listOfNotNull(
    "From: ${m.from ?: item.from_addr ?: ""}", "Date: $sentAt", "Subject: ${m.subject ?: item.subject ?: ""}", "To: ${m.to ?: item.to_addr ?: ""}",
    m.cc?.ifBlank { null }?.let { "Cc: $it" },
  )
  return Draft(
    id = newDraftId(),
    subject = forwardSubject(m.subject ?: item.subject),
    quote = Quote("forward", senderName(m.from ?: item.from_addr), head.joinToString("\n"), words(m)),
    files = m.attachments.map { DraftFile(newDraftId(), it.filename, it.mimeType, it.size, FileSource(item.account_id, item.id, it.attachmentId)) },
  )
}

/** Lines of a mail that were quoted equally often: [depth] times. */
data class QuotedPart(val depth: Int, val text: String)

/** A mail's words by how deep they are quoted in it, without the "> " that says so. */
fun quoteLevels(text: String): List<QuotedPart> = text.lines()
  .map { line -> SIGNS.find(line)!!.value.let { QuotedPart(it.count { c -> c == '>' }, line.drop(it.length)) } }
  .fold(emptyList()) { parts, l -> parts.lastOrNull()?.takeIf { it.depth == l.depth }?.let { parts.dropLast(1) + it.copy(text = it.text + "\n" + l.text) } ?: (parts + l) }

private val SIGNS = Regex("^(> ?)*")

/** A mail's words, for quoting. */
private fun words(m: FullMessage) = stripPgpSigned(m.text?.ifBlank { null } ?: m.html?.let(TextCleanup::htmlToText).orEmpty()).trim()

/** What a mailto: link asks for (RFC 6068); null for any other link. */
fun parseMailto(link: String?): Draft? {
  if (link == null || !link.startsWith("mailto:", ignoreCase = true)) return null
  fun decoded(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)
  val rest = link.substring("mailto:".length).substringBefore('#')
  val fields = rest.substringAfter('?', "").split('&').filter { '=' in it }.groupBy({ it.substringBefore('=').lowercase() }, { decoded(it.substringAfter('=')) })
  fun people(name: String) = fields[name].orEmpty().filter { it.isNotBlank() }
  return Draft(
    id = newDraftId(),
    to = (listOf(decoded(rest.substringBefore('?'))) + people("to")).filter { it.isNotBlank() }.joinToString(", "),
    cc = people("cc").joinToString(", "),
    bcc = people("bcc").joinToString(", "),
    subject = fields["subject"]?.firstOrNull().orEmpty().replace(Regex("[\r\n]+"), " "),
    text = fields["body"].orEmpty().joinToString("\n").replace("\r\n", "\n"),
  )
}
