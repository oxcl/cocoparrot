package app.coco.core.ai

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class TranslateRequest(val target: String, val texts: List<String>, val source: String? = null, val fresh: Boolean = false)

/** One answer: the translated [text] and the language it was [from] (the server's guess). */
@Serializable
data class Translated(val text: String, val from: String)

@Serializable
data class TranslateResponse(val target: String, val items: List<Translated>)

/** A whole [Document] to translate: exactly one of [html] and [text], or only a [subject]. */
@Serializable
data class DocumentRequest(val target: String, val subject: String? = null, val html: String? = null, val text: String? = null, val fresh: Boolean = false)

/**
 * A translated [Document]: the same fields it was sent with. [from] is the language most of it was in; [truncated]
 * says that it was too long and its end was left as it was.
 */
@Serializable
data class DocumentTranslated(
  val target: String,
  val from: String,
  val subject: String? = null,
  val html: String? = null,
  val text: String? = null,
  val truncated: Boolean = false,
)

/** [block]'s answer, or null when it failed: for translations nobody is waiting for. */
internal suspend fun <T> orNull(block: suspend () -> T): T? = try {
  block()
} catch (e: CancellationException) {
  throw e
} catch (_: Exception) {
  null
}

/**
 * The product server's translate route (docs/ai/API.md; each product mounts it behind its own sign-in): messenger
 * `v1/translate`, mail `api/translate`, with `/document` under it for whole documents. The server caches every translation, so
 * asking again is cheap; what is in this phone's [memory] isn't even asked for.
 */
class TranslateClient(private val http: HttpClient, private val path: String, private val memory: TranslationMemory = TranslationMemory()) {
  private val documents = lru<Pair<String, Document>, DocumentTranslated>(MEMORY_DOCUMENTS)

  /**
   * Each of [texts] in [target], in order. Texts longer than the server takes are cut into pieces and put back together.
   * [fresh] retranslates: neither this phone's memory nor the server's cache is used, and the new answers replace them.
   */
  suspend fun translate(texts: List<String>, target: String, fresh: Boolean = false): List<Translated> {
    val pieces = texts.map { split(it) }
    val unique = pieces.flatten().distinct()
    val answers = HashMap<String, Translated>()
    val missing = ArrayList<String>()
    memory.ready()
    for (p in unique) (if (fresh) null else memory.known(p, target))?.let { answers[p] = it } ?: missing.add(p)
    for (batch in batches(missing)) {
      val response: TranslateResponse = http.post(path) { patiently(); setBody(TranslateRequest(target, batch, fresh = fresh)) }.body()
      check(response.items.size == batch.size) { "The translation came back incomplete" }
      val new = batch.zip(response.items).toMap()
      answers += new
      memory.put(target, new)
    }
    return pieces.map { parts -> joined(parts.map { answers.getValue(it) }) }
  }

  /** The translation of [text] if this phone has it, at once; else null. */
  fun known(text: String, target: String): Translated? {
    val parts = split(text).map { memory.known(it, target) ?: return null }
    return joined(parts)
  }

  /**
   * The language most of [texts] are in (their newest last), in whatever letters it is written: what the phone can't tell
   * ([LanguageDetector]) the server says about a few of them. It does so by translating them, so they are here already
   * when the translation is wanted. Null when there is nothing to tell a language by.
   */
  suspend fun language(texts: List<String>, target: String): String? {
    LanguageDetector.dominant(texts)?.let { return it }
    val sample = sample(texts).ifEmpty { return null }
    return LanguageDetector.dominant(texts, others = mostly(sample, translate(sample, target)))
  }

  /** [language] as far as this phone knows it, at once; else null. */
  fun knownLanguage(texts: List<String>, target: String): String? {
    LanguageDetector.dominant(texts)?.let { return it }
    val sample = sample(texts).ifEmpty { return null }
    return LanguageDetector.dominant(texts, others = mostly(sample, sample.map { known(it, target) ?: return null }))
  }

  private fun joined(parts: List<Translated>) = Translated(parts.joinToString("\n") { it.text }, parts.first().from)

  /**
   * [doc] in [target], its formatting kept. [fresh] as in [translate]. Pictures inside the HTML (data: URIs, megabytes
   * of them in a mail with photos) don't go to the server, which refuses such a size: short marks stand in for them.
   */
  suspend fun document(doc: Document, target: String, fresh: Boolean = false): DocumentTranslated = withContext(Dispatchers.Default) {
    val pictures = ArrayList<String>()
    // Kept in memory without its pictures too.
    val sent = doc.copy(html = doc.html?.let { h -> PICTURE.replace(h) { pictures.add(it.value); "$PICTURE_MARK${pictures.lastIndex}" } })
    val key = target to sent
    val known = if (fresh) null else synchronized(documents) { documents[key] }
    val answer = known ?: http.post("$path/document") {
      patiently()
      setBody(DocumentRequest(target, sent.subject, sent.html, sent.text, fresh))
    }.body<DocumentTranslated>().also { synchronized(documents) { documents[key] = it } }
    answer.copy(html = answer.html?.let { withPictures(it, pictures) })
  }

  private fun withPictures(html: String, pictures: List<String>) =
    if (pictures.isEmpty()) html
    else PICTURE_MARKS.replace(html) { m -> m.groupValues[1].toIntOrNull()?.let(pictures::getOrNull) ?: m.value }

  /** The server says nothing until the model is done, longer than other calls (and OkHttp's 10 s of silence) allow. */
  private fun HttpRequestBuilder.patiently() = timeout {
    requestTimeoutMillis = TIMEOUT_MS
    socketTimeoutMillis = TIMEOUT_MS
  }

  private fun <K, V> lru(max: Int) = object : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>) = size > max
  }

  internal companion object {
    /** Whole mails are big; these are the last ones read. */
    const val MEMORY_DOCUMENTS = 10
    const val TIMEOUT_MS = 180_000L
    private const val PICTURE_MARK = "data:image/x-coco,"
    private val PICTURE = Regex("data:image/[a-z0-9.+-]{1,20};base64,[A-Za-z0-9+/=]{200,}+", RegexOption.IGNORE_CASE)
    private val PICTURE_MARKS = Regex("$PICTURE_MARK(\\d+)")
    const val MAX_PIECE = 6_000
    const val MAX_BATCH_TEXTS = 40
    const val MAX_BATCH_CHARS = 30_000

    private const val SAMPLE_TEXTS = 3
    private const val SAMPLE_CHARS = 1_000

    /** The newest texts the phone can't tell the language of: enough for the server to. */
    private fun sample(texts: List<String>) =
      texts.asReversed().asSequence().filter(LanguageDetector::undecided).map { it.take(SAMPLE_CHARS) }.distinct().take(SAMPLE_TEXTS).toList()

    /** The language most letters of [texts] were in, going by their [answers]. */
    fun mostly(texts: List<String>, answers: List<Translated>): String? =
      texts.indices.groupBy { answers[it].from }.maxByOrNull { (_, at) -> at.sumOf { i -> texts[i].count(Char::isLetter) } }?.key

    /** [text] as pieces of at most [MAX_PIECE] characters, cut at blank lines, then line ends, then anywhere. */
    fun split(text: String, max: Int = MAX_PIECE): List<String> {
      if (text.length <= max) return listOf(text)
      val out = ArrayList<String>()
      var rest = text
      while (rest.length > max) {
        val window = rest.substring(0, max)
        val cut = window.lastIndexOf("\n\n").takeIf { it > max / 2 } ?: window.lastIndexOf('\n').takeIf { it > max / 2 } ?: max
        out.add(rest.substring(0, cut).trimEnd('\n'))
        rest = rest.substring(cut).trimStart('\n')
      }
      if (rest.isNotEmpty()) out.add(rest)
      return out
    }

    /** [texts] in requests of at most [MAX_BATCH_TEXTS] texts and [MAX_BATCH_CHARS] characters. */
    fun batches(texts: List<String>): List<List<String>> {
      val out = ArrayList<List<String>>()
      var cur = ArrayList<String>()
      var chars = 0
      for (t in texts) {
        if (cur.isNotEmpty() && (cur.size >= MAX_BATCH_TEXTS || chars + t.length > MAX_BATCH_CHARS)) {
          out.add(cur)
          cur = ArrayList()
          chars = 0
        }
        cur.add(t)
        chars += t.length
      }
      if (cur.isNotEmpty()) out.add(cur)
      return out
    }
  }
}
