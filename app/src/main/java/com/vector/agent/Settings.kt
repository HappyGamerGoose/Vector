package com.vector.agent

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class CoordStyle { PIXELS, THOUSANDTHS }

class Config(
    val endpoint: Endpoint,
    val apiKey: String,
    val model: String,
    val coords: CoordStyle,
    val maxSteps: Int,
    val confirmRisky: Boolean,
) {
    // Not a data class, because that would put the key in toString().
    fun isSameAs(other: Config) = endpoint == other.endpoint && apiKey == other.apiKey && model == other.model &&
        coords == other.coords && maxSteps == other.maxSteps && confirmRisky == other.confirmRisky
}

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiUrl: String
        get() = prefs.getString("url", "").orEmpty()
        set(value) = prefs.edit().putString("url", value.trim()).apply()

    var apiKey: String
        get() = prefs.getString("key", null)?.let(KeyVault::decrypt).orEmpty()
        set(value) {
            val key = cleanKey(value)
            prefs.edit().putString("key", if (key.isEmpty()) null else KeyVault.encrypt(key)).apply()
        }

    var model: String
        get() = prefs.getString("model", "").orEmpty()
        set(value) = prefs.edit().putString("model", value.trim()).apply()

    /** Null means "work it out from the address". */
    var format: ApiFormat?
        get() = ApiFormat.entries.find { it.name == prefs.getString("format", null) }
        set(value) = prefs.edit().putString("format", value?.name).apply()

    /** Null means "work it out from the model name". */
    var coords: CoordStyle?
        get() = CoordStyle.entries.find { it.name == prefs.getString("coords", null) }
        set(value) = prefs.edit().putString("coords", value?.name).apply()

    var maxSteps: Int
        get() = prefs.getInt("maxSteps", 40)
        set(value) = prefs.edit().putInt("maxSteps", value.coerceIn(1, 200)).apply()

    var confirmRisky: Boolean
        get() = prefs.getBoolean("confirmRisky", true)
        set(value) = prefs.edit().putBoolean("confirmRisky", value).apply()

    /** The host the owner agreed to send their screen to. A new address needs a new agreement. */
    var agreedHost: String
        get() = prefs.getString("agreedHost", "").orEmpty()
        set(value) = prefs.edit().putString("agreedHost", value).apply()

    fun hasAgreed(config: Config): Boolean = agreedHost == config.endpoint.host

    /** Null until there is a usable address and a model. The key may be blank: many local servers need none. */
    fun config(): Config? {
        val endpoint = Endpoint.resolve(apiUrl, format)?.takeUnless { it.exposed } ?: return null
        val model = model.ifEmpty { return null }
        return Config(endpoint, apiKey, model, coords ?: guessCoords(model), maxSteps, confirmRisky)
    }

    companion object {
        /** Copying a key from a web page or PDF can bring along line breaks and invisible characters. */
        fun cleanKey(text: String): String =
            text.filterNot { it.isWhitespace() || it.isISOControl() || it.category == CharCategory.FORMAT }

        /** Gemini, Qwen3-VL and GLM-V are trained to point on a 0-1000 grid; most others use image pixels. */
        fun guessCoords(model: String): CoordStyle {
            val name = model.lowercase()
            val grid = "gemini" in name || "qwen3" in name || Regex("glm-[\\d.]+v").containsMatchIn(name)
            return if (grid) CoordStyle.THOUSANDTHS else CoordStyle.PIXELS
        }
    }
}

/** Encrypts the API key with a key held in the phone's hardware-backed keystore. */
private object KeyVault {
    private const val ALIAS = "api-key"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    /** Null if the keystore doesn't work. The API key is then not saved at all, rather than saved in the open. */
    fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    } catch (_: Exception) { // Phone makers' keystores throw more than the documented exceptions.
        null
    }

    fun decrypt(stored: String): String? = try {
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
        String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES))
    } catch (_: Exception) {
        null // The keystore was reset; the user has to enter the key again.
    }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply { init(spec) }
            .generateKey()
    }
}
