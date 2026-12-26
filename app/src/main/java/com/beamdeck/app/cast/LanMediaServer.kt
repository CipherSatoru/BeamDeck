package com.beamdeck.app.cast

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.beamdeck.app.net.BeamDeckPorts
import com.beamdeck.app.net.HttpRangeParser
import com.beamdeck.app.net.RangeParseResult
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

data class HostedMediaItem(
    val id: String,
    val uri: Uri,
    val title: String,
    val fileName: String,
    val mimeType: String,
    val knownSize: Long
)

/**
 * High-speed local LAN HTTP/1.1 streaming server designed for zero-lag 4K HDR movie playback.
 * - Full RFC 7233 64-bit Byte-Range seeking (handles 60 GB+ 4K MKV/MP4 files with O(1) FileChannel seeks)
 * - 1 MB TCP send buffer + TCP_NODELAY + 256 KB streaming chunks (zero transcoding, original quality)
 * - Synchronized lifecycle, bounded thread pool, header injection sanitization, and /speedtest endpoint
 */
class LanMediaServer(private val context: Context) {

    private val sessionToken: String = generateToken()
    private val hostedItems = ConcurrentHashMap<String, HostedMediaItem>()

    @Volatile
    private var pool: ExecutorService? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    @Volatile
    var listeningPort: Int = BeamDeckPorts.HTTP_MEDIA_DEFAULT
        private set

    @Synchronized
    fun start(): Int {
        if (running && serverSocket != null) return listeningPort
        val ss = ServerSocket().apply {
            reuseAddress = true
            try {
                bind(InetSocketAddress("0.0.0.0", BeamDeckPorts.HTTP_MEDIA_DEFAULT))
            } catch (_: IOException) {
                bind(InetSocketAddress("0.0.0.0", 0))
            }
        }
        val executor = Executors.newFixedThreadPool(12)
        serverSocket = ss
        pool = executor
        listeningPort = ss.localPort
        running = true

        Thread({
            while (running) {
                try {
                    val client = ss.accept()
                    runCatching {
                        executor.execute { handleClient(client) }
                    }.onFailure {
                        runCatching { client.close() }
                    }
                } catch (_: IOException) {
                    if (!running) break
                }
            }
        }, "BeamDeck-LanMediaServer").start()

        return listeningPort
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { pool?.shutdownNow() }
        pool = null
        hostedItems.clear()
    }

    fun registerMedia(
        uri: Uri,
        title: String,
        fileName: String,
        mimeType: String,
        knownSize: Long = -1L
    ): HostedMediaItem {
        val id = generateToken(10)
        val safeMime = mimeType
            .replace("\r", "")
            .replace("\n", "")
            .trim()
            .ifBlank { "application/octet-stream" }
        val item = HostedMediaItem(
            id = id,
            uri = uri,
            title = title,
            fileName = fileName,
            mimeType = safeMime,
            knownSize = knownSize
        )
        hostedItems[id] = item
        if (hostedItems.size > 64) {
            val oldest = hostedItems.keys.firstOrNull { it != id }
            if (oldest != null) hostedItems.remove(oldest)
        }
        return item
    }

    fun buildMediaUrl(localIp: String, itemId: String): String =
        "http://$localIp:$listeningPort/media/$sessionToken/$itemId"

    fun buildMirrorUrl(localIp: String): String =
        "http://$localIp:$listeningPort/mirror/$sessionToken"

    fun buildSpeedTestUrl(localIp: String): String =
        "http://$localIp:$listeningPort/speedtest/$sessionToken"

    fun buildDriveProxyUrl(localIp: String, fileId: String): String =
        "http://$localIp:$listeningPort/drive/$sessionToken/$fileId"

    private fun handleClient(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 20_000
            runCatching { socket.sendBufferSize = 1024 * 1024 }

            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore('?')

            val headers = HashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val out = BufferedOutputStream(socket.getOutputStream(), 65536)

            if (method != "GET" && method != "HEAD") {
                writeSimpleResponse(out, 405, "Method Not Allowed")
                return
            }

            if (rawPath == "/speedtest/$sessionToken") {
                serveSpeedTest(out, method == "HEAD")
                return
            }

            if (rawPath == "/mirror/$sessionToken") {
                serveMirrorStream(out, method == "HEAD")
                return
            }

            val drivePrefix = "/drive/$sessionToken/"
            if (rawPath.startsWith(drivePrefix)) {
                val fileId = rawPath.removePrefix(drivePrefix)
                if (!DriveOAuthManager.isValidDriveFileId(fileId)) {
                    writeSimpleResponse(out, 400, "Bad Request")
                    return
                }
                servePrivateDriveProxy(fileId, headers["range"], method == "HEAD", out)
                return
            }

            val prefix = "/media/$sessionToken/"
            if (!rawPath.startsWith(prefix)) {
                writeSimpleResponse(out, 403, "Forbidden")
                return
            }
            val itemId = rawPath.removePrefix(prefix)
            val item = hostedItems[itemId]
            if (item == null) {
                writeSimpleResponse(out, 404, "Not Found")
                return
            }

            serveMediaItem(item, headers["range"], method == "HEAD", out)
        } catch (_: IOException) {
            // Normal client seek abort / Broken pipe / disconnect
        } catch (_: Throwable) {
            // Defensive guard
        } finally {
            runCatching { socket.close() }
        }
    }

    /**
     * Streams live Screen Mirroring video + internal phone audio:
     * - [int > 0][len bytes JPEG]: video frame
     * - [int < 0][-len bytes PCM 24kHz 16-bit mono]: live audio chunk
     * - [int == 0]: static screen keepalive
     */
    private fun serveMirrorStream(out: OutputStream, headOnly: Boolean) {
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.flush()
        if (headOnly) return

        // Wait briefly for PhoneScreenMirrorService startup (avoids connect race right after MIRROR_START)
        val waitDeadline = System.currentTimeMillis() + 3_500L
        while (running && !ScreenMirrorBus.isActive && System.currentTimeMillis() < waitDeadline) {
            runCatching { Thread.sleep(40) }
        }
        if (!ScreenMirrorBus.isActive) return

        val lenBuf = ByteArray(4)
        fun writePacket(signedLen: Int, payload: ByteArray?) {
            lenBuf[0] = ((signedLen ushr 24) and 0xFF).toByte()
            lenBuf[1] = ((signedLen ushr 16) and 0xFF).toByte()
            lenBuf[2] = ((signedLen ushr 8) and 0xFF).toByte()
            lenBuf[3] = (signedLen and 0xFF).toByte()
            out.write(lenBuf)
            if (payload != null && payload.isNotEmpty()) {
                out.write(payload)
            }
        }

        var lastSeq = 0L
        ScreenMirrorBus.getLatestFrame()?.let { initial ->
            writePacket(initial.jpegBytes.size, initial.jpegBytes)
            out.flush()
            lastSeq = initial.seq
        }

        val audioBatch = ArrayList<ByteArray>(8)
        while (running && ScreenMirrorBus.isActive) {
            audioBatch.clear()
            val next = ScreenMirrorBus.waitForMedia(lastSeq, 900L, audioBatch)
            if (!running || !ScreenMirrorBus.isActive) break
            var wroteAnything = false
            for (pcm in audioBatch) {
                if (pcm.isNotEmpty()) {
                    writePacket(-pcm.size, pcm)
                    wroteAnything = true
                }
            }
            if (next != null) {
                writePacket(next.jpegBytes.size, next.jpegBytes)
                lastSeq = next.seq
                wroteAnything = true
            }
            if (!wroteAnything) {
                writePacket(0, null)
            }
            out.flush()
        }
    }

    private fun serveSpeedTest(out: OutputStream, headOnly: Boolean) {
        val totalBytes = 8L * 1024L * 1024L
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/octet-stream\r\n")
            append("Content-Length: $totalBytes\r\n")
            append("Accept-Ranges: none\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.flush()
        if (headOnly) return

        val chunk = ByteArray(256 * 1024)
        var remaining = totalBytes
        while (remaining > 0L) {
            val toWrite = minOf(chunk.size.toLong(), remaining).toInt()
            out.write(chunk, 0, toWrite)
            remaining -= toWrite
        }
        out.flush()
    }

    /**
     * Authenticated LAN -> Google Drive API v3 Range proxy for private (unshared) Drive videos.
     * - OAuth tokens stay strictly on the Phone (never transmitted to TV)
     * - Supports full HTTP 206 Partial Content Range seeking & auto-refreshes expired tokens on HTTP 401
     */
    private fun servePrivateDriveProxy(
        fileId: String,
        rangeHeader: String?,
        headOnly: Boolean,
        out: OutputStream
    ) {
        var token = DriveOAuthManager.getValidAccessToken(context, forceRefresh = false)
        if (token.isNullOrBlank()) {
            writeSimpleResponse(out, 401, "Google Drive Not Connected")
            return
        }

        val upstreamUrl = "https://www.googleapis.com/drive/v3/files/$fileId?alt=media&supportsAllDrives=true"
        var conn: java.net.HttpURLConnection? = null
        try {
            repeat(2) { attempt ->
                conn?.disconnect()
                conn = (java.net.URL(upstreamUrl).openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = if (headOnly) "HEAD" else "GET"
                    instanceFollowRedirects = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setRequestProperty("Authorization", "Bearer $token")
                    if (!rangeHeader.isNullOrBlank()) {
                        setRequestProperty("Range", rangeHeader)
                    }
                }
                val code = conn!!.responseCode
                if (code == 401 && attempt == 0) {
                    val refreshed = DriveOAuthManager.getValidAccessToken(context, forceRefresh = true)
                    if (!refreshed.isNullOrBlank()) {
                        token = refreshed
                        return@repeat
                    }
                }
                val statusText = when (code) {
                    200 -> "OK"
                    206 -> "Partial Content"
                    416 -> "Range Not Satisfiable"
                    401 -> "Unauthorized"
                    403 -> "Forbidden"
                    404 -> "Not Found"
                    else -> "Upstream Error"
                }
                if (code != 200 && code != 206) {
                    writeSimpleResponse(out, code, statusText)
                    return
                }

                val cType = conn!!.contentType?.substringBefore(';')?.replace("\r", "")?.replace("\n", "")?.trim()?.ifBlank { "video/mp4" } ?: "video/mp4"
                val cLen = conn!!.getHeaderField("Content-Length")?.replace("\r", "")?.replace("\n", "")?.trim()
                val cRange = conn!!.getHeaderField("Content-Range")?.replace("\r", "")?.replace("\n", "")?.trim()
                val header = buildString {
                    append("HTTP/1.1 $code $statusText\r\n")
                    append("Content-Type: $cType\r\n")
                    if (!cLen.isNullOrBlank()) append("Content-Length: $cLen\r\n")
                    if (!cRange.isNullOrBlank()) append("Content-Range: $cRange\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(header.toByteArray(Charsets.ISO_8859_1))
                out.flush()
                if (!headOnly) {
                    BufferedInputStream(conn!!.inputStream, 128 * 1024).use { bis ->
                        val buf = ByteArray(128 * 1024)
                        while (running) {
                            val read = bis.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                        }
                        out.flush()
                    }
                }
                return
            }
        } catch (_: IOException) {
            // Normal client seek abort / disconnect
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun serveMediaItem(
        item: HostedMediaItem,
        rangeHeader: String?,
        headOnly: Boolean,
        out: OutputStream
    ) {
        val afd = try {
            context.contentResolver.openAssetFileDescriptor(item.uri, "r")
        } catch (_: Throwable) {
            null
        }

        if (afd != null) {
            afd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { fis ->
                    val baseOffset = descriptor.startOffset.coerceAtLeast(0L)
                    val statSize = runCatching { descriptor.parcelFileDescriptor?.statSize ?: -1L }.getOrDefault(-1L)
                    val totalLength = resolveTotalLength(descriptor.length, statSize, baseOffset, fis, item)

                    if (totalLength <= 0L) {
                        val header = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: ${item.mimeType}\r\n")
                            append("Accept-Ranges: none\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        out.write(header.toByteArray(Charsets.ISO_8859_1))
                        out.flush()
                        if (!headOnly) {
                            streamBytes(fis, Long.MAX_VALUE, out)
                        }
                        return
                    }

                    when (val range = HttpRangeParser.parse(rangeHeader, totalLength)) {
                        RangeParseResult.Unsatisfiable -> {
                            val header = buildString {
                                append("HTTP/1.1 416 Range Not Satisfiable\r\n")
                                append("Content-Range: bytes */$totalLength\r\n")
                                append("Content-Length: 0\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(header.toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                        }

                        RangeParseResult.FullFile -> {
                            val header = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Type: ${item.mimeType}\r\n")
                                append("Content-Length: $totalLength\r\n")
                                append("Accept-Ranges: bytes\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(header.toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                            if (!headOnly) {
                                seekStream(fis, baseOffset)
                                streamBytes(fis, totalLength, out)
                            }
                        }

                        is RangeParseResult.Partial -> {
                            val contentLength = (range.end - range.start) + 1L
                            val header = buildString {
                                append("HTTP/1.1 206 Partial Content\r\n")
                                append("Content-Type: ${item.mimeType}\r\n")
                                append("Content-Length: $contentLength\r\n")
                                append("Content-Range: bytes ${range.start}-${range.end}/$totalLength\r\n")
                                append("Accept-Ranges: bytes\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(header.toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                            if (!headOnly) {
                                seekStream(fis, baseOffset + range.start)
                                streamBytes(fis, contentLength, out)
                            }
                        }
                    }
                }
            }
            return
        }

        val input = try {
            context.contentResolver.openInputStream(item.uri)
        } catch (_: Throwable) {
            null
        }
        if (input == null) {
            writeSimpleResponse(out, 404, "Media Unavailable")
            return
        }
        BufferedInputStream(input, 256 * 1024).use { bis ->
            val totalLength = queryContentSize(item.uri).takeIf { it > 0L } ?: item.knownSize
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: ${item.mimeType}\r\n")
                if (totalLength > 0L) append("Content-Length: $totalLength\r\n")
                append("Accept-Ranges: none\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(header.toByteArray(Charsets.ISO_8859_1))
            out.flush()
            if (!headOnly) {
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val read = bis.read(buf)
                    if (read <= 0) break
                    out.write(buf, 0, read)
                }
                out.flush()
            }
        }
    }

    private fun resolveTotalLength(
        afdLen: Long,
        statSize: Long,
        baseOffset: Long,
        fis: FileInputStream,
        item: HostedMediaItem
    ): Long {
        if (afdLen > 0L) return afdLen
        if (statSize > 0L) return statSize
        val chanSize = runCatching { (fis.channel.size() - baseOffset).coerceAtLeast(-1L) }.getOrDefault(-1L)
        if (chanSize > 0L) return chanSize
        val queried = queryContentSize(item.uri)
        if (queried > 0L) return queried
        return item.knownSize
    }

    private fun queryContentSize(uri: Uri): Long {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && c.moveToFirst() && !c.isNull(idx)) c.getLong(idx) else -1L
            } ?: -1L
        } catch (_: Throwable) {
            -1L
        }
    }

    private fun seekStream(fis: FileInputStream, targetOffset: Long) {
        if (targetOffset <= 0L) return
        val sought = runCatching {
            fis.channel.position(targetOffset)
            true
        }.getOrDefault(false)
        if (sought) return

        var remaining = targetOffset
        val discard = ByteArray(65536)
        while (remaining > 0L) {
            val skipped = fis.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = fis.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (read <= 0) break
                remaining -= read
            }
        }
    }

    private fun streamBytes(fis: FileInputStream, bytesToCopy: Long, out: OutputStream) {
        val buf = ByteArray(256 * 1024)
        var remaining = bytesToCopy
        while (remaining > 0L) {
            val maxRead = minOf(buf.size.toLong(), remaining).toInt()
            val read = fis.read(buf, 0, maxRead)
            if (read <= 0) break
            out.write(buf, 0, read)
            remaining -= read
        }
        out.flush()
    }

    private fun writeSimpleResponse(out: OutputStream, code: Int, reason: String) {
        val resp = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(resp.toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun generateToken(len: Int = 18): String {
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val rng = SecureRandom()
        return buildString(len) {
            repeat(len) { append(chars[rng.nextInt(chars.length)]) }
        }
    }
}
