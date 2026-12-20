package com.kinou.gameassist.automap

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object AiSettingsStore {
    private const val TAG = "AiSettingsStore"
    private const val PREFS = "openmapper_ai_settings"
    private const val KEY_API_KEY = "gemini_api_key"
    private const val KEY_MODEL = "gemini_model"
    const val DEFAULT_MODEL = "gemini-2.5-flash"

    @Volatile
    private var cachedPrefs: SharedPreferences? = null

    private fun getPrefs(context: Context): SharedPreferences {
        cachedPrefs?.let { return it }
        return synchronized(this) {
            cachedPrefs ?: createPrefsWithFallback(context.applicationContext).also {
                cachedPrefs = it
            }
        }
    }

    private fun createPrefsWithFallback(appContext: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                PREFS,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Throwable) {
            Log.w(TAG, "Falling back to MODE_PRIVATE prefs for AI settings: ${e.message}")
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    fun getApiKey(context: Context): String =
        runCatching { getPrefs(context).getString(KEY_API_KEY, "") ?: "" }.getOrDefault("")

    fun saveApiKey(context: Context, apiKey: String) {
        runCatching { getPrefs(context).edit().putString(KEY_API_KEY, apiKey.trim()).apply() }
    }

    fun getModel(context: Context): String =
        runCatching {
            val m = getPrefs(context).getString(KEY_MODEL, DEFAULT_MODEL)
            if (m.isNullOrBlank()) DEFAULT_MODEL else m
        }.getOrDefault(DEFAULT_MODEL)

    fun saveModel(context: Context, model: String) {
        val clean = model.trim().ifBlank { DEFAULT_MODEL }
        runCatching { getPrefs(context).edit().putString(KEY_MODEL, clean).apply() }
    }
}
