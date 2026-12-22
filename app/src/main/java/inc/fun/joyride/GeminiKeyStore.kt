package inc.`fun`.joyride

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * The user's own free Gemini API key, stored encrypted with an Android
 * Keystore AES-GCM key. The plaintext key is never logged, never put in
 * status output, and only ever sent to Google's Live endpoint as the
 * x-goog-api-key header. No key is baked into the APK.
 */
internal object GeminiKeyStore {
    private const val PREFS = "smartdive_gemini"
    private const val KEY_ALIAS = "smartdive_gemini_api_key"
    private const val FIELD = "gemini_key_enc"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun keystoreKey(create: Boolean): SecretKey? {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.let { return it.secretKey }
        if (!create) return null
        val gen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return gen.generateKey()
    }

    fun save(context: Context, rawKey: String): Boolean {
        val key = rawKey.trim()
        if (!GeminiProtocol.KeyCrypto.looksLikeKey(key)) return false
        return runCatching {
            val ksKey = keystoreKey(create = true) ?: return false
            val packed = GeminiProtocol.KeyCrypto.encrypt(ksKey, key)
            prefs(context).edit().putString(FIELD, packed).apply()
            true
        }.getOrDefault(false)
    }

    fun load(context: Context): String? {
        val packed = prefs(context).getString(FIELD, null) ?: return null
        val ksKey = runCatching { keystoreKey(create = false) }.getOrNull()
            ?: return null
        return GeminiProtocol.KeyCrypto.decrypt(ksKey, packed)
            ?.takeIf { it.isNotBlank() }
    }

    fun hasKey(context: Context): Boolean =
        prefs(context).getString(FIELD, null) != null

    fun clear(context: Context) {
        prefs(context).edit().remove(FIELD).apply()
        runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(KEY_ALIAS)) ks.deleteEntry(KEY_ALIAS)
        }
    }
}
