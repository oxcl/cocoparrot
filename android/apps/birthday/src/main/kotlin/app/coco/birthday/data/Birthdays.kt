package app.coco.birthday.data

import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.builtins.ListSerializer

/**
 * The people on this phone: the last list the server sent (kept in storage, so the list opens at once and offline),
 * refreshed from the server. Everything is saved on the server first; the screen shows what it answered.
 */
class Birthdays(private val kv: KeyValueStore, private val api: () -> BirthdayApi) {
  private val serializer = ListSerializer(PersonDto.serializer())
  private val _people = MutableStateFlow<List<PersonDto>?>(kv.getString(KEY)?.let { runCatching { CocoJson.decodeFromString(serializer, it) }.getOrNull() })

  /** Null until anything is known (first start, offline). */
  val people: StateFlow<List<PersonDto>?> = _people.asStateFlow()

  private fun change(next: (List<PersonDto>) -> List<PersonDto>) {
    val list = _people.updateAndGet { next(it.orEmpty()) }!!
    kv.putString(KEY, CocoJson.encodeToString(serializer, list))
  }

  /** Loads the list from the server. Throws when the server can't be reached. */
  suspend fun refresh() {
    val list = api().people().people
    change { list }
  }

  /** True the first time it is called for an account: whether to offer importing the phone's contacts. */
  fun takeImportOffer(): Boolean {
    if (kv.getString(IMPORT_OFFERED_KEY) != null) return false
    kv.putString(IMPORT_OFFERED_KEY, "1")
    return true
  }

  suspend fun save(person: PersonDto) {
    val saved = if (person.id == null) api().createPerson(person) else api().updatePerson(person.id, person)
    change { people -> people.filter { it.id != saved.id } + saved }
  }

  suspend fun delete(id: String) {
    api().deletePerson(id)
    change { people -> people.filter { it.id != id } }
  }

  /** Stars or unstars at once on screen; put back when the server can't be told. */
  suspend fun setStarred(person: PersonDto, starred: Boolean) {
    fun show(value: Boolean) = change { people -> people.map { if (it.id == person.id) it.copy(starred = value) else it } }
    show(starred)
    try {
      api().updatePerson(person.id!!, person.copy(starred = starred))
    } catch (e: Exception) {
      show(person.starred)
      throw e
    }
  }

  /** Adds [people] in the batches the server takes; returns how many were new. */
  suspend fun import(people: List<PersonDto>): ImportResult {
    var created = 0
    var skipped = 0
    for (batch in people.chunked(IMPORT_BATCH)) api().importPeople(batch).let { created += it.created; skipped += it.skipped }
    refresh()
    return ImportResult(created, skipped)
  }

  /** Signed out: nothing of the account stays on the phone. */
  fun clear() {
    _people.value = null
    kv.remove(KEY)
    kv.remove(IMPORT_OFFERED_KEY)
  }

  companion object {
    private const val KEY = "people"
    private const val IMPORT_OFFERED_KEY = "import-offered"
    private const val IMPORT_BATCH = 100
  }
}
