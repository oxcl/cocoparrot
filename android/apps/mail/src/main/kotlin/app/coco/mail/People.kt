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

@Serializable
data class Sending(val accounts: List<Account> = emptyList(), val own: Map<Int, List<String>> = emptyMap())

/** What a mail can be sent from: the accounts, and the addresses in use at each own domain. Kept on the phone, to write offline too. */
class Senders(private val file: File, private val api: () -> MailApi) {
  @Volatile private var known: Sending = runCatching { CocoJson.decodeFromString(Sending.serializer(), file.readText()) }.getOrDefault(Sending())
  val accounts get() = known.accounts
  /** The addresses of [account], the last used first. */
  fun own(account: Int): List<String> = known.own[account].orEmpty()

  suspend fun refresh(): List<Account> {
    val accounts = api().accounts()
    keep { s -> Sending(accounts, s.own.filterKeys { id -> accounts.any { it.id == id } }) }
    return accounts
  }

  suspend fun refreshOwn(account: Int): List<String> {
    val list = api().aliases(account).aliases.filter { it.enabled }.map { it.address }
    keep { it.copy(own = it.own + (account to list)) }
    return list
  }

  @Synchronized private fun keep(change: (Sending) -> Sending) {
    known = change(known)
    file.writeText(CocoJson.encodeToString(Sending.serializer(), known))
  }

  @Synchronized fun clear() { known = Sending(); file.delete() }
}

private val LOCAL_PART = Regex("[a-z0-9][a-z0-9._+-]{0,63}")

/** What stands before the @ of an address at [domain], from what was typed: that part, or the whole address. */
fun localPart(typed: String, domain: String): String = typed.trim().lowercase().removeSuffix("@$domain")

/** Why [draft] can't be sent as it is, or null. [domain]: it goes from this own domain, which needs to know the address there. */
fun missing(draft: Draft, domain: String?): String? {
  val wrong = listOf(draft.to, draft.cc, draft.bcc).flatMap(::splitAddresses).firstOrNull { !isRecipient(it) }
  return when {
    wrong != null -> "“$wrong” is not an email address."
    domain == null -> null
    draft.from == null -> "Which address @$domain should it come from?"
    !draft.from.endsWith("@$domain") || !LOCAL_PART.matches(localPart(draft.from, domain)) -> "“${draft.from}” can't be an address: use letters, digits, dots and hyphens."
    else -> null
  }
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
