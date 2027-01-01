package space.opensensor.data.local.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

interface LanTokenCipherContract {
    fun encrypt(tokenHex: String): String

    /** The token behind [stored]. Anything [encrypt] did not write, plaintext included, throws as malformed. */
    fun decrypt(stored: String): String
}

/** Encrypts LAN bearer tokens with a non-exportable Android Keystore key. */
@Singleton
class LanTokenCipher @Inject constructor() : LanTokenCipherContract {
    private val text = KeystoreText("opensensor_lan_token_v1")

    override fun encrypt(tokenHex: String): String = if (KeystoreText.isEncrypted(tokenHex)) tokenHex else text.encrypt(tokenHex)

    override fun decrypt(stored: String): String = text.decrypt(stored)
}

/** Encrypts short texts with the AES key [alias] of the Android Keystore, which never leaves the phone. */
class KeystoreText(private val alias: String) {
    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        return listOf(
            PREFIX,
            Base64.encodeToString(cipher.iv, Base64.NO_WRAP),
            Base64.encodeToString(cipher.doFinal(text.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP),
        ).joinToString(DELIMITER)
    }

    /** The text behind [stored]. Anything [encrypt] did not write throws [IllegalArgumentException] with [MALFORMED]. */
    fun decrypt(stored: String): String {
        val parts = stored.split(DELIMITER)
        require(parts.size == 3 && parts[0] == PREFIX) { MALFORMED }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(TAG_BITS, Base64.decode(parts[1], Base64.NO_WRAP)),
        )
        return cipher.doFinal(Base64.decode(parts[2], Base64.NO_WRAP)).toString(Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    companion object {
        /** The message of a text that is no envelope of this class. */
        const val MALFORMED = "Malformed encrypted LAN token"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
        private const val PREFIX = "enc1"
        private const val DELIMITER = ":"

        fun isEncrypted(value: String): Boolean = value.startsWith("$PREFIX$DELIMITER")

        /**
         * True only for failures that prove the ciphertext is dead: an authentication tag mismatch
         * (wrong or regenerated key, tampering), a key Android invalidated for good, or a malformed
         * envelope, plaintext included. A `KeyStoreException`, an `UnrecoverableKeyException` or any other
         * `InvalidKeyException` can be a transient Keystore problem and keeps the text.
         */
        fun isDead(error: Exception): Boolean =
            error is AEADBadTagException ||
                error is KeyPermanentlyInvalidatedException ||
                (error is IllegalArgumentException && error.message == MALFORMED)
    }
}
