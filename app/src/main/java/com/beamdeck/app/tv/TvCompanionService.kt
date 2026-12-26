package com.beamdeck.app.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.beamdeck.app.BeamDeckApp
import com.beamdeck.app.MainActivity
import com.beamdeck.app.R
import com.beamdeck.app.cast.TvCastPlayerActivity
import com.beamdeck.app.cast.TvWebViewerActivity
import com.beamdeck.app.core.VitronDetector
import com.beamdeck.app.net.BeamDeckPorts
import com.beamdeck.app.net.CastMediaType
import com.beamdeck.app.net.CastPlaybackState
import com.beamdeck.app.net.PinRateLimiter
import com.beamdeck.app.net.ProtocolJson
import com.beamdeck.app.net.TextSendMode
import com.beamdeck.app.net.TvDiscoveryResponder
import com.beamdeck.app.net.TvStatusSnapshot
import com.beamdeck.app.net.UrlOpenMode
import com.beamdeck.app.net.UrlSafety
import com.beamdeck.app.vitron.NightDimmerController
import com.beamdeck.app.vitron.VitronDevOptionsUnlocker
import com.beamdeck.app.vitron.VitronPermId
import com.beamdeck.app.vitron.VitronPermissionManager
import com.beamdeck.app.vitron.VitronSystemHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Persistent TV Companion Foreground Service:
 * - UDP Discovery Responder (port 48721) with MulticastLock
 * - Authenticated TCP JSON-Lines Control Server (port 48722 with ephemeral fallback)
 * - Handles Remote keys, Keyboard typing/pasting, Two-way clipboard, Shared browser tabs/URLs,
 *   4K LAN Casting, APK sideloading, LAN Speed Test, Night Dimmer, and Sleep Timer.
 */
class TvCompanionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pinLimiter = PinRateLimiter()
    private val clients = CopyOnWriteArrayList<ClientSession>()

    private var serverSocket: ServerSocket? = null
    private var discoveryResponder: TvDiscoveryResponder? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var keepAwakeLock: PowerManager.WakeLock? = null
    private var sleepTimerJob: Job? = null

    private var touchAccumX: Float = 0f
    private var touchAccumY: Float = 0f
    private var lastNonZeroVolume: Int = -1

    @Volatile
    private var running = false

    @Volatile
    private var tcpPort: Int = BeamDeckPorts.TCP_CONTROL_DEFAULT

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannels()
        acquireMulticastLock()
        startTcpServer()
        startDiscovery()

        val prefs = BeamDeckApp.instance.prefs
        if (prefs.nightDimmerLevel > 0.01f && VitronDetector.isVitronSuiteEnabled(this, prefs)) {
            mainHandler.post {
                NightDimmerController.apply(this, prefs.nightDimmerLevel, prefs.nightWarmFilter)
            }
        }
        applyKeepAwake(prefs.keepTvAwake)

        // Push CastPlaybackState updates to all connected phones (only when castState actually changes!)
        scope.launch {
            var lastCastState: CastPlaybackState? = null
            TvBridgeBus.uiState.collect { st ->
                if (st.castState == lastCastState) return@collect
                lastCastState = st.castState
                val msg = JSONObject().apply {
                    put("type", "CAST_STATE")
                    put("state", ProtocolJson.encodeCastState(st.castState))
                }.toString()
                broadcastToClients(msg)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = buildServiceNotification("Ready for your phone on local Wi-Fi")
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, fgsType)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        instance = null
        sleepTimerJob?.cancel()
        discoveryResponder?.stop()
        runCatching { serverSocket?.close() }
        clients.forEach { it.close() }
        clients.clear()
        releaseLocks()
        mainHandler.post { NightDimmerController.remove(this) }
        TvBridgeBus.updateState { it.copy(serverRunning = false, connectedPhoneName = null, connectedPhoneIp = null) }
        scope.cancel()
        super.onDestroy()
    }

    fun startSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            TvBridgeBus.updateState { it.copy(sleepMinutesRemaining = 0) }
            broadcastStatus()
            return
        }
        TvBridgeBus.updateState { it.copy(sleepMinutesRemaining = minutes) }
        broadcastStatus()
        sleepTimerJob = scope.launch {
            var remaining = minutes
            while (isActive && remaining > 0) {
                delay(60_000L)
                remaining -= 1
                TvBridgeBus.updateState { it.copy(sleepMinutesRemaining = remaining) }
                broadcastStatus()
            }
            if (isActive) {
                // Sleep action: pause cast, apply deep calm dimmer, return to Home
                TvBridgeBus.emitCastCommand(CastPlayerCommand.Control("STOP"))
                mainHandler.post {
                    NightDimmerController.apply(this@TvCompanionService, 0.72f, true)
                    TvBridgeBus.activeAccessibilityInstance?.performRemoteKey("HOME")
                    showToast("BeamDeck Sleep Timer finished.")
                }
            }
        }
    }

    fun applyKeepAwake(enable: Boolean) {
        BeamDeckApp.instance.prefs.keepTvAwake = enable
        TvBridgeBus.updateState { it.copy(keepAwake = enable) }
        runCatching {
            if (keepAwakeLock?.isHeld == true) keepAwakeLock?.release()
            keepAwakeLock = null
            if (enable) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                @Suppress("DEPRECATION")
                keepAwakeLock = pm?.newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
                    "BeamDeck:TvKeepAwake"
                )?.apply {
                    setReferenceCounted(false)
                    acquire(6 * 60 * 60 * 1000L)
                }
            }
        }
        broadcastStatus()
    }

    fun disconnectAllPhones() {
        clients.forEach { it.close() }
        clients.clear()
        TvBridgeBus.updateState {
            it.copy(
                connectedPhoneName = null,
                connectedPhoneIp = null
            )
        }
        TvBridgeBus.recordActivity("Phone", "Disconnected from TV")
    }

    fun broadcastStatus() {
        val msg = JSONObject().apply {
            put("type", "STATUS")
            put("status", ProtocolJson.encodeStatus(buildStatusSnapshot()))
        }.toString()
        broadcastToClients(msg)
    }

    private fun buildStatusSnapshot(): TvStatusSnapshot {
        val prefs = BeamDeckApp.instance.prefs
        val st = TvBridgeBus.uiState.value
        return TvStatusSnapshot(
            tvName = prefs.tvFriendlyName,
            isVitronTv = VitronDetector.isVitronSuiteEnabled(this, prefs),
            imeEnabled = VitronPermissionManager.isImeEnabled(this),
            imeSelected = VitronPermissionManager.isImeSelected(this),
            accessibilityReady = VitronPermissionManager.isAccessibilityEnabled(this),
            overlayReady = VitronPermissionManager.canDrawOverlaysCompat(this),
            keepAwake = st.keepAwake,
            nightDimmerLevel = st.dimmerLevel,
            sleepTimerMinutesRemaining = st.sleepMinutesRemaining
        )
    }

    private fun startTcpServer() {
        if (running) return
        running = true
        Thread({
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    try {
                        bind(InetSocketAddress("0.0.0.0", BeamDeckPorts.TCP_CONTROL_DEFAULT))
                    } catch (_: Throwable) {
                        bind(InetSocketAddress("0.0.0.0", 0))
                    }
                }
                serverSocket = ss
                tcpPort = ss.localPort
                TvBridgeBus.updateState { it.copy(serverRunning = true, tcpPort = tcpPort) }

                while (running) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Throwable) {
                        if (!running) break else continue
                    }
                    runCatching {
                        val session = ClientSession(sock)
                        clients.add(session)
                        Thread({ handleClientSession(session) }, "BeamDeck-TvClient-${sock.inetAddress.hostAddress}").start()
                    }.onFailure {
                        runCatching { sock.close() }
                    }
                }
            } catch (_: Throwable) {
                TvBridgeBus.updateState { it.copy(serverRunning = false) }
            }
        }, "BeamDeck-TvTcpServer").start()
    }

    private fun startDiscovery() {
        val prefs = BeamDeckApp.instance.prefs
        discoveryResponder = TvDiscoveryResponder(
            context = this,
            tvNameProvider = { prefs.tvFriendlyName },
            tcpPortProvider = { tcpPort },
            isVitronProvider = { VitronDetector.isVitronSuiteEnabled(this, prefs) }
        ).also { it.start() }
    }

    private fun handleClientSession(session: ClientSession) {
        val remoteIp = session.socket.inetAddress?.hostAddress ?: "unknown"
        try {
            session.socket.tcpNoDelay = true
            session.socket.keepAlive = true
            session.socket.soTimeout = 35_000

            val reader = BufferedReader(InputStreamReader(session.socket.getInputStream(), Charsets.UTF_8))
            while (running && !session.socket.isClosed) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                val obj = runCatching { JSONObject(line) }.getOrNull() ?: continue
                val type = obj.optString("type")

                if (type == "PING") {
                    session.send(JSONObject().put("type", "PONG").toString())
                    continue
                }

                if (!session.authenticated) {
                    if (type == "AUTH") {
                        handleAuth(session, remoteIp, obj)
                    } else {
                        session.send(
                            JSONObject().apply {
                                put("type", "AUTH_ERR")
                                put("reason", "Authentication required")
                            }.toString()
                        )
                    }
                    continue
                }

                handleAuthenticatedMessage(session, type, obj)
            }
        } catch (_: Throwable) {
            // Disconnected
        } finally {
            session.close()
            clients.remove(session)
            val remainingAuth = clients.firstOrNull { it.authenticated }
            TvBridgeBus.updateState {
                it.copy(
                    connectedPhoneName = remainingAuth?.phoneName,
                    connectedPhoneIp = remainingAuth?.remoteIp
                )
            }
        }
    }

    private fun handleAuth(session: ClientSession, remoteIp: String, obj: JSONObject) {
        val prefs = BeamDeckApp.instance.prefs
        val suppliedToken = obj.optString("authToken", "")
        val suppliedPin = obj.optString("pin", "")
        val phoneName = obj.optString("phoneName", "Phone").take(32)

        val tokenValid = suppliedToken.isNotBlank() && prefs.getAuthorizedTokens().contains(suppliedToken)
        if (!tokenValid) {
            val lockoutSec = pinLimiter.remainingLockoutSeconds(remoteIp)
            if (lockoutSec > 0) {
                session.send(JSONObject().apply {
                    put("type", "AUTH_ERR")
                    put("reason", "Too many tries. Wait ${lockoutSec}s and try again.")
                    put("lockoutSec", lockoutSec)
                }.toString())
                return
            }
            if (suppliedPin != prefs.tvPairingCode) {
                val newLock = pinLimiter.recordFailure(remoteIp)
                session.send(JSONObject().apply {
                    put("type", "AUTH_ERR")
                    put(
                        "reason",
                        if (newLock > 0) "Wrong code. Locked for ${newLock}s."
                        else "Pairing code does not match the 4-digit code on TV."
                    )
                    if (newLock > 0) put("lockoutSec", newLock)
                }.toString())
                return
            }
            pinLimiter.recordSuccess(remoteIp)
        }

        val issuedToken = if (tokenValid) suppliedToken else generateAuthToken().also {
            prefs.addAuthorizedToken(it)
        }
        session.authenticated = true
        session.phoneName = phoneName
        session.remoteIp = remoteIp

        TvBridgeBus.updateState {
            it.copy(connectedPhoneName = phoneName, connectedPhoneIp = remoteIp)
        }
        TvBridgeBus.recordActivity("Phone", "$phoneName connected")

        session.send(JSONObject().apply {
            put("type", "AUTH_OK")
            put("authToken", issuedToken)
            put("status", ProtocolJson.encodeStatus(buildStatusSnapshot()))
            put("castState", ProtocolJson.encodeCastState(TvBridgeBus.uiState.value.castState))
        }.toString())

        mainHandler.post { showToast("$phoneName connected") }
    }

    private fun handleAuthenticatedMessage(session: ClientSession, type: String, obj: JSONObject) {
        when (type) {
            "STATUS_REQ" -> {
                session.send(JSONObject().apply {
                    put("type", "STATUS")
                    put("status", ProtocolJson.encodeStatus(buildStatusSnapshot()))
                }.toString())
            }

            "KEY_EVENT" -> {
                val key = obj.optString("key")
                handleRemoteKey(key)
            }

            "GAMEPAD_KEY" -> {
                val btn = obj.optString("btn")
                val isDown = obj.optString("action", "DOWN").equals("DOWN", ignoreCase = true)
                val arcadeProfile = obj.optString("profile", "GAMEPAD").equals("ARCADE", ignoreCase = true)
                handleGamepadKey(btn, isDown, arcadeProfile)
            }

            "TEXT_COMMIT" -> {
                val text = obj.optString("text", "")
                val mode = runCatching { TextSendMode.valueOf(obj.optString("mode", "TYPE_ONLY")) }
                    .getOrDefault(TextSendMode.TYPE_ONLY)
                val clearFirst = obj.optBoolean("clearFirst", false)
                val sensitive = obj.optBoolean("sensitive", false)
                handleIncomingText(IncomingTextCommand(text, mode, clearFirst, sensitive), session)
            }

            "CLIPBOARD_PULL" -> {
                mainHandler.post {
                    val clip = TvBridgeBus.activeImeInstance?.readClipboardIfPossible()
                        ?: runCatching {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                ?.getItemAt(0)?.coerceToText(this)?.toString()
                        }.getOrNull()
                    scope.launch {
                        session.send(JSONObject().apply {
                            put("type", "CLIPBOARD_DATA")
                            put("text", clip ?: "")
                            put("available", !clip.isNullOrEmpty())
                            if (clip.isNullOrEmpty()) {
                                put("hint", "TV clipboard is empty (or Android blocked background read — open BeamDeck on TV and try again).")
                            }
                        }.toString())
                    }
                }
            }

            "OPEN_URL" -> {
                val rawUrl = obj.optString("url", "")
                val mode = runCatching { UrlOpenMode.valueOf(obj.optString("openMode", "BROWSER")) }
                    .getOrDefault(UrlOpenMode.BROWSER)
                handleOpenUrl(rawUrl, mode)
            }

            "TOUCH_MOVE" -> {
                val dx = obj.optDouble("dx", 0.0).toFloat()
                val dy = obj.optDouble("dy", 0.0).toFloat()
                val acc = TvBridgeBus.activeAccessibilityInstance
                if (acc != null) {
                    acc.handleTouchMove(dx, dy)
                } else {
                    // Zero-permission Swipe Navigation fallback for Vitron TVs without Accessibility!
                    touchAccumX += dx
                    touchAccumY += dy
                    val step = 54f
                    when {
                        touchAccumX >= step -> {
                            touchAccumX = 0f; touchAccumY = 0f
                            handleRemoteKey("DPAD_RIGHT")
                        }
                        touchAccumX <= -step -> {
                            touchAccumX = 0f; touchAccumY = 0f
                            handleRemoteKey("DPAD_LEFT")
                        }
                        touchAccumY >= step -> {
                            touchAccumX = 0f; touchAccumY = 0f
                            handleRemoteKey("DPAD_DOWN")
                        }
                        touchAccumY <= -step -> {
                            touchAccumX = 0f; touchAccumY = 0f
                            handleRemoteKey("DPAD_UP")
                        }
                    }
                }
            }

            "TOUCH_CLICK" -> {
                touchAccumX = 0f
                touchAccumY = 0f
                val acc = TvBridgeBus.activeAccessibilityInstance
                if (acc != null) {
                    acc.handleTouchClick()
                } else {
                    handleRemoteKey("DPAD_CENTER")
                }
            }

            "TOUCH_SCROLL" -> {
                val dy = obj.optDouble("dy", 0.0).toFloat()
                val acc = TvBridgeBus.activeAccessibilityInstance
                if (acc != null) {
                    acc.handleTouchScroll(dy)
                } else {
                    touchAccumY += dy
                    if (touchAccumY >= 45f) {
                        touchAccumY = 0f
                        handleRemoteKey("DPAD_DOWN")
                    } else if (touchAccumY <= -45f) {
                        touchAccumY = 0f
                        handleRemoteKey("DPAD_UP")
                    }
                }
            }

            "CAST_START" -> {
                val entry = parseCastEntry(obj) ?: return
                if (entry.mediaType == CastMediaType.APK_FILE) {
                    downloadAndPromptInstall(entry, session)
                } else {
                    launchCastPlayer(listOf(entry))
                }
            }

            "CAST_QUEUE_ADD" -> {
                val entry = parseCastEntry(obj) ?: return
                val isSessionActiveOrLaunching = TvBridgeBus.uiState.value.castState.active ||
                    TvBridgeBus.latestCastQueue.isNotEmpty()
                if (isSessionActiveOrLaunching) {
                    TvBridgeBus.emitCastCommand(CastPlayerCommand.Enqueue(entry))
                    mainHandler.post { showToast("Added to TV queue: ${entry.title}") }
                } else {
                    launchCastPlayer(listOf(entry))
                }
            }

            "CAST_CONTROL" -> {
                val action = obj.optString("action")
                val pos = obj.optLong("positionMs", 0L)
                val fval = obj.optDouble("value", 0.0).toFloat()
                val sval = obj.optString("valueStr", "")
                TvBridgeBus.emitCastCommand(CastPlayerCommand.Control(action, pos, fval, sval))
            }

            "MIRROR_START" -> {
                val url = obj.optString("url", "")
                val device = obj.optString("deviceName", "Phone").ifBlank { "Phone" }
                val quality = obj.optString("quality", "720p").ifBlank { "720p" }
                if (UrlSafety.isSafeWebUrl(url)) {
                    launchMirrorReceiver(url, device, quality)
                }
            }

            "MIRROR_STOP" -> {
                TvBridgeBus.updateState { it.copy(mirrorActive = false, mirrorUrl = null) }
                TvBridgeBus.emitMirrorStop()
                TvBridgeBus.recordActivity("Mirror", "Screen mirroring stopped")
                broadcastMirrorState(active = false, fps = 0)
            }

            "LIST_APPS" -> {
                val apps = VitronSystemHub.loadAllLaunchableApps(this)
                session.send(JSONObject().apply {
                    put("type", "APPS_LIST")
                    put("apps", ProtocolJson.encodeAppsList(apps))
                }.toString())
            }

            "LAUNCH_APP" -> {
                val pkg = obj.optString("pkg")
                if (pkg.isNotBlank()) {
                    mainHandler.post {
                        val ok = VitronSystemHub.launchApp(this, pkg)
                        if (!ok) showToast("Could not open app on TV.")
                    }
                }
            }

            "SPEED_TEST" -> {
                val testUrl = obj.optString("url")
                if (UrlSafety.isSafeWebUrl(testUrl)) {
                    scope.launch { runSpeedTest(testUrl, session) }
                }
            }

            "KEEP_AWAKE" -> {
                applyKeepAwake(obj.optBoolean("enabled", false))
            }

            "VITRON_ACTION" -> {
                val prefs = BeamDeckApp.instance.prefs
                if (!VitronDetector.isVitronSuiteEnabled(this, prefs)) {
                    session.send(JSONObject().apply {
                        put("type", "ACTION_RESULT")
                        put("ok", false)
                        put("message", "Smart TV tools are only enabled on TVs.")
                    }.toString())
                    return
                }
                val action = obj.optString("action")
                mainHandler.post {
                    val (ok, msg) = when (action) {
                        "OPEN_DEV_OPTIONS" -> VitronDevOptionsUnlocker.openHiddenDeveloperOptions(this, prefs).let { it.opened to it.message }
                        "OPEN_BUILD_NUMBER" -> VitronDevOptionsUnlocker.openBuildNumberAboutScreen(this, prefs).let { it.opened to it.message }
                        "OPEN_FULL_SETTINGS" -> VitronSystemHub.launchShortcut(
                            this,
                            VitronSystemHub.getHiddenSettingsShortcuts().first()
                        ).let { it.opened to it.message }
                        "OPEN_DATE_TIME" -> VitronSystemHub.launchShortcut(
                            this,
                            VitronSystemHub.getHiddenSettingsShortcuts().first { it.id == "datetime" }
                        ).let { it.opened to it.message }
                        "OPEN_KEYBOARD_SETUP" -> VitronPermissionManager.forceRequestPermission(this, VitronPermId.KEYBOARD_IME).let { it.opened to it.message }
                        "SET_DIMMER" -> {
                            val level = obj.optDouble("level", 0.0).toFloat().coerceIn(0f, 0.72f)
                            val warm = obj.optBoolean("warm", true)
                            prefs.nightDimmerLevel = level
                            prefs.nightWarmFilter = warm
                            val systemOk = NightDimmerController.apply(this, level, warm)
                            broadcastStatus()
                            true to when {
                                level <= 0.01f -> "Night Dimmer turned off."
                                systemOk -> "Night Dimmer set to ${(level * 100).toInt()}% across TV."
                                else -> "Night Dimmer set to ${(level * 100).toInt()}% inside BeamDeck & Movie Player."
                            }
                        }
                        "SET_SLEEP_TIMER" -> {
                            val mins = obj.optInt("minutes", 0).coerceIn(0, 180)
                            startSleepTimer(mins)
                            true to if (mins > 0) "TV Sleep Timer set for $mins minutes." else "TV Sleep Timer turned off."
                        }
                        else -> false to "Unknown TV action"
                    }
                    showToast(msg)
                    scope.launch {
                        session.send(JSONObject().apply {
                            put("type", "ACTION_RESULT")
                            put("ok", ok)
                            put("message", msg)
                        }.toString())
                    }
                }
            }

            "VITRON_SCAN_ROM" -> {
                val prefs = BeamDeckApp.instance.prefs
                if (!VitronDetector.isVitronSuiteEnabled(this, prefs)) return
                val scanned = com.beamdeck.app.vitron.VitronRomExplorer.scanHiddenRomActivities(this)
                val arr = org.json.JSONArray()
                scanned.take(45).forEach { act ->
                    arr.put(JSONObject().apply {
                        put("pkg", act.packageName)
                        put("cls", act.className)
                        put("label", act.label)
                        put("cat", act.category)
                    })
                }
                session.send(JSONObject().apply {
                    put("type", "ROM_SCREENS_LIST")
                    put("screens", arr)
                }.toString())
            }

            "VITRON_LAUNCH_ACTIVITY" -> {
                val prefs = BeamDeckApp.instance.prefs
                if (!VitronDetector.isVitronSuiteEnabled(this, prefs)) return
                val pkg = obj.optString("pkg")
                val cls = obj.optString("cls")
                // Strictly allow only activities verified in our system ROM scan!
                val allowed = com.beamdeck.app.vitron.VitronRomExplorer.scanHiddenRomActivities(this)
                    .firstOrNull { it.packageName == pkg && it.className == cls }
                if (allowed != null) {
                    mainHandler.post {
                        val res = com.beamdeck.app.vitron.VitronRomExplorer.launchDiscoveredActivity(this, allowed)
                        showToast(res.message)
                        scope.launch {
                            session.send(JSONObject().apply {
                                put("type", "ACTION_RESULT")
                                put("ok", res.opened)
                                put("message", res.message)
                            }.toString())
                        }
                    }
                }
            }
        }
    }

    private fun handleRemoteKey(key: String) {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        when (key) {
            "VOL_UP" -> {
                adjustTvVolume(audio, delta = +1)
                TvBridgeBus.recordActivity("Remote", "Volume Up")
            }
            "VOL_DOWN" -> {
                adjustTvVolume(audio, delta = -1)
                TvBridgeBus.recordActivity("Remote", "Volume Down")
            }
            "MUTE" -> {
                toggleTvMute(audio)
                TvBridgeBus.recordActivity("Remote", "Mute toggled")
            }
            "MEDIA_PLAY_PAUSE" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "MEDIA_PLAY_PAUSE")
                TvBridgeBus.recordActivity("Remote", "Play / Pause")
            }
            "MEDIA_NEXT" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_NEXT, "MEDIA_NEXT")
                TvBridgeBus.recordActivity("Remote", "Next track")
            }
            "MEDIA_PREV" -> {
                dispatchMediaKey(audio, KeyEvent.KEYCODE_MEDIA_PREVIOUS, "MEDIA_PREV")
                TvBridgeBus.recordActivity("Remote", "Previous track")
            }
            "BACKSPACE", "SPACE", "ENTER", "CLEAR" -> {
                val ime = TvBridgeBus.activeImeInstance
                if (ime != null && ime.hasActiveInputConnection()) {
                    TvBridgeBus.emitKeyToIme(key)
                } else if (key == "ENTER") {
                    if (!TvBridgeBus.dispatchKeyToForegroundActivity("DPAD_CENTER")) {
                        TvBridgeBus.activeAccessibilityInstance?.performRemoteKey("DPAD_CENTER")
                    }
                }
            }
            "HOME" -> {
                TvBridgeBus.recordActivity("Remote", "Home")
                // 1. Accessibility global Home if enabled
                val handledAcc = TvBridgeBus.activeAccessibilityInstance?.performRemoteKey("HOME") == true
                if (!handledAcc) {
                    // 2. Launch Home from foreground Activity (exempt from Android 10+ BAL!)
                    val launchedFromFg = TvBridgeBus.launchHomeFromForegroundActivity()
                    if (!launchedFromFg) {
                        // 3. Try IME + Service fallback
                        TvBridgeBus.emitKeyToIme("HOME")
                        mainHandler.post {
                            runCatching {
                                startActivity(
                                    Intent(Intent.ACTION_MAIN)
                                        .addCategory(Intent.CATEGORY_HOME)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                }
            }
            else -> {
                val niceLabel = when (key) {
                    "DPAD_UP" -> "Up"
                    "DPAD_DOWN" -> "Down"
                    "DPAD_LEFT" -> "Left"
                    "DPAD_RIGHT" -> "Right"
                    "DPAD_CENTER" -> "OK"
                    "BACK" -> "Back"
                    "MENU" -> "Menu"
                    "SEARCH" -> "Search"
                    else -> key
                }
                TvBridgeBus.recordActivity("Remote", niceLabel)

                // 1. If BeamDeck TV or Movie Player is on screen, dispatch directly (zero Accessibility required!)
                val handledInApp = if (TvBridgeBus.isAppInForeground) {
                    TvBridgeBus.dispatchKeyToForegroundActivity(key)
                } else false

                // 2. Otherwise try Accessibility global remote, then BeamDeck TV Keyboard (IME) key bridge!
                if (!handledInApp) {
                    val handledAcc = TvBridgeBus.activeAccessibilityInstance?.performRemoteKey(key) == true
                    if (!handledAcc) {
                        val ime = TvBridgeBus.activeImeInstance
                        if (ime != null && ime.hasActiveInputConnection()) {
                            TvBridgeBus.emitKeyToIme(key)
                        } else if (key == "MENU") {
                            // Helpful fallback when outside BeamDeck with no Accessibility/IME focus
                            mainHandler.post { showToast("Tip: Menu works in Movie Player & apps with BeamDeck Keyboard active.") }
                        }
                    }
                }
            }
        }
    }

    /**
     * Triple-path CVTE / Vitron TV volume adjustment:
     * 1. AudioManager.adjustVolume (hits TV master audio HAL on CVTE/MStar boards!)
     * 2. Explicit STREAM_MUSIC setStreamVolume fallback if master adjust didn't change STREAM_MUSIC
     * 3. Hardware KeyEvent fallback through foreground Activity or active IME
     */
    private fun adjustTvVolume(audio: AudioManager?, delta: Int) {
        val direction = if (delta > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        val flags = AudioManager.FLAG_SHOW_UI or AudioManager.FLAG_PLAY_SOUND
        var changed = false
        if (audio != null) {
            runCatching {
                val before = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audio.adjustVolume(direction, flags)
                var after = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (after == before && max > 0) {
                    val target = (before + delta).coerceIn(0, max)
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI)
                    after = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
                changed = (after != before) || (delta > 0 && before >= max) || (delta < 0 && before <= 0)
            }
        }
        if (!changed && !TvBridgeBus.isAppInForeground) {
            TvBridgeBus.emitKeyToIme(if (delta > 0) "VOL_UP" else "VOL_DOWN")
        }
    }

    private fun toggleTvMute(audio: AudioManager?) {
        var changed = false
        if (audio != null) {
            runCatching {
                val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val wasMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC)
                    audio.adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                    val nowMuted = audio.isStreamMute(AudioManager.STREAM_MUSIC)
                    if (nowMuted != wasMuted) {
                        changed = true
                    } else {
                        // TV HAL ignored ADJUST_TOGGLE_MUTE — fallback to explicit 0 / restore!
                        if (cur > 0) {
                            lastNonZeroVolume = cur
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                            changed = true
                        } else {
                            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val restore = if (lastNonZeroVolume > 0) lastNonZeroVolume else (max / 2).coerceAtLeast(1)
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, restore.coerceIn(1, max), AudioManager.FLAG_SHOW_UI)
                            changed = true
                        }
                    }
                } else {
                    if (cur > 0) {
                        lastNonZeroVolume = cur
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                        changed = true
                    } else {
                        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        val restore = if (lastNonZeroVolume > 0) lastNonZeroVolume else (max / 2).coerceAtLeast(1)
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, restore.coerceIn(1, max), AudioManager.FLAG_SHOW_UI)
                        changed = true
                    }
                }
            }
        }
        if (!changed && !TvBridgeBus.isAppInForeground) {
            TvBridgeBus.emitKeyToIme("MUTE")
        }
    }

    private fun handleGamepadKey(btn: String, isDown: Boolean, arcadeProfile: Boolean) {
        val keyCode = if (arcadeProfile) {
            when (btn) {
                "DPAD_UP" -> KeyEvent.KEYCODE_DPAD_UP
                "DPAD_DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
                "DPAD_LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
                "DPAD_RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "A" -> KeyEvent.KEYCODE_DPAD_CENTER
                "B" -> KeyEvent.KEYCODE_BACK
                "X" -> KeyEvent.KEYCODE_SPACE
                "Y" -> KeyEvent.KEYCODE_MENU
                "L1" -> KeyEvent.KEYCODE_MEDIA_REWIND
                "R1" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                "L2" -> KeyEvent.KEYCODE_PAGE_UP
                "R2" -> KeyEvent.KEYCODE_PAGE_DOWN
                "START" -> KeyEvent.KEYCODE_ENTER
                "SELECT" -> KeyEvent.KEYCODE_TAB
                else -> return
            }
        } else {
            when (btn) {
                "DPAD_UP" -> KeyEvent.KEYCODE_DPAD_UP
                "DPAD_DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
                "DPAD_LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
                "DPAD_RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
                "A" -> KeyEvent.KEYCODE_BUTTON_A
                "B" -> KeyEvent.KEYCODE_BUTTON_B
                "X" -> KeyEvent.KEYCODE_BUTTON_X
                "Y" -> KeyEvent.KEYCODE_BUTTON_Y
                "L1" -> KeyEvent.KEYCODE_BUTTON_L1
                "R1" -> KeyEvent.KEYCODE_BUTTON_R1
                "L2" -> KeyEvent.KEYCODE_BUTTON_L2
                "R2" -> KeyEvent.KEYCODE_BUTTON_R2
                "START" -> KeyEvent.KEYCODE_BUTTON_START
                "SELECT" -> KeyEvent.KEYCODE_BUTTON_SELECT
                else -> return
            }
        }

        if (isDown) {
            TvBridgeBus.recordActivity("Gamepad", btn)
        }

        // 1. Dispatch authentic press/release to foreground Activity (BeamDeck / Web Viewer / Cast)
        val handledFg = if (TvBridgeBus.isAppInForeground) {
            TvBridgeBus.dispatchRawKeyToForegroundActivity(keyCode, isDown)
        } else false

        // 2. Dispatch authentic press/release via BeamDeck TV Keyboard InputConnection (works in games/emulators!)
        if (!handledFg) {
            val ime = TvBridgeBus.activeImeInstance
            val handledIme = if (ime != null && ime.hasActiveInputConnection()) {
                mainHandler.post { ime.handleGamepadKey(keyCode, isDown) }
                true
            } else false

            // 3. Fallback on DOWN via Accessibility for basic navigation buttons
            if (!handledIme && isDown) {
                val accKey = when (btn) {
                    "DPAD_UP", "DPAD_DOWN", "DPAD_LEFT", "DPAD_RIGHT" -> btn
                    "A", "START" -> "DPAD_CENTER"
                    "B" -> "BACK"
                    "Y" -> "MENU"
                    else -> null
                }
                if (accKey != null) {
                    TvBridgeBus.activeAccessibilityInstance?.performRemoteKey(accKey)
                }
            }
        }
    }

    private fun dispatchMediaKey(audio: AudioManager?, keyCode: Int, keyName: String) {
        if (TvBridgeBus.uiState.value.castState.active) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    TvBridgeBus.emitCastCommand(CastPlayerCommand.Control("TOGGLE_PLAY"))
                    return
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    TvBridgeBus.emitCastCommand(CastPlayerCommand.Control("NEXT"))
                    return
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    TvBridgeBus.emitCastCommand(CastPlayerCommand.Control("PREV"))
                    return
                }
            }
        }
        if (TvBridgeBus.isAppInForeground) {
            TvBridgeBus.dispatchKeyToForegroundActivity(keyName)
            return
        }
        val dispatchedToSession = runCatching {
            if (audio != null) {
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                true
            } else false
        }.getOrDefault(false)
        if (!dispatchedToSession) {
            TvBridgeBus.emitKeyToIme(keyName)
        }
    }

    private fun handleIncomingText(cmd: IncomingTextCommand, session: ClientSession? = null) {
        mainHandler.post {
            val ime = TvBridgeBus.activeImeInstance
            var typedDirectly = false

            if (cmd.mode != TextSendMode.CLIPBOARD_ONLY) {
                if (ime != null && ime.hasActiveInputConnection()) {
                    typedDirectly = ime.handleTextCommit(cmd)
                }
                if (!typedDirectly) {
                    val acc = TvBridgeBus.activeAccessibilityInstance
                    if (acc != null) {
                        typedDirectly = acc.injectText(
                            text = cmd.text,
                            clearFirst = cmd.clearFirst,
                            pressEnter = cmd.mode == TextSendMode.TYPE_AND_ENTER
                        )
                    }
                }
            }

            if (cmd.mode == TextSendMode.CLIPBOARD_ONLY || !typedDirectly) {
                runCatching {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("BeamDeck", cmd.text))
                }
            }

            val receiptMsg = when {
                cmd.mode == TextSendMode.CLIPBOARD_ONLY -> "Copied to TV clipboard."
                typedDirectly && cmd.mode == TextSendMode.TYPE_AND_ENTER -> "Typed and pressed Search/Enter on TV."
                typedDirectly -> "Typed directly into TV."
                else -> "No TV text box was active — copied to TV clipboard (click a search box on TV first)."
            }

            // Live dashboard feedback (strictly masks sensitive/password text!)
            if (cmd.sensitive) {
                TvBridgeBus.recordActivity("Keyboard", "Private text sent securely")
            } else {
                val snippet = cmd.text.replace("\n", " ").trim().let {
                    if (it.length > 28) "${it.take(28)}…" else it
                }
                val summary = when {
                    cmd.mode == TextSendMode.CLIPBOARD_ONLY -> "Copied to clipboard: \"$snippet\""
                    typedDirectly -> "Typed: \"$snippet\""
                    else -> "Copied (paste ready): \"$snippet\""
                }
                TvBridgeBus.recordActivity("Keyboard", summary)
                showToast(
                    when {
                        cmd.mode == TextSendMode.CLIPBOARD_ONLY -> "Copied to TV clipboard"
                        typedDirectly -> "Typed from phone"
                        else -> "Copied to TV clipboard — click a text box on TV"
                    }
                )
            }

            // Only push delivery receipt back on Review First / Paste / Clipboard sends (not every single Live Typing keystroke)
            if (session != null && (cmd.text.length > 1 || cmd.mode != TextSendMode.TYPE_ONLY || !typedDirectly)) {
                scope.launch {
                    session.send(JSONObject().apply {
                        put("type", "ACTION_RESULT")
                        put("ok", typedDirectly || cmd.mode == TextSendMode.CLIPBOARD_ONLY)
                        put("message", receiptMsg)
                    }.toString())
                }
            }
        }
    }

    private fun handleOpenUrl(rawUrl: String, mode: UrlOpenMode) {
        val safeUrl = UrlSafety.normalizeWebUrl(rawUrl)
        if (safeUrl == null) {
            mainHandler.post { showToast("Blocked unsafe link — only web links (http/https) are allowed.") }
            return
        }
        val isDriveVideo = com.beamdeck.app.cast.GoogleDriveResolver.isGoogleDriveUrl(safeUrl)
        val effectiveMode = if (isDriveVideo && mode == UrlOpenMode.BROWSER) UrlOpenMode.VIDEO_PLAYER else mode
        val host = runCatching { Uri.parse(safeUrl).host }.getOrNull().orEmpty().ifBlank { safeUrl.take(28) }
        TvBridgeBus.recordActivity(if (isDriveVideo) "Drive" else "Web", if (isDriveVideo) "Playing Drive video (HD/4K)" else "Opened $host")
        when (effectiveMode) {
            UrlOpenMode.CLIPBOARD -> {
                handleIncomingText(IncomingTextCommand(safeUrl, TextSendMode.CLIPBOARD_ONLY, false, false))
            }
            UrlOpenMode.VIDEO_PLAYER -> {
                launchCastPlayer(
                    listOf(
                        CastQueueEntry(
                            url = safeUrl,
                            title = if (isDriveVideo) "Google Drive Video" else (Uri.parse(safeUrl).lastPathSegment ?: "Web Video"),
                            mediaType = CastMediaType.VIDEO,
                            mimeType = "video/*",
                            fileName = if (isDriveVideo) "drive_video.mp4" else "stream",
                            fileSize = -1L
                        )
                    )
                )
            }
            UrlOpenMode.BROWSER -> {
                mainHandler.post {
                    val external = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val resolved = runCatching { packageManager.resolveActivity(external, 0) }.getOrNull()
                    val openedExternal = if (resolved != null && resolved.activityInfo.packageName != packageName) {
                        runCatching { startActivity(external); true }.getOrDefault(false)
                    } else false

                    if (!openedExternal) {
                        // Built-in TV Web Viewer fallback for old Vitron TVs missing a browser!
                        val webIntent = Intent(this, TvWebViewerActivity::class.java).apply {
                            putExtra(TvWebViewerActivity.EXTRA_URL, safeUrl)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { startActivity(webIntent) }
                    }
                }
            }
        }
    }

    private fun parseCastEntry(obj: JSONObject): CastQueueEntry? {
        val url = obj.optString("url", "")
        if (!UrlSafety.isSafeWebUrl(url)) return null
        val type = runCatching { CastMediaType.valueOf(obj.optString("mediaType", "VIDEO")) }
            .getOrDefault(CastMediaType.VIDEO)
        return CastQueueEntry(
            url = url,
            title = obj.optString("title", "Shared Media"),
            mediaType = type,
            mimeType = obj.optString("mimeType", "video/*"),
            fileName = UrlSafety.sanitizeFileName(obj.optString("fileName", "media")),
            fileSize = obj.optLong("fileSize", -1L)
        )
    }

    fun broadcastMirrorState(active: Boolean, fps: Int) {
        val msg = JSONObject().apply {
            put("type", "MIRROR_STATE")
            put("active", active)
            put("fps", fps)
        }.toString()
        broadcastToClients(msg)
    }

    private fun launchMirrorReceiver(url: String, deviceName: String, quality: String) {
        TvBridgeBus.recordActivity("Mirror", "Live screen from $deviceName")
        TvBridgeBus.updateState {
            it.copy(
                mirrorActive = true,
                mirrorUrl = url,
                mirrorDeviceName = deviceName,
                mirrorQuality = quality
            )
        }

        val intent = Intent(this, com.beamdeck.app.cast.TvScreenMirrorActivity::class.java).apply {
            putExtra(com.beamdeck.app.cast.TvScreenMirrorActivity.EXTRA_URL, url)
            putExtra(com.beamdeck.app.cast.TvScreenMirrorActivity.EXTRA_DEVICE_NAME, deviceName)
            putExtra(com.beamdeck.app.cast.TvScreenMirrorActivity.EXTRA_QUALITY, quality)
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }

        // 1. If ANY BeamDeck TV activity is foreground (Home, Cast Player, Web Viewer), launch directly from it!
        if (TvBridgeBus.startActivityFromForeground(intent)) return

        // 2. Otherwise bump pendingMirrorLaunchSeq for TvAppRoot + attempt Service launch & full-screen notification fallback
        TvBridgeBus.updateState { it.copy(pendingMirrorLaunchSeq = it.pendingMirrorLaunchSeq + 1L) }
        val serviceIntent = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        mainHandler.post {
            val started = runCatching { startActivity(serviceIntent); true }.getOrDefault(false)
            if (!started || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                postFullScreenCastNotification("Screen Mirror · $deviceName", serviceIntent)
                showToast("Screen mirror ready from $deviceName — open BeamDeck on TV if it didn't pop up")
            }
        }
    }

    private fun launchCastPlayer(entries: List<CastQueueEntry>) {
        val firstTitle = entries.firstOrNull()?.title.orEmpty().ifBlank { "Shared Media" }
        TvBridgeBus.recordActivity("Cast", "Playing: $firstTitle")
        TvBridgeBus.emitCastCommand(CastPlayerCommand.PlayQueue(entries, 0))

        val intent = Intent(this, TvCastPlayerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }

        // 1. If ANY BeamDeck TV activity is foreground (Home, Cast Player, Web Viewer), launch directly from it!
        if (TvBridgeBus.startActivityFromForeground(intent)) return

        // 2. Otherwise bump pendingCastLaunchSeq for TvAppRoot + attempt Service launch & full-screen notification fallback
        TvBridgeBus.updateState { it.copy(pendingCastLaunchSeq = it.pendingCastLaunchSeq + 1L) }
        val serviceIntent = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        mainHandler.post {
            val started = runCatching { startActivity(serviceIntent); true }.getOrDefault(false)
            if (!started || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                postFullScreenCastNotification(firstTitle, serviceIntent)
                showToast("Video ready: $firstTitle — open BeamDeck on TV if it didn't pop up")
            }
        }
    }

    private fun postFullScreenCastNotification(title: String, launchIntent: Intent) {
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val fullPi = PendingIntent.getActivity(this, 3001, launchIntent, piFlags)

        val notif = NotificationCompat.Builder(this, CHANNEL_CAST_ALERT)
            .setSmallIcon(R.drawable.ic_stat_beamdeck)
            .setContentTitle("Playing on TV: $title")
            .setContentText("Press OK to open fullscreen player")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setFullScreenIntent(fullPi, true)
            .setContentIntent(fullPi)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.notify(NOTIF_CAST_ID, notif)
    }

    private fun downloadAndPromptInstall(entry: CastQueueEntry, session: ClientSession) {
        scope.launch {
            mainHandler.post { showToast("Receiving file from phone: ${entry.fileName}") }
            val result = runCatching {
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(filesDir, "downloads")
                if (!dir.exists()) dir.mkdirs()
                val safeName = UrlSafety.sanitizeFileName(entry.fileName)
                val targetFile = File(dir, safeName)

                val conn = (URL(entry.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                }
                conn.inputStream.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            output.write(buf, 0, r)
                        }
                    }
                }
                conn.disconnect()
                targetFile
            }

            result.onSuccess { file ->
                val isApk = file.name.endsWith(".apk", ignoreCase = true) ||
                    entry.mimeType.equals("application/vnd.android.package-archive", ignoreCase = true)
                mainHandler.post {
                    if (isApk) {
                        promptApkInstall(file)
                    } else {
                        showToast("Saved to TV Downloads: ${file.name}")
                    }
                }
                session.send(JSONObject().apply {
                    put("type", "ACTION_RESULT")
                    put("ok", true)
                    put("message", if (isApk) "App sent to TV — confirm Install on your TV screen." else "File saved on TV: ${file.name}")
                }.toString())
            }.onFailure { err ->
                mainHandler.post { showToast("File transfer failed: ${err.localizedMessage ?: "error"}") }
                session.send(JSONObject().apply {
                    put("type", "ACTION_RESULT")
                    put("ok", false)
                    put("message", "Could not transfer file: ${err.localizedMessage ?: "network error"}")
                }.toString())
            }
        }
    }

    private fun promptApkInstall(apkFile: File) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val uri = FileProvider.getUriForFile(
                    this@TvCompanionService,
                    "${packageName}.fileprovider",
                    apkFile
                )
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                setDataAndType(Uri.fromFile(apkFile), "application/vnd.android.package-archive")
            }
        }
        val opened = runCatching { startActivity(intent); true }.getOrDefault(false)
        if (!opened) {
            showToast("Enable 'Install Apps Sent from Phone' in TV Tools → Setup & Fix.")
        }
    }

    private fun runSpeedTest(url: String, session: ClientSession) {
        val result = runCatching {
            val startNs = System.nanoTime()
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 15_000
            }
            var totalBytes = 0L
            val buf = ByteArray(128 * 1024)
            conn.inputStream.use { input ->
                while (true) {
                    val r = input.read(buf)
                    if (r <= 0) break
                    totalBytes += r
                }
            }
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            conn.disconnect()
            val mbps = ((totalBytes * 8.0) / (elapsedMs / 1000.0)) / 1_000_000.0
            Triple(mbps, elapsedMs, totalBytes)
        }
        result.onSuccess { (mbps, elapsedMs, _) ->
            TvBridgeBus.updateState { it.copy(lastSpeedMbps = mbps) }
            TvBridgeBus.recordActivity("Speed", "${"%.0f".format(mbps)} Mbps · ${if (mbps >= 35.0) "4K Ready" else "1080p Ready"}")
            session.send(JSONObject().apply {
                put("type", "SPEED_TEST_RESULT")
                put("ok", true)
                put("mbps", mbps)
                put("elapsedMs", elapsedMs)
            }.toString())
        }.onFailure { err ->
            session.send(JSONObject().apply {
                put("type", "SPEED_TEST_RESULT")
                put("ok", false)
                put("error", err.localizedMessage ?: "Speed check failed")
            }.toString())
        }
    }

    private fun broadcastToClients(jsonLine: String) {
        scope.launch(Dispatchers.IO) {
            clients.forEach { c ->
                if (c.authenticated) c.send(jsonLine)
            }
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("BeamDeck:TvDiscovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
        runCatching { if (keepAwakeLock?.isHeld == true) keepAwakeLock?.release() }
        multicastLock = null
        keepAwakeLock = null
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_TV_SERVICE, "BeamDeck TV Bridge", NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_CAST_ALERT, "Incoming TV Cast", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    private fun buildServiceNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pi = PendingIntent.getActivity(this, 0, openIntent, piFlags)

        return NotificationCompat.Builder(this, CHANNEL_TV_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_beamdeck)
            .setContentTitle("BeamDeck TV Ready")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
    }

    private fun showToast(message: String) {
        runCatching { Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show() }
    }

    private fun generateAuthToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private class ClientSession(val socket: Socket) {
        @Volatile var authenticated: Boolean = false
        @Volatile var phoneName: String = "Phone"
        @Volatile var remoteIp: String = socket.inetAddress?.hostAddress ?: ""
        private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))

        @Synchronized
        fun send(jsonLine: String) {
            runCatching {
                writer.write(jsonLine)
                writer.write("\n")
                writer.flush()
            }
        }

        fun close() {
            runCatching { socket.close() }
        }
    }

    companion object {
        private const val CHANNEL_TV_SERVICE = "beamdeck_tv_bridge"
        private const val CHANNEL_CAST_ALERT = "beamdeck_cast_alert"
        private const val NOTIF_ID = 1001
        private const val NOTIF_CAST_ID = 1002

        @Volatile
        var instance: TvCompanionService? = null
            private set

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(
                    context.applicationContext,
                    Intent(context.applicationContext, TvCompanionService::class.java)
                )
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, TvCompanionService::class.java)
                )
            }
        }
    }
}
