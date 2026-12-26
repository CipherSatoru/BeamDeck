package com.beamdeck.app.net

import android.content.Context
import android.os.Build
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.core.SavedTv
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket

enum class ConnectionPhase {
    DISCONNECTED, CONNECTING, CONNECTED, AUTH_ERROR
}

data class SpeedTestOutcome(
    val running: Boolean = false,
    val mbps: Double? = null,
    val error: String? = null
)

data class RomScreenItem(
    val packageName: String,
    val className: String,
    val label: String,
    val category: String
)

data class PhoneClientState(
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val tvIp: String = "",
    val tvPort: Int = BeamDeckPorts.TCP_CONTROL_DEFAULT,
    val tvName: String = "",
    val authError: String? = null,
    val usedSavedToken: Boolean = false,
    val tvStatus: TvStatusSnapshot = TvStatusSnapshot(),
    val castState: CastPlaybackState = CastPlaybackState(),
    val tvApps: List<TvAppInfo> = emptyList(),
    val discoveredRomScreens: List<RomScreenItem> = emptyList(),
    val tvMirrorActive: Boolean = false,
    val tvMirrorFps: Int = 0,
    val lastPulledClipboard: String? = null,
    val clipboardPullSeq: Int = 0,
    val lastFeedbackMessage: String? = null,
    val lastFeedbackIsError: Boolean = false,
    val feedbackSeq: Int = 0,
    val speedTest: SpeedTestOutcome = SpeedTestOutcome()
)

/**
 * Low-latency TCP JSON-Lines client running on the Phone to control the paired TV.
 */
class PhoneControlClient(
    private val context: Context,
    private val prefs: PrefsStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(PhoneClientState())
    val state: StateFlow<PhoneClientState> = _state.asStateFlow()

    @Volatile private var socket: Socket? = null
    @Volatile private var writer: BufferedWriter? = null
    private var readerJob: Job? = null
    private var heartbeatJob: Job? = null

    fun connect(ip: String, port: Int, nameHint: String, pin: String = "", authToken: String = "") {
        disconnect(clearError = true)
        _state.value = _state.value.copy(
            phase = ConnectionPhase.CONNECTING,
            tvIp = ip,
            tvPort = port,
            tvName = nameHint.ifBlank { ip },
            authError = null,
            usedSavedToken = authToken.isNotBlank() && pin.isBlank()
        )

        readerJob = scope.launch {
            try {
                val sock = Socket().apply {
                    tcpNoDelay = true
                    keepAlive = true
                    connect(InetSocketAddress(ip, port), 4_500)
                    soTimeout = 15_000
                }
                socket = sock
                writer = BufferedWriter(OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8))

                // Send AUTH immediately
                val phoneName = "${Build.BRAND.replaceFirstChar { it.uppercase() }} ${Build.MODEL}".trim()
                sendRaw(JSONObject().apply {
                    put("type", "AUTH")
                    put("phoneName", phoneName)
                    if (authToken.isNotBlank()) put("authToken", authToken)
                    if (pin.isNotBlank()) put("pin", pin)
                }.toString())

                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                while (isActive && !sock.isClosed) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val obj = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    handleServerMessage(obj, ip, port)
                }
            } catch (t: Throwable) {
                if (_state.value.phase != ConnectionPhase.AUTH_ERROR) {
                    _state.value = _state.value.copy(
                        phase = ConnectionPhase.DISCONNECTED,
                        authError = "Could not reach TV at $ip. Make sure BeamDeck is open on your TV and both are on the same Wi-Fi."
                    )
                }
            } finally {
                heartbeatJob?.cancel()
                runCatching { socket?.close() }
                socket = null
                writer = null
                if (_state.value.phase == ConnectionPhase.CONNECTED) {
                    _state.value = _state.value.copy(phase = ConnectionPhase.DISCONNECTED)
                }
            }
        }
    }

    fun disconnect(clearError: Boolean = true) {
        heartbeatJob?.cancel()
        readerJob?.cancel()
        runCatching { socket?.close() }
        socket = null
        writer = null
        _state.value = _state.value.copy(
            phase = ConnectionPhase.DISCONNECTED,
            authError = if (clearError) null else _state.value.authError,
            castState = CastPlaybackState(),
            tvMirrorActive = false,
            tvMirrorFps = 0
        )
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && _state.value.phase == ConnectionPhase.CONNECTED) {
                delay(4_000L)
                sendRaw(JSONObject().put("type", "PING").toString())
            }
        }
    }

    private fun handleServerMessage(obj: JSONObject, ip: String, port: Int) {
        when (obj.optString("type")) {
            "AUTH_OK" -> {
                val issuedToken = obj.optString("authToken")
                val status = obj.optJSONObject("status")?.let { ProtocolJson.decodeStatus(it) }
                    ?: TvStatusSnapshot(tvName = _state.value.tvName)
                val castState = obj.optJSONObject("castState")?.let { ProtocolJson.decodeCastState(it) }
                    ?: CastPlaybackState()

                prefs.saveTv(
                    SavedTv(
                        ip = ip,
                        port = port,
                        name = status.tvName.ifBlank { _state.value.tvName },
                        authToken = issuedToken,
                        isVitronTv = status.isVitronTv
                    )
                )

                _state.value = _state.value.copy(
                    phase = ConnectionPhase.CONNECTED,
                    tvName = status.tvName.ifBlank { _state.value.tvName },
                    tvStatus = status,
                    castState = castState,
                    authError = null,
                    usedSavedToken = false
                )
                startHeartbeat()
                requestTvApps()
            }

            "AUTH_ERR" -> {
                val reason = obj.optString("reason", "Wrong pairing code.")
                _state.value = _state.value.copy(
                    phase = ConnectionPhase.AUTH_ERROR,
                    authError = reason
                )
                runCatching { socket?.close() }
            }

            "STATUS" -> {
                val status = obj.optJSONObject("status")?.let { ProtocolJson.decodeStatus(it) } ?: return
                _state.value = _state.value.copy(
                    tvName = status.tvName.ifBlank { _state.value.tvName },
                    tvStatus = status
                )
            }

            "CAST_STATE" -> {
                val cs = obj.optJSONObject("state")?.let { ProtocolJson.decodeCastState(it) } ?: return
                _state.value = _state.value.copy(castState = cs)
            }

            "APPS_LIST" -> {
                val arr = obj.optJSONArray("apps") ?: return
                _state.value = _state.value.copy(tvApps = ProtocolJson.decodeAppsList(arr))
            }

            "CLIPBOARD_DATA" -> {
                val text = obj.optString("text", "")
                val available = obj.optBoolean("available", false)
                val hint = obj.optString("hint", "")
                val cur = _state.value
                _state.value = cur.copy(
                    lastPulledClipboard = if (available) text else null,
                    clipboardPullSeq = cur.clipboardPullSeq + 1,
                    lastFeedbackMessage = if (available) "Pulled text from TV clipboard" else hint.ifBlank { "TV clipboard is empty" },
                    lastFeedbackIsError = !available,
                    feedbackSeq = cur.feedbackSeq + 1
                )
            }

            "ACTION_RESULT" -> {
                val msg = obj.optString("message", "")
                val ok = obj.optBoolean("ok", true)
                if (msg.isNotBlank()) {
                    val cur = _state.value
                    _state.value = cur.copy(
                        lastFeedbackMessage = msg,
                        lastFeedbackIsError = !ok,
                        feedbackSeq = cur.feedbackSeq + 1
                    )
                }
            }

            "ROM_SCREENS_LIST" -> {
                val arr = obj.optJSONArray("screens") ?: return
                val list = (0 until arr.length()).mapNotNull { i ->
                    runCatching {
                        val o = arr.getJSONObject(i)
                        RomScreenItem(
                            packageName = o.getString("pkg"),
                            className = o.getString("cls"),
                            label = o.getString("label"),
                            category = o.optString("cat", "Settings")
                        )
                    }.getOrNull()
                }
                _state.value = _state.value.copy(discoveredRomScreens = list)
            }

            "SPEED_TEST_RESULT" -> {
                val ok = obj.optBoolean("ok", false)
                _state.value = _state.value.copy(
                    speedTest = if (ok) {
                        SpeedTestOutcome(running = false, mbps = obj.optDouble("mbps", 0.0))
                    } else {
                        SpeedTestOutcome(running = false, error = obj.optString("error", "Test failed"))
                    }
                )
            }

            "MIRROR_STATE" -> {
                val active = obj.optBoolean("active", false)
                val fps = obj.optInt("fps", 0)
                val wasActive = _state.value.tvMirrorActive
                _state.value = _state.value.copy(
                    tvMirrorActive = active,
                    tvMirrorFps = if (active) fps else 0
                )
                if (wasActive && !active && com.beamdeck.app.cast.ScreenMirrorBus.isActive) {
                    com.beamdeck.app.cast.PhoneScreenMirrorService.stop(context, notifyTv = false)
                }
            }
        }
    }

    /**
     * Exact IPv4 address of the phone's network interface connected to the TV
     * (works identically on home Wi-Fi, mobile hotspot swlan0/ap0, and Ethernet!).
     */
    fun localIpForConnectedTv(): String? = runCatching {
        socket?.localAddress?.hostAddress?.takeIf { it.isNotBlank() && it != "0.0.0.0" && !it.startsWith("127.") }
    }.getOrNull()

    fun sendKey(keyName: String) {
        sendAsync(JSONObject().apply {
            put("type", "KEY_EVENT")
            put("key", keyName)
        })
    }

    fun sendGamepadKey(button: String, isDown: Boolean, arcadeProfile: Boolean = false) {
        sendAsync(JSONObject().apply {
            put("type", "GAMEPAD_KEY")
            put("btn", button)
            put("action", if (isDown) "DOWN" else "UP")
            put("profile", if (arcadeProfile) "ARCADE" else "GAMEPAD")
        })
    }

    fun sendText(text: String, mode: TextSendMode, clearFirst: Boolean = false, sensitive: Boolean = false) {
        sendAsync(JSONObject().apply {
            put("type", "TEXT_COMMIT")
            put("text", text)
            put("mode", mode.name)
            put("clearFirst", clearFirst)
            put("sensitive", sensitive)
        })
    }

    fun pullTvClipboard() {
        sendAsync(JSONObject().put("type", "CLIPBOARD_PULL"))
    }

    fun sendOpenUrl(url: String, mode: UrlOpenMode) {
        sendAsync(JSONObject().apply {
            put("type", "OPEN_URL")
            put("url", url)
            put("openMode", mode.name)
        })
    }

    fun sendTouchMove(dx: Float, dy: Float) {
        sendAsync(JSONObject().apply {
            put("type", "TOUCH_MOVE")
            put("dx", dx.toDouble())
            put("dy", dy.toDouble())
        })
    }

    fun sendTouchClick() {
        sendAsync(JSONObject().put("type", "TOUCH_CLICK"))
    }

    fun sendTouchScroll(dy: Float) {
        sendAsync(JSONObject().apply {
            put("type", "TOUCH_SCROLL")
            put("dy", dy.toDouble())
        })
    }

    fun sendCastStart(
        url: String,
        title: String,
        mediaType: CastMediaType,
        mimeType: String,
        fileName: String,
        fileSize: Long = -1L,
        enqueueOnly: Boolean = false
    ) {
        sendAsync(JSONObject().apply {
            put("type", if (enqueueOnly) "CAST_QUEUE_ADD" else "CAST_START")
            put("url", url)
            put("title", title)
            put("mediaType", mediaType.name)
            put("mimeType", mimeType)
            put("fileName", fileName)
            put("fileSize", fileSize)
        })
    }

    fun sendCastControl(action: String, positionMs: Long = 0L, valueStr: String = "") {
        sendAsync(JSONObject().apply {
            put("type", "CAST_CONTROL")
            put("action", action)
            put("positionMs", positionMs)
            if (valueStr.isNotEmpty()) put("valueStr", valueStr)
        })
    }

    fun sendCastQuality(quality: String) {
        sendCastControl("SET_QUALITY", valueStr = quality)
    }

    fun sendCastBufferMode(mode: String) {
        sendCastControl("SET_BUFFER_MODE", valueStr = mode)
    }

    fun sendMirrorStart(url: String, deviceName: String, qualityLabel: String) {
        sendAsync(JSONObject().apply {
            put("type", "MIRROR_START")
            put("url", url)
            put("deviceName", deviceName)
            put("quality", qualityLabel)
        })
    }

    fun sendMirrorStop() {
        sendAsync(JSONObject().put("type", "MIRROR_STOP"))
    }

    fun requestTvApps() {
        sendAsync(JSONObject().put("type", "LIST_APPS"))
    }

    fun launchTvApp(packageName: String) {
        sendAsync(JSONObject().apply {
            put("type", "LAUNCH_APP")
            put("pkg", packageName)
        })
    }

    fun requestSpeedTest(speedTestUrl: String) {
        _state.value = _state.value.copy(speedTest = SpeedTestOutcome(running = true))
        sendAsync(JSONObject().apply {
            put("type", "SPEED_TEST")
            put("url", speedTestUrl)
        })
    }

    fun sendVitronAction(action: String, extras: Map<String, Any> = emptyMap()) {
        sendAsync(JSONObject().apply {
            put("type", "VITRON_ACTION")
            put("action", action)
            extras.forEach { (k, v) -> put(k, v) }
        })
    }

    fun requestVitronRomScan() {
        sendAsync(JSONObject().put("type", "VITRON_SCAN_ROM"))
    }

    fun launchVitronRomScreen(packageName: String, className: String) {
        sendAsync(JSONObject().apply {
            put("type", "VITRON_LAUNCH_ACTIVITY")
            put("pkg", packageName)
            put("cls", className)
        })
    }

    fun clearFeedback() {
        _state.value = _state.value.copy(lastFeedbackMessage = null)
    }

    private fun sendAsync(obj: JSONObject) {
        scope.launch { sendRaw(obj.toString()) }
    }

    @Synchronized
    private fun sendRaw(line: String) {
        runCatching {
            writer?.apply {
                write(line)
                write("\n")
                flush()
            }
        }
    }
}
