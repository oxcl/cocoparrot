package app.coco.mail

import app.coco.core.items.TextFold
import app.coco.core.network.CocoJson
import kotlinx.serialization.Serializable
import java.io.File

/** Someone mail was exchanged with; the server ranks them (GET /api/contacts). */
@Serializable
data class Person(val name: String = "", val address: String) {
  /** As it is written in a To line. */
  val written: String
    get() = when {
      name.isBlank() -> address
      name.any { it in "()<>@,;:\\\".[]" } -> "\"${name.replace("\\", "\\\\").replace("\"", "\\\"")}\" <$address>"
      else -> "$name <$address>"
    }
}

@Serializable
data class People(val items: List<Person> = emptyList())

/** The people suggested while an address is typed, kept on the phone so that they are there at once and offline. */
class AddressBook(private val file: File, private val api: () -> MailApi) {
  @Volatile var people: List<Person> = runCatching { CocoJson.decodeFromString(People.serializer(), file.readText()).items }.getOrDefault(emptyList()); private set
  private var askedAt = 0L

  /** Asked for when someone starts to write, once an hour. */
  suspend fun refresh(now: Long = System.currentTimeMillis()) {
    if (now - askedAt < 3600_000) return
    val answer = api().contacts()
    askedAt = now
    people = answer.items
    file.writeText(CocoJson.encodeToString(People.serializer(), answer))
  }

  fun clear() { people = emptyList(); askedAt = 0; file.delete() }
}

/** Everyone with a word or an address that begins with [typed], the likeliest first, but nobody in [taken] (addresses). */
fun suggest(people: List<Person>, typed: String, taken: Collection<String>, limit: Int = 5): List<Person> {
  val wanted = TextFold.normalize(typed.trim())
  if (wanted.isEmpty()) return emptyList()
  return people.asSequence()
    .filter { it.address !in taken }
    .filter { p -> p.address.startsWith(wanted) || p.address.substringAfter('@').startsWith(wanted) || " ${TextFold.normalize(p.name)}".contains(" $wanted") }
    .take(limit).toList()
}

/** The recipients in a To line: split at its commas, but not at one inside a quoted name. */
fun splitAddresses(line: String): List<String> {
  val parts = mutableListOf(StringBuilder())
  var quoted = false
  for (c in line) {
    if (c == '"') quoted = !quoted
    if (!quoted && (c == ',' || c == ';' || c == '\n')) parts += StringBuilder() else parts.last().append(c)
  }
  return parts.map { it.toString().trim() }.filter { it.isNotEmpty() }
}

private val ADDRESS = Regex("[^\\s@<>\",;]+@[^\\s@<>\",;]+\\.[^\\s@<>\",;.]+")

/** Whether mail can go to what was typed: an address, alone or behind a name. */
fun isRecipient(text: String): Boolean = ADDRESS.matches(if (text.trim().endsWith(">")) text.substringAfterLast('<').substringBefore('>').trim() else text.trim())
