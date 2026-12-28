package app.coco.messenger.cloud

import android.content.Context
import app.coco.core.common.KeyValueStore
import app.coco.core.common.SharedPreferencesStore

/**
 * Registration and sync state of this phone, kept in app-private storage. Who is signed in (and the tokens) is Coco Auth's
 * business (core:auth); this is only what the messenger backend gave this phone.
 */
class CloudConfig(private val kv: KeyValueStore) {
  constructor(context: Context) : this(SharedPreferencesStore(context, "cloud"))

  /** This phone's device id on the messenger server, set once it registered after signing in. */
  var deviceId: String? by kv.string("deviceId")
  val isRegistered: Boolean get() = deviceId != null

  /** Highest SMS row id already uploaded. */
  var lastUploadedId: Long by kv.long("lastUploadedId")
  /** The same for MMS, whose ids are negative, with what files they have. */
  var lastUploadedMmsId: Long by kv.long(MMS)
  var lastSyncAt: Long by kv.long("lastSyncAt")
  var lastError: String? by kv.string("lastError")

  /** Cursor for GET /api/v1/changes. */
  var changesCursor: Long by kv.long("changesCursor")

  /** What was starred, pinned and archived before this phone was registered is kept on it too (PhoneState). */
  var marksKept: Boolean by kv.boolean("marksKept")

  /** Whether texts of strangers are looked at as they arrive (SpamFilter). */
  var spamFilter: Boolean by kv.boolean("spamFilter", default = true)

  /** The account ([Cloud.accountKey]) that what is kept on this phone belongs to, also after the server ended its session; null for none. */
  var owner: String? by kv.string("ownerAccount")
  var ownerName: String? by kv.string("ownerName")

  /** This phone's lines (SIMs) as the server numbered them, as JSON [OwnLine]. */
  var ownLinesJson: String? by kv.string("ownLines")
  var linesRegisteredAt: Long by kv.long("linesRegisteredAt")

  /**
   * Outbox ids this phone already handed to the radio (newest last, capped). The server hands an unconfirmed item out
   * again after a while; this keeps that from ever sending the same SMS twice.
   */
  fun outboxHandled(id: String): Boolean = kv.getString("outboxHandled").orEmpty().split(',').contains(id)

  @Synchronized
  fun markOutboxHandled(id: String) {
    val ids = kv.getString("outboxHandled").orEmpty().split(',').filter { it.isNotEmpty() && it != id }
    kv.edit(commit = true) { putString("outboxHandled", (ids.takeLast(199) + id).joinToString(",")) }
  }

  fun saveRegistration(deviceId: String) = kv.edit {
    putString("deviceId", deviceId)
    putLong("lastUploadedId", 0) // upload the full history to this server
    putLong(MMS, 0)
    putLong("changesCursor", System.currentTimeMillis())
    putLong("linesRegisteredAt", 0)
    putBoolean("marksKept", false)
    remove("ownLines")
  }

  fun clearRegistration() = kv.edit {
    remove("deviceId", "ownLines")
    putLong("lastUploadedId", 0)
    putLong(MMS, 0)
    putLong("linesRegisteredAt", 0)
  }

  private companion object {
    const val MMS = "lastMmsWithFiles"
  }
}
