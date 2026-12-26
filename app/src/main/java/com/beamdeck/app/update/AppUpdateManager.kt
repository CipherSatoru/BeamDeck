package com.beamdeck.app.update

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import com.beamdeck.app.BuildConfig
import com.beamdeck.app.core.PrefsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class AppReleaseInfo(
    val versionName: String,
    val tagName: String,
    val title: String,
    val changelog: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val sizeBytes: Long,
    val htmlUrl: String
)

sealed class UpdateUiState {
    data object Idle : UpdateUiState()
    data object Checking : UpdateUiState()
    data object UpToDate : UpdateUiState()
    data class Available(val info: AppReleaseInfo) : UpdateUiState()
    data class Downloading(
        val info: AppReleaseInfo,
        val progress: Float,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val bytesPerSec: Long = 0L
    ) : UpdateUiState()
    data class ReadyToInstall(
        val info: AppReleaseInfo,
        val apkFile: File,
        val needsInstallPermission: Boolean = false
    ) : UpdateUiState()
    data class Error(
        val message: String,
        val retryInfo: AppReleaseInfo? = null
    ) : UpdateUiState()
}

enum class InstallLaunchResult {
    LAUNCHED,
    NEED_INSTALL_PERMISSION,
    FAILED
}

/**
 * Pure semantic version comparator (unit-tested, Android-free).
 */
object SemVerComparator {
    fun normalize(version: String): String =
        version.trim().removePrefix("v").removePrefix("V")

    fun isNewer(remoteTag: String, currentVersion: String): Boolean {
        val remoteNorm = normalize(remoteTag)
        val currentNorm = normalize(currentVersion)
        if (remoteNorm.isEmpty() || currentNorm.isEmpty()) return false
        if (remoteNorm.contains("-")) return false

        val remoteCore = remoteNorm.substringBefore("+")
        val currentCore = currentNorm.substringBefore("-").substringBefore("+")

        val rParts = remoteCore.split(".").map { it.toIntOrNull() ?: return false }
        val cParts = currentCore.split(".").map { it.toIntOrNull() ?: return false }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r < 0 || c < 0) return false
            if (r != c) return r > c
        }
        return false
    }
}

/**
 * Seamless In-App GitHub Releases Updater for Phone & Smart TV (API 21–35):
 * - Downloads APK directly inside BeamDeck with live progress & speed (64-bit safe on API 21+)
 * - Uses WeakReference<Activity> so Activities never leak across background downloads
 * - Verifies APK ZIP header + exact size, then launches the installer IMMEDIATELY
 * - API 21–23 uses external downloads + Uri.fromFile; API 24+ uses internal FileProvider content://
 * - API 26+ opens Unknown Sources with stripped-TV fallbacks and auto-installs on ON_RESUME
 */
object AppUpdateManager {
    const val GITHUB_OWNER = "CipherSatoru"
    const val GITHUB_REPO = "BeamDeck"
    const val RELEASES_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val RELEASES_WEB_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases"

    private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val MIN_VALID_APK_BYTES = 100_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    @Volatile
    private var checkJob: Job? = null

    @Volatile
    private var downloadJob: Job? = null

    @Volatile
    private var pendingAutoInstallAfterPermission: Boolean = false

    fun canInstallPackages(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(true)
    }

    /**
     * Called from PhoneAppRoot / TvAppRoot ON_RESUME:
     * If the user just returned from granting "Install unknown apps" (or returned after a background download finished),
     * launch the installer immediately!
     */
    fun onHostResumed(context: Context) {
        val current = _state.value
        if (pendingAutoInstallAfterPermission && current is UpdateUiState.ReadyToInstall) {
            if (canInstallPackages(context) && current.apkFile.exists()) {
                pendingAutoInstallAfterPermission = false
                _state.value = current.copy(needsInstallPermission = false)
                launchApkInstaller(context, current.apkFile)
            }
        }
    }

    fun checkForUpdate(context: Context, prefs: PrefsStore, force: Boolean) {
        val current = _state.value
        if (current is UpdateUiState.Downloading) return
        if (!force && current is UpdateUiState.ReadyToInstall) return

        val now = System.currentTimeMillis()
        if (!force && now - prefs.lastUpdateCheckMs < AUTO_CHECK_INTERVAL_MS) {
            return
        }

        val appContext = context.applicationContext
        checkJob?.cancel()
        checkJob = scope.launch {
            if (force) {
                _state.value = UpdateUiState.Checking
            }
            try {
                val release = fetchLatestRelease()
                prefs.lastUpdateCheckMs = System.currentTimeMillis()
                if (release == null) {
                    _state.value = if (force) UpdateUiState.UpToDate else UpdateUiState.Idle
                    return@launch
                }

                if (!SemVerComparator.isNewer(release.tagName, BuildConfig.VERSION_NAME)) {
                    _state.value = if (force) UpdateUiState.UpToDate else UpdateUiState.Idle
                    return@launch
                }

                if (!force && prefs.dismissedUpdateTag == release.tagName) {
                    _state.value = UpdateUiState.Idle
                    return@launch
                }

                val existingFile = targetApkFile(appContext, release.versionName)
                if (isValidApkFile(existingFile, release.sizeBytes)) {
                    _state.value = UpdateUiState.ReadyToInstall(
                        info = release,
                        apkFile = existingFile,
                        needsInstallPermission = !canInstallPackages(appContext)
                    )
                } else {
                    _state.value = UpdateUiState.Available(release)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _state.value = if (force) {
                    UpdateUiState.Error("Could not check for updates. Check Wi-Fi and try again.")
                } else {
                    UpdateUiState.Idle
                }
            }
        }
    }

    fun dismissUpdate(prefs: PrefsStore, tagName: String) {
        prefs.dismissedUpdateTag = tagName
        pendingAutoInstallAfterPermission = false
        if (_state.value is UpdateUiState.Available || _state.value is UpdateUiState.Error) {
            _state.value = UpdateUiState.Idle
        }
    }

    fun clearError() {
        if (_state.value is UpdateUiState.Error) {
            _state.value = UpdateUiState.Idle
        }
    }

    fun cancelDownload() {
        val current = _state.value
        downloadJob?.cancel()
        downloadJob = null
        pendingAutoInstallAfterPermission = false
        if (current is UpdateUiState.Downloading) {
            _state.value = UpdateUiState.Available(current.info)
        }
    }

    fun downloadAndInstall(context: Context, info: AppReleaseInfo) {
        if (!isAllowedGitHubHttpsUrl(info.apkDownloadUrl)) {
            _state.value = UpdateUiState.Error("Blocked untrusted update link.", retryInfo = null)
            return
        }
        val appContext = context.applicationContext
        val actRef = WeakReference(context as? Activity)
        downloadJob?.cancel()
        downloadJob = scope.launch {
            val destFile = targetApkFile(appContext, info.versionName)
            val partFile = File(destFile.parentFile, "${destFile.name}.part")
            try {
                destFile.parentFile?.mkdirs()
                cleanupOldApks(destFile.parentFile, keepName = destFile.name)

                if (isValidApkFile(destFile, info.sizeBytes)) {
                    triggerImmediateInstall(appContext, actRef, info, destFile)
                    return@launch
                }

                _state.value = UpdateUiState.Downloading(info, 0f, 0L, info.sizeBytes, 0L)

                val conn = openValidatedHttpsConnection(info.apkDownloadUrl, accept = "application/octet-stream")
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        _state.value = UpdateUiState.Error(
                            message = "Download failed (HTTP $code). Tap Try Again.",
                            retryInfo = info
                        )
                        return@launch
                    }
                    // API 21-safe 64-bit Content-Length (avoids API 24+ conn.contentLengthLong NoSuchMethodError!)
                    val headerLen = conn.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0L }
                    val total = headerLen ?: info.sizeBytes
                    var downloaded = 0L
                    val startedAt = System.currentTimeMillis()
                    var lastEmitMs = 0L

                    BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
                        FileOutputStream(partFile).use { output ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmitMs >= 120L) {
                                    lastEmitMs = now
                                    val elapsedSec = ((now - startedAt).coerceAtLeast(200L)) / 1000.0
                                    val bps = (downloaded / elapsedSec).toLong()
                                    val progress = if (total > 0L) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                                    _state.value = UpdateUiState.Downloading(info, progress, downloaded, total, bps)
                                }
                            }
                            output.flush()
                        }
                    }

                    if (!isValidApkFile(partFile, info.sizeBytes)) {
                        runCatching { partFile.delete() }
                        _state.value = UpdateUiState.Error(
                            message = "Downloaded update was incomplete. Tap Try Again.",
                            retryInfo = info
                        )
                        return@launch
                    }

                    if (destFile.exists()) runCatching { destFile.delete() }
                    if (!partFile.renameTo(destFile)) {
                        partFile.copyTo(destFile, overwrite = true)
                        runCatching { partFile.delete() }
                    }
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                        runCatching { destFile.setReadable(true, false) }
                    }

                    triggerImmediateInstall(appContext, actRef, info, destFile)
                } finally {
                    conn.disconnect()
                }
            } catch (ce: CancellationException) {
                runCatching { partFile.delete() }
                throw ce
            } catch (_: Throwable) {
                runCatching { partFile.delete() }
                _state.value = UpdateUiState.Error(
                    message = "Download interrupted. Check Wi-Fi and tap Try Again.",
                    retryInfo = info
                )
            }
        }
    }

    private suspend fun triggerImmediateInstall(
        appContext: Context,
        actRef: WeakReference<Activity?>,
        info: AppReleaseInfo,
        apkFile: File
    ) {
        val needsPerm = !canInstallPackages(appContext)
        _state.value = UpdateUiState.ReadyToInstall(info, apkFile, needsInstallPermission = needsPerm)
        withContext(Dispatchers.Main) {
            val liveAct = actRef.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
            if (liveAct == null) {
                // Activity finished or rotated away while downloading — install immediately on next ON_RESUME
                pendingAutoInstallAfterPermission = true
                return@withContext
            }
            val res = launchApkInstaller(liveAct, apkFile)
            if (res == InstallLaunchResult.NEED_INSTALL_PERMISSION) {
                pendingAutoInstallAfterPermission = true
                _state.value = UpdateUiState.ReadyToInstall(info, apkFile, needsInstallPermission = true)
            }
        }
    }

    fun openInstallPermissionSettings(context: Context): Boolean {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri))
                add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
            add(Intent(Settings.ACTION_SECURITY_SETTINGS))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        val useNewTask = (context as? Activity)?.let { it.isFinishing || it.isDestroyed } ?: true
        for (intent in candidates) {
            val ok = runCatching {
                if (useNewTask) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    fun launchApkInstaller(context: Context, apkFile: File): InstallLaunchResult {
        if (!apkFile.exists()) return InstallLaunchResult.FAILED

        if (!canInstallPackages(context)) {
            pendingAutoInstallAfterPermission = true
            openInstallPermissionSettings(context)
            return InstallLaunchResult.NEED_INSTALL_PERMISSION
        }

        val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            }.getOrNull() ?: return InstallLaunchResult.FAILED
        } else {
            runCatching { apkFile.setReadable(true, false) }
            Uri.fromFile(apkFile)
        }

        val useNewTask = (context as? Activity)?.let { it.isFinishing || it.isDestroyed } ?: true
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (useNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching {
            context.startActivity(viewIntent)
            true
        }.getOrElse {
            @Suppress("DEPRECATION")
            val legacyIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = uri
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                if (useNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching {
                context.startActivity(legacyIntent)
                true
            }.getOrDefault(false)
        }
        if (launched) pendingAutoInstallAfterPermission = false
        return if (launched) InstallLaunchResult.LAUNCHED else InstallLaunchResult.FAILED
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) String.format(Locale.US, "%.1f MB", mb)
        else String.format(Locale.US, "%d KB", (bytes / 1024L).coerceAtLeast(1L))
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        val mbps = bytesPerSec / (1024.0 * 1024.0)
        return if (mbps >= 1.0) String.format(Locale.US, "%.1f MB/s", mbps)
        else String.format(Locale.US, "%d KB/s", (bytesPerSec / 1024L).coerceAtLeast(1L))
    }

    internal fun parseReleaseJson(rawJson: String): AppReleaseInfo? {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) return null

        val tagName = obj.optString("tag_name", "").trim()
        if (tagName.isEmpty()) return null
        val versionName = SemVerComparator.normalize(tagName)
        val title = obj.optString("name", "").trim().ifEmpty { "BeamDeck v$versionName" }
        val body = obj.optString("body", "").trim()
        val htmlUrl = obj.optString("html_url", RELEASES_WEB_URL)
        val assets = obj.optJSONArray("assets") ?: return null

        var bestUrl = ""
        var bestName = ""
        var bestSize = 0L
        var bestScore = -1

        for (i in 0 until assets.length()) {
            val a = assets.optJSONObject(i) ?: continue
            val name = a.optString("name", "")
            val url = a.optString("browser_download_url", "")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            if (!isAllowedGitHubHttpsUrl(url)) continue
            val score = when {
                name.contains("universal", ignoreCase = true) -> 3
                name.contains("beamdeck", ignoreCase = true) -> 2
                else -> 1
            }
            if (score > bestScore) {
                bestScore = score
                bestUrl = url
                bestName = name
                bestSize = a.optLong("size", 0L)
            }
        }
        if (bestUrl.isEmpty()) return null

        return AppReleaseInfo(
            versionName = versionName,
            tagName = tagName,
            title = title,
            changelog = body,
            apkDownloadUrl = bestUrl,
            apkFileName = bestName,
            sizeBytes = bestSize,
            htmlUrl = htmlUrl
        )
    }

    internal fun isAllowedGitHubHttpsUrl(url: String): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase(Locale.US)
        return host == "github.com" ||
            host.endsWith(".github.com") ||
            host == "githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    private fun fetchLatestRelease(): AppReleaseInfo? {
        val conn = openValidatedHttpsConnection(RELEASES_API, accept = "application/vnd.github+json")
        return try {
            val code = conn.responseCode
            if (code == 404) return null
            if (code !in 200..299) throw IllegalStateException("GitHub API HTTP $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            parseReleaseJson(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun openValidatedHttpsConnection(initialUrl: String, accept: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(5) {
            if (!isAllowedGitHubHttpsUrl(currentUrl)) {
                throw SecurityException("Disallowed update host: $currentUrl")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 9_000
                readTimeout = 15_000
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "BeamDeck/${BuildConfig.VERSION_NAME}")
            }
            val code = try {
                conn.responseCode
            } catch (t: Throwable) {
                conn.disconnect()
                throw t
            }
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location").orEmpty()
                conn.disconnect()
                if (loc.isBlank()) throw IllegalStateException("Empty redirect location")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects while fetching update")
    }

    private fun targetApkFile(context: Context, versionName: String): File {
        val safeVer = versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val baseDir = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            // Android 5.0–6.0 PackageInstaller requires a world-readable file:// path
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "downloads")
        } else {
            File(context.filesDir, "downloads")
        }
        return File(baseDir, "BeamDeck-update-$safeVer.apk")
    }

    private fun cleanupOldApks(dir: File?, keepName: String) {
        dir?.listFiles()?.forEach { f ->
            if (f.name.startsWith("BeamDeck-update-") && f.name != keepName) {
                runCatching { f.delete() }
            }
        }
    }

    private fun isValidApkFile(file: File, expectedSize: Long): Boolean {
        if (!file.exists() || !file.isFile) return false
        val len = file.length()
        if (len < MIN_VALID_APK_BYTES) return false
        if (expectedSize > 0L && len != expectedSize) return false
        val header = ByteArray(4)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)
        return read == 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }
}
