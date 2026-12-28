package inc.`fun`.joyride.gemini

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class GeminiSecrets(context: Context) {
    private val preferences = context.getSharedPreferences("setup", Context.MODE_PRIVATE)

    fun hasKey() = preferences.contains(KEY)

    fun save(value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        check(preferences.edit().putString(KEY, Base64.encodeToString(packed, Base64.NO_WRAP)).commit()) {
            "Could not save Gemini API key"
        }
    }

    fun read(): String? {
        val packed = preferences.getString(KEY, null)?.let {
            Base64.decode(it, Base64.NO_WRAP)
        } ?: return null
        require(packed.size > IV_BYTES) { "Invalid saved Gemini API key" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(create = false),
            GCMParameterSpec(TAG_BITS, packed.copyOfRange(0, IV_BYTES)))
        return cipher.doFinal(packed.copyOfRange(IV_BYTES, packed.size)).toString(Charsets.UTF_8)
    }

    fun clear() {
        check(preferences.edit().remove(KEY).commit()) { "Could not remove Gemini API key" }
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keys.containsAlias(ALIAS)) keys.deleteEntry(ALIAS)
    }

    private fun key(create: Boolean): SecretKey {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keys.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create) { "Gemini key encryption key is unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    private companion object {
        const val KEY = "gemini_api_key_encrypted"
        const val ALIAS = "joyride.gemini"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
