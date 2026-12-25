package app.coco.core.push.unified

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec

class WebPushKeysTest {
  /** The example of RFC 8291, appendix A; packages/push seals the same bytes. */
  private val example = WebPushKeys(
    public = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4",
    private = pkcs8("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94"),
    auth = "BTBZMqHH6r4Tts7J_aSIgg",
  )
  private val sealed = WebPushKeys.unb64(
    "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
  )

  @Test fun theStandardsExample_isRead() {
    assertEquals("When I grow up, I want to be a watermelon", example.decrypt(sealed).decodeToString())
  }

  /** Made by `encrypt(packData(…))` of packages/push for the same keys. */
  @Test fun whatOurServersSend_isRead() {
    val data = example.open(WebPushKeys.unb64(OURS))
    assertEquals(mapOf("kind" to "item", "app" to "messenger", "id" to "42", "thread" to "t", "who" to "مریم"), data - "snippet")
    assertEquals("سلام! 👋 " + "فردا می‌بینمت. ".repeat(20), data["snippet"])
  }

  @Test fun aMessageForOthers_changedOrCut_isRefused() {
    assertThrows(Exception::class.java) { WebPushKeys.make().decrypt(sealed) }
    assertThrows(Exception::class.java) { example.decrypt(sealed.copyOf().also { it[100] = (it[100] + 1).toByte() }) }
    assertThrows(Exception::class.java) { example.decrypt(sealed.copyOf(60)) }
    // A key that isn't on the curve.
    assertThrows(IllegalArgumentException::class.java) { example.decrypt(sealed.copyOf().also { it[40] = (it[40] + 1).toByte() }) }
  }

  @Test fun newKeys_haveTheLengthsServersWant() {
    val k = WebPushKeys.make()
    assertEquals(listOf(65, 16), listOf(WebPushKeys.unb64(k.public).size, WebPushKeys.unb64(k.auth).size))
  }

  private fun pkcs8(d: String): String {
    val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
    return WebPushKeys.b64(KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, WebPushKeys.unb64(d)), curve)).encoded)
  }

  private companion object {
    const val OURS = "zzOd7J2xBJyi5fJqAUpDsAAAEABBBGEzoMzsxrcMK9jrAGn4QLRszQUgwk503pUp5c57UKdlBFBiBWjdc-1kMmt0DRzTGi7DjTaDDOvB2AXyUlFpPKFO9s4VdNvnaSgk9ixMl95Ga8zPE_5kXKd7nmqW8bovGaOtdYx5qPd7BU6hpChBLIxbU3Ot8V9Sigaj8pwZdOa4tklwu5O7rz2E810RkcZOn9EJFbtflwjrfemH62OtPgsQOz9BlMGtJXyQOkgFYKdvy6ida9lHt42QbkV-m-2_XINBu2Ts7gnotomBj5lQbGTfIbP9iA"
  }
}
