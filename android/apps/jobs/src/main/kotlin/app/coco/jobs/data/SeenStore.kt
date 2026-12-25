package app.coco.jobs.data

import app.coco.core.network.CocoJson
import app.coco.core.store.CocoStore
import app.coco.jobs.APP_ID
import kotlinx.serialization.KSerializer

/**
 * What the app last saw of the server, kept in core:store so it can be read offline: one JSON document per screen's data
 * ("profile", "entry:<id>", "jobs:active", "job:<id>"…). Reading only; every change goes to the server first. Calls block: use a worker thread.
 */
class SeenStore(private val store: CocoStore) {
  /** Null when it was never seen, or by a version of the app that kept it differently. */
  fun <T> get(key: String, serializer: KSerializer<T>): T? =
    store.value(APP_ID, key)?.let { runCatching { CocoJson.decodeFromString(serializer, it) }.getOrNull() }

  fun <T> put(key: String, serializer: KSerializer<T>, value: T) = store.putValue(APP_ID, key, CocoJson.encodeToString(serializer, value))

  fun remove(key: String) = store.removeValue(APP_ID, key)

  /** Signed out: nothing of the account stays on the phone. */
  fun clear() = store.clear()
}
