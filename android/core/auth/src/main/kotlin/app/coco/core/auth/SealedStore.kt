package app.coco.core.auth

import app.coco.core.common.KeyValueStore
import app.coco.core.network.CocoJson
import kotlinx.serialization.KSerializer
import java.util.Base64

/** Values in [kv] encrypted with [cipher]. One that can't be decrypted (a restored backup, a lost key) is forgotten. */
class SealedStore(private val kv: KeyValueStore, private val cipher: TokenCipher) {
  operator fun contains(key: String) = kv.getString(key) != null

  fun <T> read(key: String, serializer: KSerializer<T>): T? {
    val sealed = kv.getString(key) ?: return null
    return runCatching {
      CocoJson.decodeFromString(serializer, cipher.decrypt(Base64.getDecoder().decode(sealed)).decodeToString())
    }.getOrElse {
      kv.remove(key)
      null
    }
  }

  fun <T> write(key: String, value: T?, serializer: KSerializer<T>) {
    if (value == null) {
      kv.remove(key)
      return
    }
    val sealed = cipher.encrypt(CocoJson.encodeToString(serializer, value).encodeToByteArray())
    kv.edit(commit = true) { putString(key, Base64.getEncoder().encodeToString(sealed)) }
  }
}
