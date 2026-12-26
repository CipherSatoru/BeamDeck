package com.beamdeck.app.cast

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

data class DriveStreamVariant(
    val id: String,
    val label: String,
    val height: Int,
    val url: String
)

data class GoogleDriveResolvedMedia(
    val streamUrl: String,
    val title: String?,
    val mimeType: String?,
    val headers: Map<String, String>,
    val variants: List<DriveStreamVariant> = emptyList()
)

sealed class GoogleDriveResolveResult {
    data class Success(val media: GoogleDriveResolvedMedia) : GoogleDriveResolveResult()
    data class Failure(val userMessage: String) : GoogleDriveResolveResult()
}

/**
 * Resolves public / "Anyone with the link" Google Drive URLs into:
 * 1. Direct Original-quality video URL (1080p/4K MP4/MKV/WEBM) — handling >100 MB virus-scan confirm forms.
 * 2. Smooth lower-bitrate processed MP4 variants (1080p, 720p, 480p, 360p) when Google Drive has
 *    transcoded the video, so Auto / manual quality selection eliminates buffering on slower internet!
 */
object GoogleDriveResolver {

    const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 11; SmartTV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    private val FILE_D_REGEX = Regex("""drive\.google\.com/(?:u/\d+/)?file/d/([a-zA-Z0-9_-]{10,})""", RegexOption.IGNORE_CASE)
    private val ID_QUERY_REGEX = Regex("""[?&]id=([a-zA-Z0-9_-]{10,})""")
    private val FORM_ACTION_REGEX = Regex("""<form[^>]*id=["']download-form["'][^>]*action=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val FORM_ACTION_ALT_REGEX = Regex("""<form[^>]*action=["'](https://drive\.usercontent\.google\.com/download[^"']*)["']""", RegexOption.IGNORE_CASE)
    private val INPUT_TAG_REGEX = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ATTR_TYPE_HIDDEN_REGEX = Regex("""\btype\s*=\s*["']hidden["']""", RegexOption.IGNORE_CASE)
    private val ATTR_NAME_REGEX = Regex("""\bname\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ATTR_VALUE_REGEX = Regex("""\bvalue\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val FILENAME_STAR_REGEX = Regex("""filename\*=UTF-8''([^;\r\n]+)""", RegexOption.IGNORE_CASE)
    private val FILENAME_QUOTED_REGEX = Regex("""filename="([^"]+)"""", RegexOption.IGNORE_CASE)
    private val FILENAME_BARE_REGEX = Regex("""filename=([^;\r\n]+)""", RegexOption.IGNORE_CASE)
    private val HTML_TITLE_REGEX = Regex("""<title>([^<]+)</title>""", RegexOption.IGNORE_CASE)
    private val HTML_FILE_LINK_REGEX = Regex("""<span class=["']uc-name-size["'][^>]*><a[^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
    private val EMBED_FMT_MAP_REGEX = Regex("""["']fmt_stream_map["']\s*[,:]\s*["']([^"']+)["']""")
    private val EMBED_URL_ENC_FMT_REGEX = Regex("""["']url_encoded_fmt_stream_map["']\s*[,:]\s*["']([^"']+)["']""")

    fun extractFileId(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase()
        if (!lower.contains("drive.google.com") && !lower.contains("drive.usercontent.google.com")) {
            return null
        }
        FILE_D_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        ID_QUERY_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    fun isGoogleDriveUrl(rawUrl: String): Boolean = extractFileId(rawUrl) != null

    /**
     * Parses Google Drive's fmt_stream_map ("18|https://...,22|https://...,37|https://...")
     * or url_encoded_fmt_stream_map into ordered quality variants (1080p, 720p, 480p, 360p).
     */
    internal fun parseFmtStreamMap(rawMap: String): List<DriveStreamVariant> {
        if (rawMap.isBlank()) return emptyList()
        val unescaped = rawMap
            .replace("\\\\u003d", "=")
            .replace("\\\\u0026", "&")
            .replace("\\\\u0025", "%")
            .replace("\\u003d", "=")
            .replace("\\u0026", "&")
            .replace("\\u0025", "%")
            .replace("\\/", "/")
            .replace("&amp;", "&")
        val seen = LinkedHashSet<String>()
        val result = ArrayList<DriveStreamVariant>()

        fun addItag(itag: String, rawUrl: String) {
            val url = rawUrl.trim()
            if (!url.startsWith("http://") && !url.startsWith("https://")) return
            val (label, height) = when (itag.trim()) {
                "38" -> "1440p" to 1440
                "37" -> "1080p" to 1080
                "22" -> "720p" to 720
                "59" -> "480p" to 480
                "18" -> "360p" to 360
                else -> return
            }
            if (seen.add(label)) {
                result.add(DriveStreamVariant(id = label, label = label, height = height, url = url))
            }
        }

        for (entry in unescaped.split(',')) {
            val sep = entry.indexOf('|')
            if (sep > 0) {
                addItag(entry.substring(0, sep), entry.substring(sep + 1))
            } else if (entry.contains("url=") && entry.contains("itag=")) {
                val kv = entry.split('&').associate { pair ->
                    val eq = pair.indexOf('=')
                    if (eq > 0) pair.substring(0, eq) to runCatching {
                        URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    }.getOrDefault("") else pair to ""
                }
                val itag = kv["itag"].orEmpty()
                val url = kv["url"].orEmpty()
                if (itag.isNotEmpty() && url.isNotEmpty()) addItag(itag, url)
            }
        }
        return result.sortedByDescending { it.height }
    }

    /**
     * Pure HTML parser helper (unit-tested) that extracts confirmed direct download URL
     * and optional filename from Google Drive's >100MB virus-scan warning page.
     */
    internal fun parseConfirmForm(html: String, fileId: String): Pair<String?, String?> {
        val filename = HTML_FILE_LINK_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            ?: HTML_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?.replace(" - Google Drive", "", ignoreCase = true)
                ?.replace("Google Drive - Virus scan warning", "", ignoreCase = true)
                ?.trim()
                ?.takeIf { it.isNotBlank() && !it.equals("Google Drive", ignoreCase = true) }

        val action = (FORM_ACTION_REGEX.find(html) ?: FORM_ACTION_ALT_REGEX.find(html))
            ?.groupValues?.getOrNull(1)
            ?.replace("&amp;", "&")
            ?: "https://drive.usercontent.google.com/download"

        val params = LinkedHashMap<String, String>()
        for (tag in INPUT_TAG_REGEX.findAll(html)) {
            val rawTag = tag.value
            if (!ATTR_TYPE_HIDDEN_REGEX.containsMatchIn(rawTag)) continue
            val name = ATTR_NAME_REGEX.find(rawTag)?.groupValues?.getOrNull(1) ?: continue
            val value = ATTR_VALUE_REGEX.find(rawTag)?.groupValues?.getOrNull(1) ?: ""
            params[name] = value.replace("&amp;", "&")
        }

        if (params.isEmpty()) {
            val confirmMatch = Regex("""confirm=([0-9A-Za-z_-]+)""").find(html)
            val uuidMatch = Regex("""uuid=([0-9A-Za-z_-]+)""").find(html)
            if (confirmMatch == null && uuidMatch == null) return null to filename
            params["id"] = fileId
            params["export"] = "download"
            params["confirm"] = confirmMatch?.groupValues?.get(1) ?: "t"
            if (uuidMatch != null) params["uuid"] = uuidMatch.groupValues[1]
        } else {
            params.putIfAbsent("id", fileId)
            params.putIfAbsent("export", "download")
            params.putIfAbsent("confirm", "t")
        }

        val query = params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }
        val base = action.substringBefore('?')
        return "$base?$query" to filename
    }

    internal fun parseContentDispositionFilename(header: String?): String? {
        if (header.isNullOrBlank()) return null
        FILENAME_STAR_REGEX.find(header)?.groupValues?.getOrNull(1)?.let { encoded ->
            return runCatching { URLDecoder.decode(encoded.trim(), "UTF-8") }.getOrNull()?.takeIf { it.isNotBlank() }
        }
        FILENAME_QUOTED_REGEX.find(header)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        FILENAME_BARE_REGEX.find(header)?.groupValues?.getOrNull(1)?.trim()?.trim('"')?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    /**
     * Resolves a Google Drive link on an I/O thread into direct Original URL + any transcoded
     * smooth MP4 quality variants (1080p / 720p / 480p / 360p) + required cookies/headers.
     */
    fun resolve(rawUrl: String): GoogleDriveResolveResult {
        val fileId = extractFileId(rawUrl)
            ?: return GoogleDriveResolveResult.Failure("Not a recognized Google Drive file link.")

        val cookieJar = LinkedHashMap<String, String>()

        // 1. Best-effort fast probe for Google Drive transcoded smooth MP4 streams (1080p/720p/480p/360p)
        val (transcodedVariants, infoTitle) = probeTranscodedVariants(fileId, cookieJar)

        // 2. Resolve guaranteed Original direct download stream (handles >100 MB virus scan confirm form)
        val candidates = listOf(
            "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t",
            "https://drive.google.com/uc?export=download&id=$fileId&confirm=t"
        )
        var originalUrl: String? = null
        var originalTitle: String? = null
        var originalMime: String? = null
        var lastError: String? = null

        for (candidate in candidates) {
            when (val probe = probeUrl(candidate, cookieJar)) {
                is ProbeOutcome.DirectMedia -> {
                    originalUrl = probe.finalUrl
                    originalTitle = probe.filename
                    originalMime = probe.mimeType
                    break
                }

                is ProbeOutcome.HtmlPage -> {
                    val lower = probe.html.lowercase()
                    if (lower.contains("accounts.google.com/v3/signin") ||
                        lower.contains("you need access") ||
                        lower.contains("request access") ||
                        probe.finalUrl.contains("accounts.google.com", ignoreCase = true)
                    ) {
                        return GoogleDriveResolveResult.Failure(
                            "This Google Drive file is private. In Google Drive, tap Share → General access → 'Anyone with the link', then play it again."
                        )
                    }
                    if (lower.contains("too many users have viewed or downloaded") ||
                        lower.contains("quota exceeded")
                    ) {
                        if (transcodedVariants.isNotEmpty()) {
                            // Even if Original download hit quota, transcoded playback stream may still play!
                            break
                        }
                        return GoogleDriveResolveResult.Failure(
                            "Google Drive temporarily rate-limited downloads for this file (quota exceeded). Try making a copy in your Drive or try again later."
                        )
                    }

                    val (confirmedUrl, htmlFilename) = parseConfirmForm(probe.html, fileId)
                    if (!confirmedUrl.isNullOrBlank()) {
                        val second = probeUrl(confirmedUrl, cookieJar)
                        if (second is ProbeOutcome.DirectMedia) {
                            originalUrl = second.finalUrl
                            originalTitle = second.filename ?: htmlFilename
                            originalMime = second.mimeType
                            break
                        }
                    }
                    lastError = "Google Drive returned a web page instead of a video stream. Make sure the link points to a video file shared as 'Anyone with the link'."
                }

                is ProbeOutcome.Error -> {
                    lastError = probe.reason
                }
            }
        }

        val allVariants = ArrayList<DriveStreamVariant>()
        if (!originalUrl.isNullOrBlank()) {
            allVariants.add(DriveStreamVariant(id = "Original", label = "Original", height = 2160, url = originalUrl))
        }
        allVariants.addAll(transcodedVariants)

        if (allVariants.isEmpty()) {
            return GoogleDriveResolveResult.Failure(
                lastError ?: "Couldn't open this Google Drive video. Check that sharing is set to 'Anyone with the link' and that your TV has internet."
            )
        }

        return GoogleDriveResolveResult.Success(
            GoogleDriveResolvedMedia(
                streamUrl = originalUrl ?: allVariants.first().url,
                title = originalTitle ?: infoTitle,
                mimeType = originalMime ?: "video/mp4",
                headers = buildHeaders(cookieJar),
                variants = allVariants
            )
        )
    }

    private data class SmallTextResponse(val code: Int, val finalUrl: String, val body: String)

    private fun probeTranscodedVariants(
        fileId: String,
        cookieJar: MutableMap<String, String>
    ): Pair<List<DriveStreamVariant>, String?> {
        // Attempt A: /file/d/<ID>/preview (compact player page — embeds fmt_stream_map & sets DRIVE_STREAM cookie!)
        for (pageUrl in listOf(
            "https://drive.google.com/file/d/$fileId/preview",
            "https://drive.google.com/file/d/$fileId/view"
        )) {
            val resp = runCatching {
                val maxChars = if (pageUrl.endsWith("/preview")) 262_144 else 425_984
                fetchSmallText(pageUrl, cookieJar, maxChars, 3_200)
            }.getOrNull() ?: continue
            // Early-exit on private / missing files so we don't waste 8s probing 3 more endpoints
            if (resp.code == 401 || resp.code == 403 || resp.code == 404 ||
                resp.finalUrl.contains("accounts.google.com", ignoreCase = true)
            ) {
                return emptyList<DriveStreamVariant>() to null
            }
            val html = resp.body
            if (html.isNotEmpty()) {
                val rawMap = EMBED_FMT_MAP_REGEX.find(html)?.groupValues?.getOrNull(1)
                    ?: EMBED_URL_ENC_FMT_REGEX.find(html)?.groupValues?.getOrNull(1)
                if (!rawMap.isNullOrBlank()) {
                    val parsed = parseFmtStreamMap(rawMap)
                    if (parsed.isNotEmpty()) {
                        val title = HTML_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
                            ?.replace(" - Google Drive", "", ignoreCase = true)
                            ?.trim()
                            ?.takeIf { it.isNotBlank() && !it.equals("Google Drive", ignoreCase = true) }
                        return parsed to title
                    }
                }
            }
        }

        // Attempt B: get_video_info endpoints (drive.google.com & docs.google.com)
        for (infoUrl in listOf(
            "https://drive.google.com/get_video_info?docid=$fileId",
            "https://docs.google.com/get_video_info?docid=$fileId"
        )) {
            val resp = runCatching {
                fetchSmallText(infoUrl, cookieJar, 98_304, 2_500)
            }.getOrNull() ?: continue
            val body = resp.body
            if (body.contains("fmt_stream_map=") || body.contains("url_encoded_fmt_stream_map=")) {
                val kv = body.split('&').associate { pair ->
                    val eq = pair.indexOf('=')
                    if (eq > 0) pair.substring(0, eq) to runCatching {
                        URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    }.getOrDefault("") else pair to ""
                }
                val title = kv["title"]?.takeIf { it.isNotBlank() }
                val map = kv["fmt_stream_map"].orEmpty().ifBlank { kv["url_encoded_fmt_stream_map"].orEmpty() }
                val parsed = parseFmtStreamMap(map)
                if (parsed.isNotEmpty()) return parsed to title
            }
        }
        return emptyList<DriveStreamVariant>() to null
    }

    private fun fetchSmallText(
        url: String,
        cookieJar: MutableMap<String, String>,
        maxChars: Int,
        timeoutMs: Int
    ): SmallTextResponse {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", BROWSER_UA)
                val cookieStr = formatCookies(cookieJar)
                if (cookieStr.isNotEmpty()) setRequestProperty("Cookie", cookieStr)
            }
            val code = conn.responseCode
            val finalUrl = conn.url?.toString().orEmpty()
            collectCookies(conn, cookieJar)
            if (code !in 200..299) return SmallTextResponse(code, finalUrl, "")
            val body = conn.inputStream.bufferedReader().use { r ->
                val buf = CharArray(maxChars)
                var total = 0
                while (total < buf.size) {
                    val n = r.read(buf, total, buf.size - total)
                    if (n <= 0) break
                    total += n
                }
                if (total > 0) String(buf, 0, total) else ""
            }
            SmallTextResponse(code, finalUrl, body)
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private sealed class ProbeOutcome {
        data class DirectMedia(val finalUrl: String, val filename: String?, val mimeType: String?) : ProbeOutcome()
        data class HtmlPage(val finalUrl: String, val html: String) : ProbeOutcome()
        data class Error(val reason: String) : ProbeOutcome()
    }

    private fun probeUrl(startUrl: String, cookieJar: MutableMap<String, String>): ProbeOutcome {
        var currentUrl = startUrl
        repeat(6) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = 10_000
                    readTimeout = 12_000
                    setRequestProperty("User-Agent", BROWSER_UA)
                    setRequestProperty("Range", "bytes=0-2047")
                    val cookieStr = formatCookies(cookieJar)
                    if (cookieStr.isNotEmpty()) {
                        setRequestProperty("Cookie", cookieStr)
                    }
                }

                val code = conn.responseCode
                collectCookies(conn, cookieJar)

                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location")
                    if (loc.isNullOrBlank()) return ProbeOutcome.Error("Redirect missing target.")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    conn.disconnect()
                    return@repeat
                }

                val contentType = conn.contentType.orEmpty().lowercase()
                val disposition = conn.getHeaderField("Content-Disposition")
                val filename = parseContentDispositionFilename(disposition)

                if (code == 403 || code == 401) {
                    return ProbeOutcome.Error(
                        "Access denied by Google Drive (HTTP $code). Set sharing to 'Anyone with the link'."
                    )
                }
                if (code == 404) {
                    return ProbeOutcome.Error("Google Drive file not found (HTTP 404). Check the link.")
                }

                if (code in 200..299 && !contentType.contains("text/html")) {
                    return ProbeOutcome.DirectMedia(
                        finalUrl = currentUrl,
                        filename = filename,
                        mimeType = contentType.substringBefore(';').ifBlank { "video/mp4" }
                    )
                }

                // Read up to 64 KB of HTML in a loop (prevents first-TCP-chunk truncation on >100 MB Drive warning pages!)
                val html = runCatching {
                    val stream = if (code in 200..399) conn.inputStream else conn.errorStream
                    stream?.bufferedReader()?.use { r ->
                        val buf = CharArray(65536)
                        var total = 0
                        while (total < buf.size) {
                            val n = r.read(buf, total, buf.size - total)
                            if (n <= 0) break
                            total += n
                        }
                        if (total > 0) String(buf, 0, total) else ""
                    }.orEmpty()
                }.getOrDefault("")

                return ProbeOutcome.HtmlPage(currentUrl, html)
            } catch (t: Throwable) {
                return ProbeOutcome.Error("Network error while contacting Google Drive: ${t.message ?: "connection failed"}")
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        return ProbeOutcome.Error("Too many redirects from Google Drive.")
    }

    private fun collectCookies(conn: HttpURLConnection, jar: MutableMap<String, String>) {
        val headerFields = conn.headerFields ?: return
        for ((key, values) in headerFields) {
            if (key != null && key.equals("Set-Cookie", ignoreCase = true) && values != null) {
                for (raw in values) {
                    val pair = raw.substringBefore(';').trim()
                    val eq = pair.indexOf('=')
                    if (eq > 0) {
                        val name = pair.substring(0, eq).trim()
                        val value = pair.substring(eq + 1).trim()
                        jar[name] = value
                    }
                }
            }
        }
    }

    private fun formatCookies(jar: Map<String, String>): String =
        jar.entries.joinToString("; ") { "${it.key}=${it.value}" }

    private fun buildHeaders(jar: Map<String, String>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = BROWSER_UA
        val cookieStr = formatCookies(jar)
        if (cookieStr.isNotEmpty()) {
            map["Cookie"] = cookieStr
        }
        return map
    }
}
