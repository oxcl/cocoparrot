package app.coco.jobs.data

import app.coco.core.network.ApiException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The owner's profile on this phone: what was last seen of it (from [seen], so it opens at once and offline), refreshed
 * from the server. Everything is saved on the server first; the screens show what it answered. Every change returns the
 * [Change] that [ServerData.undo] takes back.
 */
class ProfileRepository(
  private val seen: SeenStore,
  private val scope: CoroutineScope,
  private val io: CoroutineContext = Dispatchers.IO,
  private val api: () -> JobsApi,
) {
  private val _profile = MutableStateFlow<ProfileResponse?>(null)
  private val _entries = MutableStateFlow<Map<String, Entry>>(emptyMap())

  private val _resumes = MutableStateFlow<List<Resume>?>(null)

  private val changes = Changes()

  /** Null until anything is known (first start, offline). */
  val profile: StateFlow<ProfileResponse?> = _profile.asStateFlow()

  /** The entries seen with their material, bullets and documents, by id. */
  val entries: StateFlow<Map<String, Entry>> = _entries.asStateFlow()

  /** The general one first. Null until they are known. */
  val resumes: StateFlow<List<Resume>?> = _resumes.asStateFlow()

  /** Shows what was last seen, then loads the profile from the server. Throws when it can't be reached. */
  suspend fun refresh() = withContext(io) {
    if (_resumes.value == null) seen.get(RESUMES, ResumesResponse.serializer())?.let { kept -> _resumes.compareAndSet(null, kept.resumes) }
    if (_profile.value == null) seen.get(PROFILE, ProfileResponse.serializer())?.let { kept -> _profile.compareAndSet(null, kept) }
    val (fresh, resumes) = changes.latest { coroutineScope { val r = async { api().resumes() }; api().profile() to r.await() } }
    _profile.value = fresh
    keepProfile()
    _resumes.value = resumes
    keepResumes()
  }

  /** The same for one entry with everything in it. */
  suspend fun refreshEntry(id: String) = withContext(io) {
    if (id !in _entries.value) seen.get(entryKey(id), Entry.serializer())?.let { kept -> _entries.update { if (id in it) it else it + (id to kept) } }
    try {
      put(changes.latest { api().entry(id) })
    } catch (e: ApiException) {
      if (e.status == 404) drop(id)
      throw e
    }
  }

  // ---------------------------------------------------------------- Changes

  suspend fun saveBasics(basics: Basics): Change = change({ api().saveBasics(basics) }) { saved ->
    onProfile { it.copy(basics = saved.copy(languages = it.basics.languages)) }
  }

  suspend fun savePhoto(jpeg: ByteArray): Change = change({ api().savePhoto(jpeg) }) { saved -> onProfile { it.copy(basics = it.basics.copy(photo = saved.photo)) } }

  suspend fun deletePhoto(): Change = change({ api().deletePhoto() }) { onProfile { it.copy(basics = it.basics.copy(photo = "")) } }

  suspend fun photoFile(): ByteArray = api().photo()

  suspend fun saveLanguage(language: Language, isNew: Boolean): Change =
    change({ if (isNew) changes.create(language.id, { api().addLanguage(language) }, { api().saveLanguage(language) }) else api().saveLanguage(language) }) { saved ->
      onLanguages { list -> if (list.any { it.id == saved.id }) list.map { if (it.id == saved.id) saved else it } else list + saved }
    }

  suspend fun deleteLanguage(id: String): Change = change({ api().deleteLanguage(id) }) { onLanguages { list -> list.filter { it.id != id } } }

  suspend fun addResume(resume: Resume): Change = change({ changes.create(resume.id, { api().addResume(resume) }, { api().saveResume(resume) }) }) { placeResume(it) }

  suspend fun saveResume(resume: Resume): Change = change({ api().saveResume(resume) }) { placeResume(it) }

  suspend fun deleteResume(id: String): Change = change({ api().deleteResume(id) }) { onResumes { list -> list.filter { it.id != id } } }

  suspend fun resumeFile(id: String): ByteArray = api().resumePdf(id)

  suspend fun addEntry(entry: NewEntry): Change =
    change({ changes.create(entry.id, { api().addEntry(entry) }, { api().saveEntry(entry.id, EntryChange(entry.onCv, entry.data)) }) }, setOf(entry.id)) { put(it) }

  suspend fun saveEntry(id: String, change: EntryChange): Change = change({ api().saveEntry(id, change) }, setOf(id)) { put(it) }

  suspend fun deleteEntry(id: String): Change = change({ api().deleteEntry(id) }, setOf(id)) { drop(id) }

  /** [entryId] null: about the owner in general. */
  suspend fun addMaterial(id: String, entryId: String?, text: String): Change =
    change({ changes.create(id, { api().addMaterial(id, entryId, text) }, { api().saveMaterial(id, entryId, text) }) }, setOfNotNull(entryId)) { place(it) }

  /** Changes the text of [material], and where it belongs. */
  suspend fun saveMaterial(material: Material, entryId: String?, text: String): Change =
    change({ api().saveMaterial(material.id, entryId, text) }, setOfNotNull(material.entryId, entryId)) { place(it) }

  suspend fun deleteMaterial(material: Material): Change =
    change({ api().deleteMaterial(material.id) }, setOfNotNull(material.entryId)) { removeMaterial(material.id) }

  suspend fun addBullet(bullet: NewBullet): Change = change(
    { changes.create(bullet.id, { api().addBullet(bullet) }, { api().saveBullet(bullet.id, BulletChange(bullet.text, bullet.skills, bullet.angle)) }) },
    setOf(bullet.entryId),
  ) { placeBullet(it) }

  suspend fun saveBullet(bullet: Bullet, change: BulletChange): Change =
    change({ api().saveBullet(bullet.id, change) }, setOf(bullet.entryId)) { placeBullet(it) }

  suspend fun deleteBullet(bullet: Bullet): Change = change({ api().deleteBullet(bullet.id) }, setOf(bullet.entryId)) {
    onEntry(bullet.entryId) { e -> e.copy(bullets = e.bullets.filter { it.id != bullet.id }) }
  }

  suspend fun addDocument(id: String, entryId: String, name: String, mime: String, bytes: ByteArray): Change =
    change({ api().addDocument(id, entryId, name, mime, bytes) }, setOf(entryId)) { saved ->
      onEntry(entryId) { e -> e.copy(documents = e.documents.filter { it.id != saved.id } + saved) }
    }

  suspend fun deleteDocument(document: Document): Change = change({ api().deleteDocument(document.id) }, setOf(document.entryId)) {
    onEntry(document.entryId) { e -> e.copy(documents = e.documents.filter { it.id != document.id }) }
  }

  /** The file of a document. */
  suspend fun documentFile(id: String): ByteArray = api().document(id)

  /** [change] was taken back: shows what the server has now. */
  suspend fun undone(change: Change) {
    changes.note()
    if (_profile.value == null) return
    refresh()
    // Undoing "add an entry" leaves none to load.
    val present = _profile.value?.entries.orEmpty().map { it.id }
    change.entries.forEach { id -> if (id in present) refreshEntry(id) else withContext(io) { drop(id) } }
  }

  /** Signed out: nothing is held any more. */
  fun clear() {
    changes.forget()
    _profile.value = null
    _resumes.value = null
    _entries.value = emptyMap()
  }

  // ---------------------------------------------------------------- Internals

  private suspend fun <T> change(send: suspend () -> Changed<T>, entries: Set<String> = emptySet(), show: (T) -> Unit): Change {
    val answer = send()
    changes.note()
    withContext(io) { show(answer.value) }
    // The counts in the list are the server's; not worth waiting for, or failing over.
    scope.launch { runCatching { refresh() } }
    return Change(answer.undoOrder, entries)
  }

  private fun onProfile(edit: (ProfileResponse) -> ProfileResponse) {
    _profile.update { it?.let(edit) }
    keepProfile()
  }

  private fun onLanguages(edit: (List<Language>) -> List<Language>) = onProfile { it.copy(basics = it.basics.copy(languages = edit(it.basics.languages))) }

  private fun placeResume(resume: Resume) = onResumes { list -> if (list.any { it.id == resume.id }) list.map { if (it.id == resume.id) resume else it } else list + resume }

  private fun onResumes(edit: (List<Resume>) -> List<Resume>) {
    _resumes.update { it?.let(edit) }
    keepResumes()
  }

  private fun onEntry(id: String, edit: (Entry) -> Entry) {
    _entries.update { all -> all[id]?.let { all + (id to edit(it)) } ?: all }
    _entries.value[id]?.let { seen.put(entryKey(id), Entry.serializer(), it) }
  }

  private fun put(entry: Entry) {
    _entries.update { it + (entry.id to entry) }
    seen.put(entryKey(entry.id), Entry.serializer(), entry)
    onProfile { p ->
      val row = entry.copy(
        counts = EntryCounts(entry.material.size, entry.bullets.size, entry.documents.size),
        material = emptyList(), bullets = emptyList(), documents = emptyList(),
      )
      p.copy(entries = if (p.entries.any { it.id == row.id }) p.entries.map { if (it.id == row.id) row else it } else p.entries + row)
    }
  }

  private fun drop(id: String) {
    _entries.update { it - id }
    seen.remove(entryKey(id))
    onProfile { p -> p.copy(entries = p.entries.filter { it.id != id }) }
  }

  private fun place(material: Material) {
    removeMaterial(material.id)
    val entryId = material.entryId
    if (entryId == null) onProfile { it.copy(general = it.general + material) } else onEntry(entryId) { it.copy(material = it.material + material) }
  }

  private fun removeMaterial(id: String) {
    if (_profile.value?.general.orEmpty().any { it.id == id }) onProfile { p -> p.copy(general = p.general.filter { it.id != id }) }
    _entries.value.values.filter { e -> e.material.any { it.id == id } }.forEach { e -> onEntry(e.id) { it.copy(material = it.material.filter { m -> m.id != id }) } }
  }

  private fun placeBullet(bullet: Bullet) = onEntry(bullet.entryId) { e ->
    e.copy(bullets = if (e.bullets.any { it.id == bullet.id }) e.bullets.map { if (it.id == bullet.id) bullet else it } else e.bullets + bullet)
  }

  private fun keepProfile() {
    _profile.value?.let { seen.put(PROFILE, ProfileResponse.serializer(), it) }
  }

  private fun keepResumes() {
    _resumes.value?.let { seen.put(RESUMES, ResumesResponse.serializer(), ResumesResponse(it)) }
  }

  private companion object {
    const val PROFILE = "profile"
    const val RESUMES = "resumes"

    fun entryKey(id: String) = "entry:$id"
  }
}
