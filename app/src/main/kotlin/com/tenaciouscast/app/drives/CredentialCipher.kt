package com.tenaciouscast.app.drives

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts with AES-GCM. The result contains the initialization vector and the encrypted data. */
class AesGcmCipher(private val key: () -> SecretKey) {
    /** The same [context] is necessary to decrypt. Thus nobody can move the data to a different drive entry. */
    fun encrypt(data: ByteArray, context: String): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(context.toByteArray())
        return cipher.iv + cipher.doFinal(data)
    }

    @Throws(GeneralSecurityException::class)
    fun decrypt(data: ByteArray, context: String): ByteArray {
        if (data.size <= IV_BYTES) throw GeneralSecurityException("The encrypted data is too short")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, data, 0, IV_BYTES))
        cipher.updateAAD(context.toByteArray())
        return cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}

private const val PROVIDER = "AndroidKeyStore"
private const val KEY_NAME = "drive-credentials"
private val keyLock = Any()

/** The key stays in the Android Keystore. The app cannot read its value. */
fun keystoreKey(): SecretKey = synchronized(keyLock) {
    val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
    (store.getKey(KEY_NAME, null) as? SecretKey)?.let { return it }
    KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply {
        init(
            KeyGenParameterSpec.Builder(KEY_NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
    }.generateKey()
}
