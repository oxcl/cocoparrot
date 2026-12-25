package app.coco.core.auth

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the stored token blob. Behind an interface so the store is unit-tested on the JVM with a fake. */
interface TokenCipher {
  fun encrypt(plain: ByteArray): ByteArray

  /** Throws if [sealed] was not made by this cipher's key or was changed. */
  fun decrypt(sealed: ByteArray): ByteArray
}

/**
 * AES-256-GCM with a random 12-byte IV per message and an associated-data tag binding the blob to its purpose.
 * Format: version (1 byte) · IV length (1 byte) · IV · ciphertext+tag.
 */
open class AesGcmTokenCipher(private val key: () -> SecretKey) : TokenCipher {
  override fun encrypt(plain: ByteArray): ByteArray {
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, key())
    cipher.updateAAD(AAD)
    val iv = cipher.iv
    val body = cipher.doFinal(plain)
    return ByteBuffer.allocate(2 + iv.size + body.size).put(VERSION).put(iv.size.toByte()).put(iv).put(body).array()
  }

  override fun decrypt(sealed: ByteArray): ByteArray {
    require(sealed.size > 2 && sealed[0] == VERSION) { "Unknown token blob format" }
    val ivLength = sealed[1].toInt()
    require(ivLength in 12..16 && sealed.size > 2 + ivLength) { "Corrupt token blob" }
    val cipher = Cipher.getInstance(TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 2, ivLength))
    cipher.updateAAD(AAD)
    return cipher.doFinal(sealed, 2 + ivLength, sealed.size - 2 - ivLength)
  }

  private companion object {
    const val TRANSFORMATION = "AES/GCM/NoPadding"
    const val VERSION: Byte = 1
    val AAD = "coco-auth-session".toByteArray()
  }
}

/**
 * [AesGcmTokenCipher] with its key in the Android Keystore: generated on first use, never leaves the secure hardware
 * (where the phone has it), not included in backups. A restored backup therefore can't be decrypted: the store treats
 * that as signed out.
 */
class KeystoreTokenCipher(alias: String = "coco_auth_tokens_v1") : AesGcmTokenCipher({ keystoreKey(alias) }) {
  private companion object {
    @Synchronized
    fun keystoreKey(alias: String): SecretKey {
      val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
      (ks.getKey(alias, null) as? SecretKey)?.let { return it }
      val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
      generator.init(
        KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setKeySize(256)
          .setRandomizedEncryptionRequired(true)
          .build(),
      )
      return generator.generateKey()
    }
  }
}
