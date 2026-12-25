package app.coco.core.common

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * Small persistent settings, the same shape for every app: strings, numbers and flags under string keys.
 * [SharedPreferencesStore] on a phone, [MemoryKeyValueStore] in JVM tests. Apps describe their settings with the
 * property delegates below, e.g. `var lastSyncAt by kv.long("lastSyncAt")`.
 */
interface KeyValueStore {
  fun getString(key: String): String?
  fun getLong(key: String): Long?
  fun getInt(key: String): Int?
  fun getBoolean(key: String): Boolean?
  fun putString(key: String, value: String?)
  fun putLong(key: String, value: Long)
  fun putInt(key: String, value: Int)
  fun putBoolean(key: String, value: Boolean)
  fun remove(vararg keys: String)
  fun clear()

  /** Several changes written together (one disk write on a phone). [commit] waits for the disk. */
  fun edit(commit: Boolean = false, block: KeyValueStore.() -> Unit) = block()

  fun string(key: String, default: String? = null) = Delegate(key, { getString(it) ?: default }, { k, v -> putString(k, v) })
  fun stringOr(key: String, default: String) = Delegate(key, { getString(it) ?: default }, { k, v: String -> putString(k, v) })
  fun long(key: String, default: Long = 0) = Delegate(key, { getLong(it) ?: default }, { k, v: Long -> putLong(k, v) })
  fun int(key: String, default: Int = 0) = Delegate(key, { getInt(it) ?: default }, { k, v: Int -> putInt(k, v) })
  fun boolean(key: String, default: Boolean = false) = Delegate(key, { getBoolean(it) ?: default }, { k, v: Boolean -> putBoolean(k, v) })

  class Delegate<T>(
    private val key: String,
    private val read: (String) -> T,
    private val write: (String, T) -> Unit,
  ) : ReadWriteProperty<Any?, T> {
    override fun getValue(thisRef: Any?, property: KProperty<*>): T = read(key)
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = write(key, value)
  }
}

/** In-memory store for tests and previews. Thread-safe. */
class MemoryKeyValueStore : KeyValueStore {
  private val map = ConcurrentHashMap<String, Any>()
  override fun getString(key: String) = map[key] as? String
  override fun getLong(key: String) = map[key] as? Long
  override fun getInt(key: String) = map[key] as? Int
  override fun getBoolean(key: String) = map[key] as? Boolean
  override fun putString(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
  override fun putLong(key: String, value: Long) { map[key] = value }
  override fun putInt(key: String, value: Int) { map[key] = value }
  override fun putBoolean(key: String, value: Boolean) { map[key] = value }
  override fun remove(vararg keys: String) { keys.forEach { map.remove(it) } }
  override fun clear() = map.clear()
  override fun toString() = map.toString()
}

/** App-private SharedPreferences file [name]. */
class SharedPreferencesStore(private val prefs: SharedPreferences) : KeyValueStore {
  constructor(context: Context, name: String) :
    this(context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE))

  private var batch: SharedPreferences.Editor? = null

  private inline fun write(block: SharedPreferences.Editor.() -> Unit) {
    batch?.let { it.block(); return }
    prefs.edit().apply(block).apply()
  }

  override fun getString(key: String): String? = prefs.getString(key, null)
  override fun getLong(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0) else null
  override fun getInt(key: String): Int? = if (prefs.contains(key)) prefs.getInt(key, 0) else null
  override fun getBoolean(key: String): Boolean? = if (prefs.contains(key)) prefs.getBoolean(key, false) else null
  override fun putString(key: String, value: String?) = write { if (value == null) remove(key) else putString(key, value) }
  override fun putLong(key: String, value: Long) = write { putLong(key, value) }
  override fun putInt(key: String, value: Int) = write { putInt(key, value) }
  override fun putBoolean(key: String, value: Boolean) = write { putBoolean(key, value) }
  override fun remove(vararg keys: String) = write { keys.forEach { remove(it) } }
  override fun clear() = write { clear() }

  @Synchronized
  override fun edit(commit: Boolean, block: KeyValueStore.() -> Unit) {
    val editor = prefs.edit()
    batch = editor
    try {
      block()
    } finally {
      batch = null
    }
    if (commit) editor.commit() else editor.apply()
  }
}
