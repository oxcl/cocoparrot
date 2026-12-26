package app.coco.pills.data

import app.coco.core.network.CocoJson
import app.coco.pills.core.Pill
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * Whose data it is: the user, and the Coco Auth they are a user of. The number alone doesn't say it: the first user of every
 * server is number 1.
 */
fun accountKey(authUrl: String, userId: Long) = "$userId@$authUrl"

/** Whose data it is ([key]: [accountKey]), and the [name] to call them by. */
data class Owner(val key: String, val name: String)

/** There are pills here of another account than [account], which is signed in: the person says what becomes of them. */
fun Snapshot.isOfAnotherThan(account: String) = owner != null && owner != account && pills.isNotEmpty()

/**
 * Syncs the phone's data with the server in both directions (docs/pills/API.md "Sync"), for the [account] that is signed in
 * (null without one). One at a time.
 */
class SyncEngine(private val repo: PillsRepository, private val account: () -> Owner?, private val api: () -> PillsApi) {
  private val mutex = Mutex()

  /**
   * Sends what changed here and takes what changed elsewhere, until both are done. Does nothing without an account, or while
   * what is here belongs to another one. Throws when the server can't be reached.
   */
  suspend fun sync(): Unit = mutex.withLock {
    val me = account() ?: return
    if (repo.state.value.isOfAnotherThan(me.key)) return
    if (repo.state.value.owner != me.key && !adopt(me)) return
    repo.nameOwner(me.name)
    var rounds = 0
    while (rounds++ < MAX_ROUNDS) {
      val dirty = repo.dirty(BATCH)
      val answer = api().sync(
        SyncBody(
          cursor = repo.cursor,
          pills = dirty.pills.map(::toJson),
          doses = dirty.doses,
          stock = dirty.stock,
        ),
      )
      if (account()?.key != me.key) return
      repo.applySync(dirty, answer.remote(), answer.cursor)
      if (!answer.more && dirty.size < BATCH) break
    }
  }

  /** The first sync of an account on this phone: everything it has on the server comes first, then what is here is added to it. */
  private suspend fun adopt(me: Owner): Boolean {
    if (repo.state.value.owner != null) repo.clear() // of another account, and without a pill
    var cursor = 0L
    var all = PillsRepository.Remote(emptyList(), emptyList(), emptyList())
    do {
      val answer = api().sync(SyncBody(cursor, emptyList(), emptyList(), emptyList()))
      all += answer.remote()
      cursor = answer.cursor
    } while (answer.more)
    if (account()?.key != me.key) return false
    repo.adopt(me.key, all, cursor)
    return true
  }

  /** Runs [change] while nothing is syncing: signing out, and what becomes of the data then. */
  suspend fun <T> between(change: suspend () -> T): T = mutex.withLock { change() }

  private fun SyncAnswer.remote() = PillsRepository.Remote(pills.map(::fromJson), doses, stock)

  companion object {
    /** The server takes at most 500 changes at a time. */
    const val BATCH = 200
    private const val MAX_ROUNDS = 50

    fun toJson(c: PillChange): JsonElement = when (c) {
      is PillChange.Upsert -> CocoJson.encodeToJsonElement(Pill.serializer(), c.pill)
      is PillChange.Delete -> buildJsonObject {
        put("id", c.id)
        put("deleted", true)
        put("updatedAt", c.updatedAt)
      }
    }

    fun fromJson(e: JsonElement): PillChange {
      val o: JsonObject = e.jsonObject
      return if (o["deleted"]?.jsonPrimitive?.boolean == true) PillChange.Delete(o["id"]!!.jsonPrimitive.content, (o["updatedAt"] as JsonPrimitive).long)
      else PillChange.Upsert(CocoJson.decodeFromJsonElement(Pill.serializer(), e))
    }
  }
}
