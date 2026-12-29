package app.coco.cloud.server

import app.coco.core.network.CocoJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.EdECPoint
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.EdECPublicKeySpec
import java.security.spec.NamedParameterSpec
import java.util.Base64

class ServerKeysTest {
  private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
  private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

  /** RFC 8032, 7.1. */
  @Test fun publicKeysAreTheOnesOfTheStandard() {
    listOf(
      "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60" to "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
      "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb" to "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
      "c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7" to "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
    ).forEach { (seed, key) -> assertEquals(key, hex(Ed25519.publicKey(hex(seed)))) }
  }

  @Test fun theKeysThatEncrypt_are32Bytes_newEachTime() {
    val keys = listOf("SEALING_KEY", "SETTINGS_KEY", "TOKEN_ENC_KEY", "TOKEN_ENC_KEY").map { ServerKeys.secret(it, "2026-01-02") }
    assertEquals(List(4) { 32 }, keys.map { Base64.getDecoder().decode(it).size })
    assertEquals(4, keys.toSet().size)
    assertTrue(ServerKeys.secret("SESSION_SECRET", "2026-01-02").length >= 32)
  }

  @Test fun theSigningKeySignsWhatItsPublicHalfVerifies() {
    val jwk = CocoJson.parseToJsonElement(ServerKeys.secret("AUTH_SIGNING_KEYS", "2026-01-02")).jsonArray.single().jsonObject
    fun part(name: String) = Base64.getUrlDecoder().decode(jwk.getValue(name).jsonPrimitive.content)
    assertTrue(jwk.getValue("kid").jsonPrimitive.content.startsWith("2026-01-02-"))
    val x = part("x").reversedArray()
    val odd = x[0].toInt() and 0x80 != 0
    x[0] = (x[0].toInt() and 0x7f).toByte()
    val keys = KeyFactory.getInstance("Ed25519")
    val signature = Signature.getInstance("Ed25519").run {
      initSign(keys.generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, part("d"))))
      update("hello".toByteArray())
      sign()
    }
    assertTrue(
      Signature.getInstance("Ed25519").run {
        initVerify(keys.generatePublic(EdECPublicKeySpec(NamedParameterSpec.ED25519, EdECPoint(odd, BigInteger(1, x)))))
        update("hello".toByteArray())
        verify(signature)
      },
    )
  }
}
