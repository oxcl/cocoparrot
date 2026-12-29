package app.coco.cloud.server

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** The secrets of a new server, made up on the phone (the same as workers/auth/scripts/keygen.mjs). */
internal object ServerKeys {
  private val random = SecureRandom()

  fun bytes(count: Int) = ByteArray(count).also(random::nextBytes)

  fun token(count: Int): String = url(bytes(count))

  fun secret(name: String, today: String): String = when (name) {
    "AUTH_SIGNING_KEYS" -> {
      val seed = bytes(32)
      val kid = "$today-${bytes(4).joinToString("") { "%02x".format(it) }}"
      """[{"kty":"OKP","crv":"Ed25519","d":"${url(seed)}","x":"${url(Ed25519.publicKey(seed))}","kid":"$kid","alg":"EdDSA","use":"sig"}]"""
    }
    "PASSWORD_PEPPER" -> {
      val id = "p${today.replace("-", "")}"
      """{"current":"$id","keys":{"$id":"${Base64.getEncoder().encodeToString(bytes(32))}"}}"""
    }
    "SEALING_KEY", "SETTINGS_KEY", "TOKEN_ENC_KEY" -> Base64.getEncoder().encodeToString(bytes(32))
    "SESSION_SECRET" -> token(32)
    else -> error("No way to make up $name")
  }

  private fun url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

/**
 * The public key of an Ed25519 seed (RFC 8032, 5.1.5). Android has Ed25519 only since version 13. It is worked out once,
 * for a new server, and nothing is ever signed here, so it is written to be read and not to be fast.
 */
internal object Ed25519 {
  private val p = BigInteger.valueOf(2).pow(255) - BigInteger.valueOf(19)
  private val d = (BigInteger.valueOf(-121665) * BigInteger.valueOf(121666).modInverse(p)).mod(p)
  private val base = Point(
    BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
    BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"),
  )

  private class Point(val x: BigInteger, val y: BigInteger) {
    operator fun plus(o: Point): Point {
      val k = (d * x * o.x * y * o.y).mod(p)
      return Point(
        ((x * o.y + y * o.x) * (BigInteger.ONE + k).modInverse(p)).mod(p),
        ((y * o.y + x * o.x) * (BigInteger.ONE - k).modInverse(p)).mod(p),
      )
    }
  }

  fun publicKey(seed: ByteArray): ByteArray {
    require(seed.size == 32)
    val h = MessageDigest.getInstance("SHA-512").digest(seed).copyOf(32)
    h[0] = (h[0].toInt() and 248).toByte()
    h[31] = ((h[31].toInt() and 127) or 64).toByte()
    val scalar = BigInteger(1, h.reversedArray())
    var sum = Point(BigInteger.ZERO, BigInteger.ONE)
    for (bit in scalar.bitLength() - 1 downTo 0) {
      sum += sum
      if (scalar.testBit(bit)) sum += base
    }
    val out = ByteArray(32)
    val y = sum.y.toByteArray().reversedArray()
    y.copyInto(out, 0, 0, minOf(32, y.size))
    if (sum.x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
    return out
  }
}
