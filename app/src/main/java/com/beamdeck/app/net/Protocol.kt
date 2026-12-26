package com.beamdeck.app.net

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

object BeamDeckPorts {
    const val UDP_DISCOVERY = 48721
    const val TCP_CONTROL_DEFAULT = 48722
    const val HTTP_MEDIA_DEFAULT = 48723
    const val DISCOVER_MAGIC = "BEAMDECK_DISCOVER_V1"
}

enum class TextSendMode {
    TYPE_ONLY,
    TYPE_AND_ENTER,
    CLIPBOARD_ONLY
}

enum class CastMediaType {
    VIDEO, PHOTO, AUDIO, APK_FILE
}

enum class UrlOpenMode {
    BROWSER, VIDEO_PLAYER, CLIPBOARD
}

data class DiscoveredTv(
    val ip: String,
    val port: Int,
    val name: String,
    val isVitronTv: Boolean,
    val model: String,
    val androidVersion: String,
    val lastSeenMs: Long = System.currentTimeMillis()
)

data class TvStatusSnapshot(
    val tvName: String = "",
    val isVitronTv: Boolean = false,
    val imeEnabled: Boolean = false,
    val imeSelected: Boolean = false,
    val accessibilityReady: Boolean = false,
    val overlayReady: Boolean = false,
    val keepAwake: Boolean = false,
    val nightDimmerLevel: Float = 0f,
    val sleepTimerMinutesRemaining: Int = 0
) {
    val directTypingReady: Boolean
        get() = imeSelected || accessibilityReady
}

data class CastPlaybackState(
    val active: Boolean = false,
    val playing: Boolean = false,
    val title: String = "",
    val mediaType: CastMediaType = CastMediaType.VIDEO,
    val positionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val videoCodec: String = "",
    val bitrateKbps: Int = 0,
    val queueSize: Int = 0,
    val queueIndex: Int = 0,
    val slideshowActive: Boolean = false,
    val selectedQuality: String = "Auto",
    val availableQualities: List<String> = emptyList(),
    val isNetworkStream: Boolean = false,
    val bufferMode: String = "STANDARD",
    val errorMessage: String? = null
) {
    val qualityBadgePlain: String
        get() {
            val source = if (isNetworkStream) "Stream" else "Direct Wi-Fi"
            return when {
                height >= 2000 || width >= 3800 -> "4K · $source"
                height >= 1000 -> "1080p · $source"
                height >= 700 -> "720p · $source"
                height >= 450 -> "480p · $source"
                height >= 300 -> "360p · $source"
                mediaType == CastMediaType.PHOTO -> "Original Photo"
                mediaType == CastMediaType.AUDIO -> "Original Audio"
                else -> source
            }
        }
}

data class TvAppInfo(
    val packageName: String,
    val label: String,
    val isLeanbackTvApp: Boolean
)

/**
 * Pure RFC 7233 HTTP Byte-Range parser (64-bit Long safe for 60 GB+ 4K files).
 */
sealed class RangeParseResult {
    data object FullFile : RangeParseResult()
    data class Partial(val start: Long, val end: Long) : RangeParseResult()
    data object Unsatisfiable : RangeParseResult()
}

object HttpRangeParser {
    fun parse(rangeHeader: String?, totalLength: Long): RangeParseResult {
        if (rangeHeader.isNullOrBlank() || totalLength <= 0L) {
            return RangeParseResult.FullFile
        }
        val trimmed = rangeHeader.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) {
            return RangeParseResult.FullFile
        }
        val specList = trimmed.substring(6).trim()
        // Multi-range requests (e.g. "0-10, 20-30"): serve first valid range safely without crashing
        val firstRange = specList.substringBefore(',').trim()
        val dashIdx = firstRange.indexOf('-')
        if (dashIdx < 0) return RangeParseResult.FullFile

        val startPart = firstRange.substring(0, dashIdx).trim()
        val endPart = firstRange.substring(dashIdx + 1).trim()

        return try {
            if (startPart.isEmpty()) {
                // Suffix range: bytes=-500 (last 500 bytes)
                val suffix = endPart.toLong()
                if (suffix <= 0L) return RangeParseResult.Unsatisfiable
                val start = (totalLength - suffix).coerceAtLeast(0L)
                RangeParseResult.Partial(start, totalLength - 1L)
            } else {
                val start = startPart.toLong()
                if (start < 0L || start >= totalLength) {
                    return RangeParseResult.Unsatisfiable
                }
                val end = if (endPart.isEmpty()) {
                    totalLength - 1L
                } else {
                    val parsedEnd = endPart.toLong()
                    if (parsedEnd < start) return RangeParseResult.Unsatisfiable
                    // Clamp END >= TOTAL to TOTAL - 1 per RFC 7233
                    parsedEnd.coerceAtMost(totalLength - 1L)
                }
                RangeParseResult.Partial(start, end)
            }
        } catch (_: NumberFormatException) {
            RangeParseResult.FullFile
        }
    }
}

object UrlSafety {
    /**
     * Strictly validates that URLs opened on TV use http or https schemes only
     * (rejecting file://, content://, intent://, javascript:).
     */
    fun isSafeWebUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
        } catch (_: Throwable) {
            false
        }
    }

    fun normalizeWebUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val candidate = if (!trimmed.contains("://")) "https://$trimmed" else trimmed
        return if (isSafeWebUrl(candidate)) candidate else null
    }

    fun isLikelyDirectVideoUrl(url: String): Boolean {
        val lower = url.lowercase().substringBefore('?')
        return lower.endsWith(".mp4") || lower.endsWith(".mkv") ||
            lower.endsWith(".m3u8") || lower.endsWith(".webm") ||
            lower.endsWith(".mov") || lower.endsWith(".ts") ||
            lower.endsWith(".mpd")
    }

    fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._\\- ]"), "_")
            .trim()
            .trimStart('.')
        return if (base.isEmpty()) "beamdeck_file_${System.currentTimeMillis()}" else base.take(120)
    }
}

data class QrPairingPayload(
    val ip: String,
    val port: Int,
    val pin: String,
    val name: String
)

object PairingQrCodec {
    fun encode(ip: String, port: Int, pin: String, name: String): String {
        val safeName = java.net.URLEncoder.encode(name, "UTF-8")
        return "beamdeck://pair?ip=$ip&port=$port&code=$pin&name=$safeName"
    }

    fun decode(raw: String): QrPairingPayload? {
        if (!raw.startsWith("beamdeck://pair", ignoreCase = true)) return null
        return try {
            val uri = URI(raw)
            val params = uri.rawQuery.orEmpty().split('&').mapNotNull { kv ->
                val idx = kv.indexOf('=')
                if (idx <= 0) null
                else kv.substring(0, idx) to java.net.URLDecoder.decode(kv.substring(idx + 1), "UTF-8")
            }.toMap()
            val ip = params["ip"]?.takeIf { it.isNotBlank() } ?: return null
            val port = params["port"]?.toIntOrNull() ?: BeamDeckPorts.TCP_CONTROL_DEFAULT
            val pin = params["code"]?.takeIf { it.length == 4 } ?: return null
            val name = params["name"]?.takeIf { it.isNotBlank() } ?: "Smart TV"
            QrPairingPayload(ip = ip, port = port, pin = pin, name = name)
        } catch (_: Throwable) {
            null
        }
    }
}

/**
 * Tracks failed PIN attempts per remote IP to prevent LAN brute-forcing.
 */
class PinRateLimiter(
    private val maxFailures: Int = 5,
    private val lockoutMs: Long = 30_000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private data class Record(var failures: Int = 0, var lockedUntilMs: Long = 0L)
    private val records = HashMap<String, Record>()

    @Synchronized
    fun remainingLockoutSeconds(ip: String): Int {
        val rec = records[ip] ?: return 0
        val now = clock()
        return if (rec.lockedUntilMs > now) {
            ((rec.lockedUntilMs - now + 999L) / 1000L).toInt()
        } else {
            if (rec.lockedUntilMs > 0L) {
                rec.failures = 0
                rec.lockedUntilMs = 0L
            }
            0
        }
    }

    @Synchronized
    fun recordFailure(ip: String): Int {
        val rec = records.getOrPut(ip) { Record() }
        rec.failures += 1
        if (rec.failures >= maxFailures) {
            rec.lockedUntilMs = clock() + lockoutMs
            return ((lockoutMs + 999L) / 1000L).toInt()
        }
        return 0
    }

    @Synchronized
    fun recordSuccess(ip: String) {
        records.remove(ip)
    }
}

object ProtocolJson {
    fun buildDiscoverReply(
        name: String,
        ip: String,
        port: Int,
        isVitronTv: Boolean,
        model: String,
        androidVersion: String
    ): String = JSONObject().apply {
        put("type", "DISCOVER_REPLY")
        put("name", name)
        put("ip", ip)
        put("port", port)
        put("isVitronTv", isVitronTv)
        put("model", model)
        put("androidVersion", androidVersion)
    }.toString()

    fun parseDiscoverReply(raw: String, fallbackIp: String): DiscoveredTv? = runCatching {
        val obj = JSONObject(raw)
        if (obj.optString("type") != "DISCOVER_REPLY") return null
        val ip = obj.optString("ip").takeIf { it.isNotBlank() && it != "0.0.0.0" } ?: fallbackIp
        DiscoveredTv(
            ip = ip,
            port = obj.optInt("port", BeamDeckPorts.TCP_CONTROL_DEFAULT),
            name = obj.optString("name", "Smart TV"),
            isVitronTv = obj.optBoolean("isVitronTv", false),
            model = obj.optString("model", ""),
            androidVersion = obj.optString("androidVersion", "")
        )
    }.getOrNull()

    fun encodeStatus(s: TvStatusSnapshot): JSONObject = JSONObject().apply {
        put("tvName", s.tvName)
        put("isVitronTv", s.isVitronTv)
        put("imeEnabled", s.imeEnabled)
        put("imeSelected", s.imeSelected)
        put("accessibilityReady", s.accessibilityReady)
        put("overlayReady", s.overlayReady)
        put("keepAwake", s.keepAwake)
        put("nightDimmerLevel", s.nightDimmerLevel.toDouble())
        put("sleepTimerMinutesRemaining", s.sleepTimerMinutesRemaining)
    }

    fun decodeStatus(obj: JSONObject): TvStatusSnapshot = TvStatusSnapshot(
        tvName = obj.optString("tvName", "Smart TV"),
        isVitronTv = obj.optBoolean("isVitronTv", false),
        imeEnabled = obj.optBoolean("imeEnabled", false),
        imeSelected = obj.optBoolean("imeSelected", false),
        accessibilityReady = obj.optBoolean("accessibilityReady", false),
        overlayReady = obj.optBoolean("overlayReady", false),
        keepAwake = obj.optBoolean("keepAwake", false),
        nightDimmerLevel = obj.optDouble("nightDimmerLevel", 0.0).toFloat(),
        sleepTimerMinutesRemaining = obj.optInt("sleepTimerMinutesRemaining", 0)
    )

    fun encodeCastState(c: CastPlaybackState): JSONObject = JSONObject().apply {
        put("active", c.active)
        put("playing", c.playing)
        put("title", c.title)
        put("mediaType", c.mediaType.name)
        put("positionMs", c.positionMs)
        put("bufferedPositionMs", c.bufferedPositionMs)
        put("durationMs", c.durationMs)
        put("width", c.width)
        put("height", c.height)
        put("videoCodec", c.videoCodec)
        put("bitrateKbps", c.bitrateKbps)
        put("queueSize", c.queueSize)
        put("queueIndex", c.queueIndex)
        put("slideshowActive", c.slideshowActive)
        put("selectedQuality", c.selectedQuality)
        put("availableQualities", JSONArray().apply { c.availableQualities.forEach { put(it) } })
        put("isNetworkStream", c.isNetworkStream)
        put("bufferMode", c.bufferMode)
        if (c.errorMessage != null) put("errorMessage", c.errorMessage)
    }

    fun decodeCastState(obj: JSONObject): CastPlaybackState {
        val qArr = obj.optJSONArray("availableQualities")
        val qualities = if (qArr != null) {
            (0 until qArr.length()).mapNotNull { i -> qArr.optString(i).takeIf { it.isNotBlank() } }
        } else emptyList()
        return CastPlaybackState(
            active = obj.optBoolean("active", false),
            playing = obj.optBoolean("playing", false),
            title = obj.optString("title", ""),
            mediaType = runCatching { CastMediaType.valueOf(obj.optString("mediaType", "VIDEO")) }
                .getOrDefault(CastMediaType.VIDEO),
            positionMs = obj.optLong("positionMs", 0L),
            bufferedPositionMs = obj.optLong("bufferedPositionMs", 0L),
            durationMs = obj.optLong("durationMs", 0L),
            width = obj.optInt("width", 0),
            height = obj.optInt("height", 0),
            videoCodec = obj.optString("videoCodec", ""),
            bitrateKbps = obj.optInt("bitrateKbps", 0),
            queueSize = obj.optInt("queueSize", 0),
            queueIndex = obj.optInt("queueIndex", 0),
            slideshowActive = obj.optBoolean("slideshowActive", false),
            selectedQuality = obj.optString("selectedQuality", "Auto").ifBlank { "Auto" },
            availableQualities = qualities,
            isNetworkStream = obj.optBoolean("isNetworkStream", false),
            bufferMode = obj.optString("bufferMode", "STANDARD").ifBlank { "STANDARD" },
            errorMessage = obj.optString("errorMessage").takeIf { it.isNotEmpty() }
        )
    }

    fun encodeAppsList(apps: List<TvAppInfo>): JSONArray {
        val arr = JSONArray()
        apps.forEach {
            arr.put(JSONObject().apply {
                put("pkg", it.packageName)
                put("label", it.label)
                put("tv", it.isLeanbackTvApp)
            })
        }
        return arr
    }

    fun decodeAppsList(arr: JSONArray): List<TvAppInfo> = (0 until arr.length()).mapNotNull { i ->
        runCatching {
            val o = arr.getJSONObject(i)
            TvAppInfo(
                packageName = o.getString("pkg"),
                label = o.getString("label"),
                isLeanbackTvApp = o.optBoolean("tv", false)
            )
        }.getOrNull()
    }
}
