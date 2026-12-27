package app.coco.core.auth

import app.coco.core.common.MemoryKeyValueStore

/** Reversible stand-in for the Keystore cipher: XOR plus a marker, so tests see that the stored blob isn't plaintext. */
class FakeCipher : TokenCipher {
  override fun encrypt(plain: ByteArray) = byteArrayOf(0x42) + plain.map { (it.toInt() xor 0x5A).toByte() }
  override fun decrypt(sealed: ByteArray): ByteArray {
    require(sealed.isNotEmpty() && sealed[0] == 0x42.toByte()) { "not sealed by this key" }
    return sealed.drop(1).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
  }
}

val URLS = ServerUrls("https://auth.test", "https://app.test")

fun newStore(kv: MemoryKeyValueStore = MemoryKeyValueStore()) = SecureTokenStore(kv, FakeCipher()).apply { if (!servers.isComplete) servers = URLS }

val ANN = AuthUser(id = 7, username = "ann", kind = "member", apps = listOf("mail", "messenger"))

fun tokenJson(access: String, refresh: String, expiresIn: Long = 900, session: String = "s1") =
  """{"accessToken":"$access","refreshToken":"$refresh","tokenType":"Bearer","expiresIn":$expiresIn,"session":{"id":"$session"},
     "user":{"id":7,"username":"ann","kind":"member","apps":["mail","messenger"],"mfa":false,"disabled":false,"createdAt":1700000000000}}"""
