package uz.bilol.assistant

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object SecurePrefs {
    private const val FILE_NAME = "bilol_secure_prefs"
    private const val KEY_SERVER_URL = "server_url"
    private const val KEY_OWNER_PIN = "owner_pin"
    private const val KEY_VOICE_SECRET = "voice_secret"
    private const val KEY_WAKE_ENABLED = "wake_enabled"

    const val DEFAULT_SERVER_URL = "https://bilol-agent.onrender.com"

    private fun prefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                FILE_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (_: Exception) {
            context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        }
    }

    fun getServerUrl(context: Context): String =
        (prefs(context).getString(KEY_SERVER_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL).trimEnd('/')

    fun setServerUrl(context: Context, url: String) {
        prefs(context).edit().putString(KEY_SERVER_URL, url.trim().trimEnd('/')).apply()
    }

    fun getOwnerPin(context: Context): String =
        prefs(context).getString(KEY_OWNER_PIN, "") ?: ""

    fun setOwnerPin(context: Context, pin: String) {
        prefs(context).edit().putString(KEY_OWNER_PIN, pin.trim()).apply()
    }

    fun getVoiceSecret(context: Context): String =
        prefs(context).getString(KEY_VOICE_SECRET, "") ?: ""

    fun setVoiceSecret(context: Context, secret: String) {
        prefs(context).edit().putString(KEY_VOICE_SECRET, secret.trim()).apply()
    }

    fun isWakeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WAKE_ENABLED, false)

    fun setWakeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WAKE_ENABLED, enabled).apply()
    }
}
