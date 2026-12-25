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

/** Syncs the phone's data with the server in both directions (docs/pills/API.md "Sync"). One at a time. */
class SyncEngine(private val repo: PillsRepository, private val api: () -> PillsApi) {
  private val mutex = Mutex()

  /** Sends what changed here and takes what changed elsewhere, until both are done. Throws when the server can't be reached. */
  suspend fun sync() = mutex.withLock {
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
      repo.applySync(dirty, PillsRepository.Remote(answer.pills.map(::fromJson), answer.doses, answer.stock), answer.cursor)
      if (!answer.more && dirty.size < BATCH) break
    }
  }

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
