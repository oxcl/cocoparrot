package app.coco.jobs.data

import app.coco.core.network.CocoJson
import app.coco.core.store.CocoStore
import app.coco.jobs.APP_ID
import kotlinx.serialization.KSerializer

/** Where a screen's data is kept to be there at once, and offline. */
interface Seen {
  fun <T> get(key: String, serializer: KSerializer<T>): T?

  fun <T> put(key: String, serializer: KSerializer<T>, value: T)

  fun remove(key: String)
}

/** For what is on this phone anyway. */
object NothingSeen : Seen {
  override fun <T> get(key: String, serializer: KSerializer<T>): T? = null
  override fun <T> put(key: String, serializer: KSerializer<T>, value: T) = Unit
  override fun remove(key: String) = Unit
}

/**
 * What the app last saw of the server, kept in core:store so it can be read offline: one JSON document per screen's data
 * ("profile", "entry:<id>", "jobs:active", "job:<id>"…). Reading only; every change goes to the server first. Calls block: use a worker thread.
 */
class SeenStore(private val store: CocoStore) : Seen {
  /** Null when it was never seen, or by a version of the app that kept it differently. */
  override fun <T> get(key: String, serializer: KSerializer<T>): T? =
    store.value(APP_ID, key)?.let { runCatching { CocoJson.decodeFromString(serializer, it) }.getOrNull() }

  override fun <T> put(key: String, serializer: KSerializer<T>, value: T) = store.putValue(APP_ID, key, CocoJson.encodeToString(serializer, value))

  override fun remove(key: String) = store.removeValue(APP_ID, key)

  /** Signed out: nothing of the account stays on the phone. */
  fun clear() = store.clear()
}
