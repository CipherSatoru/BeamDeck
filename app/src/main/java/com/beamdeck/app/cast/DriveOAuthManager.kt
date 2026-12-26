package com.beamdeck.app.cast

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

data class DriveAccountState(
    val connected: Boolean = false,
    val email: String = "",
    val signingIn: Boolean = false,
    val savedClientId: String = "",
    val statusMessage: String? = null,
    val isError: Boolean = false
)

/**
 * Optional Google Drive Account Manager (RFC 8252 Loopback OAuth 2.0 PKCE + Auto-Refresh):
 * - Opens the user's real system browser (Chrome) for official Google Sign-In (never spoofs WebView)
 * - Uses a one-shot 127.0.0.1 ephemeral callback listener with SHA-256 PKCE & CSRF state validation
 * - Keeps OAuth tokens strictly on the Phone; TV streams private Drive files through Phone's authenticated
 *   LAN proxy (/drive/<sessionToken>/<fileId>) with full 206 Byte-Range seeking!
 */
object DriveOAuthManager {
    private const val PREFS_NAME = "beamdeck_drive_auth"
    private const val KEY_CLIENT_ID = "client_id"
    private const val KEY_CLIENT_SECRET = "client_secret"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_EXPIRES_AT = "expires_at_ms"
    private const val KEY_EMAIL = "email"

    private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.readonly email"
    private val FILE_ID_REGEX = Regex("^[A-Za-z0-9_-]{10,120}$")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokenLock = Any()

    private val _state = MutableStateFlow(DriveAccountState())
    val state: StateFlow<DriveAccountState> = _state.asStateFlow()

    @Volatile
    private var signInJob: Job? = null

    @Volatile
    private var activeLoopbackSocket: ServerSocket? = null

    fun refreshState(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val hasToken = !prefs.getString(KEY_ACCESS_TOKEN, "").isNullOrBlank() ||
            !prefs.getString(KEY_REFRESH_TOKEN, "").isNullOrBlank()
        val email = prefs.getString(KEY_EMAIL, "").orEmpty()
        val clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
        _state.value = _state.value.copy(
            connected = hasToken,
            email = email,
            savedClientId = clientId
        )
    }

    fun isConnected(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return !prefs.getString(KEY_ACCESS_TOKEN, "").isNullOrBlank() ||
            !prefs.getString(KEY_REFRESH_TOKEN, "").isNullOrBlank()
    }

    fun isValidDriveFileId(fileId: String): Boolean = FILE_ID_REGEX.matches(fileId)

    /**
     * Starts official Google OAuth 2.0 PKCE sign-in in the user's real system browser using a
     * one-shot 127.0.0.1 loopback redirect listener.
     */
    fun startOAuthSignIn(context: Context, rawClientId: String, rawClientSecret: String = "") {
        val clientId = rawClientId.trim()
        val clientSecret = rawClientSecret.trim()
        if (clientId.isBlank() || !clientId.contains(".apps.googleusercontent.com")) {
            _state.value = _state.value.copy(
                signingIn = false,
                statusMessage = "Enter a valid Google OAuth Client ID (ending in .apps.googleusercontent.com).",
                isError = true
            )
            return
        }

        val appContext = context.applicationContext
        val actRef = java.lang.ref.WeakReference(context as? Activity)
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_CLIENT_ID, clientId)
            .putString(KEY_CLIENT_SECRET, clientSecret)
            .apply()

        cancelSignIn()
        _state.value = _state.value.copy(
            signingIn = true,
            savedClientId = clientId,
            statusMessage = "Opening Google Sign-In in your browser…",
            isError = false
        )

        signInJob = scope.launch {
            var server: ServerSocket? = null
            try {
                server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
                activeLoopbackSocket = server
                val redirectUri = "http://127.0.0.1:${server.localPort}/oauth2callback"

                val verifier = generateRandomUrlSafe(32)
                val challenge = generatePkceChallenge(verifier)
                val csrfState = generateRandomUrlSafe(16)

                val authUrl = buildString {
                    append("https://accounts.google.com/o/oauth2/v2/auth")
                    append("?client_id=").append(urlEncode(clientId))
                    append("&redirect_uri=").append(urlEncode(redirectUri))
                    append("&response_type=code")
                    append("&scope=").append(urlEncode(DRIVE_SCOPE))
                    append("&code_challenge=").append(urlEncode(challenge))
                    append("&code_challenge_method=S256")
                    append("&state=").append(urlEncode(csrfState))
                    append("&access_type=offline")
                    append("&prompt=consent")
                }

                val opened = kotlinx.coroutines.withContext(Dispatchers.Main) {
                    val liveAct = actRef.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
                    val launchCtx = liveAct ?: appContext
                    val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(authUrl)).apply {
                        if (liveAct == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching {
                        launchCtx.startActivity(browserIntent)
                        true
                    }.getOrDefault(false)
                }
                if (!opened) {
                    _state.value = _state.value.copy(
                        signingIn = false,
                        statusMessage = "Could not open browser for Google Sign-In.",
                        isError = true
                    )
                    return@launch
                }

                // Loop accept() to tolerate Chrome speculative preconnect sockets & /favicon.ico requests
                val deadlineMs = System.currentTimeMillis() + 180_000L
                var callbackParams: Map<String, String>? = null
                var acceptedCount = 0
                while (callbackParams == null && acceptedCount < 16) {
                    val remaining = (deadlineMs - System.currentTimeMillis()).toInt()
                    if (remaining <= 0) break
                    server.soTimeout = remaining
                    val socket = server.accept()
                    acceptedCount++
                    socket.use { client ->
                        client.soTimeout = 5_000
                        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.UTF_8))
                        val requestLine = runCatching { reader.readLine() }.getOrNull().orEmpty().trim()
                        if (requestLine.isEmpty()) {
                            // Empty Chrome TCP preconnect socket — ignore and keep waiting
                            return@use
                        }
                        val reqPath = requestLine.split(' ').getOrNull(1).orEmpty().substringBefore('?')
                        if (reqPath != "/oauth2callback") {
                            val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            runCatching {
                                client.getOutputStream().write(notFound.toByteArray(Charsets.ISO_8859_1))
                                client.getOutputStream().flush()
                            }
                            return@use
                        }
                        val parsed = parseOAuthCallbackQuery(requestLine)
                        val ok = parsed["code"] != null && parsed["state"] == csrfState
                        val html = if (ok) {
                            "<html><body style='font-family:sans-serif;background:#0E0F12;color:#F5F3EE;padding:40px;text-align:center'><h2>Google Drive Connected</h2><p>You can close this tab and return to BeamDeck.</p></body></html>"
                        } else {
                            "<html><body style='font-family:sans-serif;background:#0E0F12;color:#F5F3EE;padding:40px;text-align:center'><h2>Sign-In Cancelled</h2><p>Return to BeamDeck to try again.</p></body></html>"
                        }
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                        runCatching {
                            client.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                            client.getOutputStream().flush()
                        }
                        callbackParams = parsed
                    }
                }
                val params = callbackParams ?: emptyMap()

                val returnedError = params["error"]
                if (!returnedError.isNullOrBlank()) {
                    _state.value = _state.value.copy(
                        signingIn = false,
                        statusMessage = "Google Sign-In was cancelled ($returnedError).",
                        isError = true
                    )
                    return@launch
                }

                val code = params["code"]
                if (code.isNullOrBlank() || params["state"] != csrfState) {
                    _state.value = _state.value.copy(
                        signingIn = false,
                        statusMessage = "Sign-in response could not be verified. Please try again.",
                        isError = true
                    )
                    return@launch
                }

                // Exchange authorization code for access_token + refresh_token
                val form = buildString {
                    append("code=").append(urlEncode(code))
                    append("&client_id=").append(urlEncode(clientId))
                    if (clientSecret.isNotEmpty()) {
                        append("&client_secret=").append(urlEncode(clientSecret))
                    }
                    append("&redirect_uri=").append(urlEncode(redirectUri))
                    append("&grant_type=authorization_code")
                    append("&code_verifier=").append(urlEncode(verifier))
                }
                val tokenJson = postForm("https://oauth2.googleapis.com/token", form)
                val accessToken = tokenJson?.optString("access_token", "").orEmpty()
                val refreshToken = tokenJson?.optString("refresh_token", "").orEmpty()
                val expiresIn = tokenJson?.optLong("expires_in", 3500L) ?: 3500L

                if (accessToken.isBlank()) {
                    val errDesc = tokenJson?.optString("error_description")
                        ?.takeIf { it.isNotBlank() }
                        ?: "Google rejected the sign-in token exchange. Check your Client ID/Secret."
                    _state.value = _state.value.copy(
                        signingIn = false,
                        statusMessage = errDesc,
                        isError = true
                    )
                    return@launch
                }

                val email = fetchUserEmail(accessToken) ?: "Google Account"
                synchronized(tokenLock) {
                    prefs.edit()
                        .putString(KEY_ACCESS_TOKEN, accessToken)
                        .apply {
                            if (refreshToken.isNotBlank()) putString(KEY_REFRESH_TOKEN, refreshToken)
                        }
                        .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + expiresIn * 1000L)
                        .putString(KEY_EMAIL, email)
                        .apply()
                }

                _state.value = DriveAccountState(
                    connected = true,
                    email = email,
                    signingIn = false,
                    savedClientId = clientId,
                    statusMessage = "Connected as $email — private Google Drive links now play directly on your TV!",
                    isError = false
                )
            } catch (_: Throwable) {
                if (_state.value.signingIn) {
                    _state.value = _state.value.copy(
                        signingIn = false,
                        statusMessage = "Google Sign-In timed out or failed. Tap Connect to try again.",
                        isError = true
                    )
                }
            } finally {
                runCatching { server?.close() }
                if (activeLoopbackSocket === server) activeLoopbackSocket = null
            }
        }
    }

    fun cancelSignIn() {
        runCatching { activeLoopbackSocket?.close() }
        activeLoopbackSocket = null
        signInJob?.cancel()
        signInJob = null
        if (_state.value.signingIn) {
            _state.value = _state.value.copy(signingIn = false, statusMessage = null, isError = false)
        }
    }

    fun disconnect(context: Context) {
        cancelSignIn()
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val keepClientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
        synchronized(tokenLock) {
            prefs.edit()
                .remove(KEY_ACCESS_TOKEN)
                .remove(KEY_REFRESH_TOKEN)
                .remove(KEY_EXPIRES_AT)
                .remove(KEY_EMAIL)
                .apply()
        }
        _state.value = DriveAccountState(
            connected = false,
            email = "",
            signingIn = false,
            savedClientId = keepClientId,
            statusMessage = "Disconnected Google Drive account.",
            isError = false
        )
    }

    /**
     * Returns a fresh valid OAuth access token (refreshing automatically via refresh_token if expired).
     * Safe to call concurrently from LanMediaServer proxy threads.
     */
    fun getValidAccessToken(context: Context, forceRefresh: Boolean = false): String? {
        synchronized(tokenLock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getString(KEY_ACCESS_TOKEN, "").orEmpty()
            val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
            if (!forceRefresh && current.isNotBlank() && expiresAt - System.currentTimeMillis() > 60_000L) {
                return current
            }

            val refreshToken = prefs.getString(KEY_REFRESH_TOKEN, "").orEmpty()
            val clientId = prefs.getString(KEY_CLIENT_ID, "").orEmpty()
            val clientSecret = prefs.getString(KEY_CLIENT_SECRET, "").orEmpty()
            if (refreshToken.isBlank() || clientId.isBlank()) {
                return if (!forceRefresh && current.isNotBlank()) current else null
            }

            val form = buildString {
                append("client_id=").append(urlEncode(clientId))
                if (clientSecret.isNotEmpty()) {
                    append("&client_secret=").append(urlEncode(clientSecret))
                }
                append("&refresh_token=").append(urlEncode(refreshToken))
                append("&grant_type=refresh_token")
            }
            val tokenJson = postForm("https://oauth2.googleapis.com/token", form) ?: return null
            val fresh = tokenJson.optString("access_token", "")
            val expiresIn = tokenJson.optLong("expires_in", 3500L)
            if (fresh.isBlank()) return null

            prefs.edit()
                .putString(KEY_ACCESS_TOKEN, fresh)
                .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + expiresIn * 1000L)
                .apply()
            return fresh
        }
    }

    /** Fetches private Drive file metadata (title, mimeType, size) using the connected Google account. */
    fun fetchFileMetadata(context: Context, fileId: String): Triple<String, String, Long>? {
        if (!isValidDriveFileId(fileId)) return null
        val token = getValidAccessToken(context) ?: return null
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://www.googleapis.com/drive/v3/files/$fileId?fields=name,mimeType,size&supportsAllDrives=true").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("Authorization", "Bearer $token")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val obj = JSONObject(body)
            val name = obj.optString("name", "").ifBlank { "Google Drive Video" }
            val mime = obj.optString("mimeType", "").ifBlank { "video/mp4" }
            val size = obj.optString("size", "").toLongOrNull() ?: -1L
            Triple(name, mime, size)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchUserEmail(accessToken: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("https://www.googleapis.com/oauth2/v2/userinfo").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("Authorization", "Bearer $accessToken")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body).optString("email", "").takeIf { it.isNotBlank() }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun postForm(url: String, formBody: String): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            conn.outputStream.use { it.write(formBody.toByteArray(Charsets.UTF_8)) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            runCatching { JSONObject(text) }.getOrNull()
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    internal fun generatePkceChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64UrlNoPad(digest)
    }

    internal fun parseOAuthCallbackQuery(requestLine: String): Map<String, String> {
        val path = requestLine.split(' ').getOrNull(1).orEmpty()
        val query = path.substringAfter('?', "")
        if (query.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) out[k] = v
            }
        }
        return out
    }

    private fun generateRandomUrlSafe(byteCount: Int): String {
        val bytes = ByteArray(byteCount)
        SecureRandom().nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    private fun base64UrlNoPad(bytes: ByteArray): String {
        return runCatching {
            Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }.getOrElse {
            // Pure JVM fallback for JUnit host tests
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }
    }

    private fun urlEncode(v: String): String = URLEncoder.encode(v, "UTF-8")
}
