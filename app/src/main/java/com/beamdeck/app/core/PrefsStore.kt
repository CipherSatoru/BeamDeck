package com.beamdeck.app.core

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

enum class DeviceModeOverride {
    AUTO, FORCE_TV, FORCE_PHONE
}

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

data class SavedTv(
    val ip: String,
    val port: Int,
    val name: String,
    val authToken: String,
    val isVitronTv: Boolean = false,
    val lastConnectedMs: Long = System.currentTimeMillis()
)

data class TextSnippet(
    val id: String,
    val label: String,
    val text: String
)

class PrefsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("beamdeck_prefs", Context.MODE_PRIVATE)

    var deviceModeOverride: DeviceModeOverride
        get() = runCatching {
            DeviceModeOverride.valueOf(prefs.getString(KEY_DEVICE_MODE, DeviceModeOverride.AUTO.name)!!)
        }.getOrDefault(DeviceModeOverride.AUTO)
        set(value) = prefs.edit().putString(KEY_DEVICE_MODE, value.name).apply()

    var themeMode: ThemeMode
        get() = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)!!)
        }.getOrDefault(ThemeMode.SYSTEM)
        set(value) = prefs.edit().putString(KEY_THEME_MODE, value.name).apply()

    var vitronManualConfirmed: Boolean
        get() = prefs.getBoolean(KEY_VITRON_CONFIRMED, false)
        set(value) = prefs.edit().putBoolean(KEY_VITRON_CONFIRMED, value).apply()

    var tvFriendlyName: String
        get() = prefs.getString(KEY_TV_NAME, null) ?: defaultTvName()
        set(value) = prefs.edit().putString(KEY_TV_NAME, value.trim().ifEmpty { defaultTvName() }).apply()

    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(KEY_AUTO_START_BOOT, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_START_BOOT, value).apply()

    var keepTvAwake: Boolean
        get() = prefs.getBoolean(KEY_KEEP_AWAKE, false)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_AWAKE, value).apply()

    var nightDimmerLevel: Float
        get() = prefs.getFloat(KEY_DIMMER_LEVEL, 0f).coerceIn(0f, 0.72f)
        set(value) = prefs.edit().putFloat(KEY_DIMMER_LEVEL, value.coerceIn(0f, 0.72f)).apply()

    var nightWarmFilter: Boolean
        get() = prefs.getBoolean(KEY_WARM_FILTER, true)
        set(value) = prefs.edit().putBoolean(KEY_WARM_FILTER, value).apply()

    var tvPairingCode: String
        get() {
            val existing = prefs.getString(KEY_TV_PIN, null)
            if (existing != null && existing.length == 4 && existing.all { it.isDigit() }) {
                return existing
            }
            val generated = generatePin()
            prefs.edit().putString(KEY_TV_PIN, generated).apply()
            return generated
        }
        set(value) = prefs.edit().putString(KEY_TV_PIN, value).apply()

    fun regeneratePairingCode(): String {
        val code = generatePin()
        tvPairingCode = code
        return code
    }

    fun getAuthorizedTokens(): Set<String> =
        prefs.getStringSet(KEY_AUTH_TOKENS, emptySet())?.toSet() ?: emptySet()

    fun addAuthorizedToken(token: String) {
        val set = getAuthorizedTokens().toMutableSet()
        set.add(token)
        // Keep last 20 paired devices max
        val trimmed = if (set.size > 20) set.toList().takeLast(20).toSet() else set
        prefs.edit().putStringSet(KEY_AUTH_TOKENS, trimmed).apply()
    }

    fun getSavedTvs(): List<SavedTv> {
        val raw = prefs.getString(KEY_SAVED_TVS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                SavedTv(
                    ip = obj.getString("ip"),
                    port = obj.optInt("port", 48722),
                    name = obj.optString("name", "Living Room TV"),
                    authToken = obj.optString("authToken", ""),
                    isVitronTv = obj.optBoolean("isVitronTv", false),
                    lastConnectedMs = obj.optLong("lastConnectedMs", 0L)
                )
            }.sortedByDescending { it.lastConnectedMs }
        }.getOrDefault(emptyList())
    }

    fun saveTv(tv: SavedTv) {
        val list = getSavedTvs().filterNot { it.ip == tv.ip }.toMutableList()
        list.add(0, tv.copy(lastConnectedMs = System.currentTimeMillis()))
        val arr = JSONArray()
        list.take(10).forEach { item ->
            arr.put(JSONObject().apply {
                put("ip", item.ip)
                put("port", item.port)
                put("name", item.name)
                put("authToken", item.authToken)
                put("isVitronTv", item.isVitronTv)
                put("lastConnectedMs", item.lastConnectedMs)
            })
        }
        prefs.edit().putString(KEY_SAVED_TVS, arr.toString()).apply()
    }

    fun removeSavedTv(ip: String) {
        val list = getSavedTvs().filterNot { it.ip == ip }
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(JSONObject().apply {
                put("ip", item.ip)
                put("port", item.port)
                put("name", item.name)
                put("authToken", item.authToken)
                put("isVitronTv", item.isVitronTv)
                put("lastConnectedMs", item.lastConnectedMs)
            })
        }
        prefs.edit().putString(KEY_SAVED_TVS, arr.toString()).apply()
    }

    fun getSnippets(): List<TextSnippet> {
        val raw = prefs.getString(KEY_SNIPPETS, null)
        if (raw == null) {
            return listOf(
                TextSnippet("default_yt", "YouTube 4K", "4K HDR nature documentary"),
                TextSnippet("default_url", "Google", "https://www.google.com")
            )
        }
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                TextSnippet(
                    id = obj.getString("id"),
                    label = obj.getString("label"),
                    text = obj.getString("text")
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveSnippets(snippets: List<TextSnippet>) {
        val arr = JSONArray()
        snippets.take(25).forEach {
            arr.put(JSONObject().apply {
                put("id", it.id)
                put("label", it.label)
                put("text", it.text)
            })
        }
        prefs.edit().putString(KEY_SNIPPETS, arr.toString()).apply()
    }

    fun getRecentTexts(): List<String> {
        val raw = prefs.getString(KEY_RECENT_TEXTS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrDefault(emptyList())
    }

    fun addRecentText(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val updated = listOf(trimmed) + getRecentTexts().filterNot { it == trimmed }.take(9)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        prefs.edit().putString(KEY_RECENT_TEXTS, arr.toString()).apply()
    }

    fun clearRecentTexts() {
        prefs.edit().remove(KEY_RECENT_TEXTS).apply()
    }

    var lastUpdateCheckMs: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, value).apply()

    var dismissedUpdateTag: String
        get() = prefs.getString(KEY_DISMISSED_UPDATE_TAG, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_DISMISSED_UPDATE_TAG, value).apply()

    /** "STANDARD" (25-90s buffer), "ANTI_BUFFER" (45-120s extra cushion), or "FAST_START" (10-45s). */
    var streamBufferMode: String
        get() = prefs.getString(KEY_STREAM_BUFFER_MODE, "STANDARD").orEmpty().ifBlank { "STANDARD" }
        set(value) = prefs.edit().putString(KEY_STREAM_BUFFER_MODE, value).apply()

    private fun generatePin(): String {
        val rng = SecureRandom()
        return (1000 + rng.nextInt(9000)).toString()
    }

    private fun defaultTvName(): String {
        val brand = Build.BRAND?.replaceFirstChar { it.uppercase() }.orEmpty()
        val model = Build.MODEL.orEmpty()
        val combined = when {
            model.contains(brand, ignoreCase = true) -> model
            brand.isNotEmpty() -> "$brand $model"
            else -> "Smart TV"
        }.trim()
        return if (combined.length > 26) combined.take(26) else combined
    }

    companion object {
        private const val KEY_DEVICE_MODE = "device_mode_override"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_VITRON_CONFIRMED = "vitron_manual_confirmed"
        private const val KEY_TV_NAME = "tv_friendly_name"
        private const val KEY_AUTO_START_BOOT = "auto_start_boot"
        private const val KEY_KEEP_AWAKE = "keep_tv_awake"
        private const val KEY_DIMMER_LEVEL = "night_dimmer_level"
        private const val KEY_WARM_FILTER = "night_warm_filter"
        private const val KEY_TV_PIN = "tv_pairing_pin"
        private const val KEY_AUTH_TOKENS = "authorized_tokens"
        private const val KEY_SAVED_TVS = "saved_tvs"
        private const val KEY_SNIPPETS = "text_snippets"
        private const val KEY_RECENT_TEXTS = "recent_texts"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val KEY_DISMISSED_UPDATE_TAG = "dismissed_update_tag"
        private const val KEY_STREAM_BUFFER_MODE = "stream_buffer_mode"
    }
}
