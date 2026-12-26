package app.coco.core.push.unified

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * This app's side of Web Push encryption (RFC 8291, `aes128gcm`): its server seals each message with [public] and [auth], and
 * only the private key here opens it. All base64url; the sending side is packages/push/src/webpush.ts.
 */
@Serializable
internal data class WebPushKeys(val public: String, val private: String, val auth: String) {

  /** The data message in [body]; throws when it wasn't sealed for these keys. */
  fun open(body: ByteArray): Map<String, String> {
    // Raw deflate ends with a byte of its own that isn't data. What a message of 4 KB unpacks to stays small as well.
    val inflater = Inflater(true).apply { setInput(decrypt(body) + 0) }
    val json = ByteArray(MAX_JSON)
    var size = 0
    while (!inflater.finished()) {
      val more = inflater.inflate(json, size, json.size - size)
      require(more > 0) { "Cut off, or too long" }
      size += more
    }
    inflater.end()
    return Json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), json.decodeToString(0, size))
  }

  fun decrypt(body: ByteArray): ByteArray {
    require(body.size > 21) { "Too short" }
    val salt = body.copyOf(16)
    val keyEnd = 21 + (body[20].toInt() and 0xff)
    require(keyEnd == 86 && body.size > keyEnd) { "Not a Web Push message" }
    val theirs = body.copyOfRange(21, keyEnd)
    val factory = KeyFactory.getInstance("EC")
    val shared = KeyAgreement.getInstance("ECDH").run {
      init(factory.generatePrivate(PKCS8EncodedKeySpec(unb64(private))))
      doPhase(factory.generatePublic(ECPublicKeySpec(point(theirs), CURVE)), true)
      generateSecret()
    }
    val secret = hkdf(unb64(auth), shared, "WebPush: info\u0000".encodeToByteArray() + unb64(public) + theirs, 32)
    val key = hkdf(salt, secret, "Content-Encoding: aes128gcm\u0000".encodeToByteArray(), 16)
    val iv = hkdf(salt, secret, "Content-Encoding: nonce\u0000".encodeToByteArray(), 12)
    val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
      init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
      doFinal(body, keyEnd, body.size - keyEnd)
    }
    // The text ends with a 2 (the last record), after which there may be zeros.
    val end = plain.indexOfLast { it != 0.toByte() }
    require(end >= 0 && plain[end] == 2.toByte()) { "Not the only record" }
    return plain.copyOf(end)
  }

  companion object {
    private const val MAX_JSON = 64 * 1024
    private val CURVE: ECParameterSpec =
      AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)

    fun make(): WebPushKeys {
      val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
      val w = (pair.public as ECPublicKey).w
      return WebPushKeys(
        b64(byteArrayOf(4) + fixed(w.affineX) + fixed(w.affineY)), b64(pair.private.encoded),
        b64(ByteArray(16).also(SecureRandom()::nextBytes)),
      )
    }

    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)

    /** A point of the curve; one that isn't on it could give away the private key. */
    private fun point(raw: ByteArray): ECPoint {
      require(raw.size == 65 && raw[0] == 4.toByte()) { "Not a key" }
      val x = BigInteger(1, raw.copyOfRange(1, 33))
      val y = BigInteger(1, raw.copyOfRange(33, 65))
      val p = (CURVE.curve.field as java.security.spec.ECFieldFp).p
      val right = (x.pow(3) + CURVE.curve.a * x + CURVE.curve.b).mod(p)
      require(x < p && y < p && y.pow(2).mod(p) == right) { "Not a point of the curve" }
      return ECPoint(x, y)
    }

    private fun fixed(n: BigInteger): ByteArray = n.toByteArray().let { b ->
      if (b.size >= 32) b.copyOfRange(b.size - 32, b.size) else ByteArray(32 - b.size) + b
    }

    private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    /** One round is enough: never more than 32 bytes. */
    private fun hkdf(salt: ByteArray, key: ByteArray, info: ByteArray, bytes: Int) = hmac(hmac(salt, key), info + 1).copyOf(bytes)
  }
}
