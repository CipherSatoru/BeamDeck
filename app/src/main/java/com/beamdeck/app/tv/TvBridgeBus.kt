package com.beamdeck.app.tv

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import com.beamdeck.app.net.CastMediaType
import com.beamdeck.app.net.CastPlaybackState
import com.beamdeck.app.net.TextSendMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

data class IncomingTextCommand(
    val text: String,
    val mode: TextSendMode,
    val clearFirst: Boolean,
    val sensitive: Boolean
)

data class CastQueueEntry(
    val url: String,
    val title: String,
    val mediaType: CastMediaType,
    val mimeType: String,
    val fileName: String,
    val fileSize: Long
)

sealed class CastPlayerCommand {
    data class PlayQueue(val entries: List<CastQueueEntry>, val startIndex: Int = 0) : CastPlayerCommand()
    data class Enqueue(val entry: CastQueueEntry) : CastPlayerCommand()
    data class Control(val action: String, val positionMs: Long = 0L, val floatValue: Float = 0f, val stringValue: String = "") : CastPlayerCommand()
}

data class TvActivityEvent(
    val id: Long,
    val category: String, // "Phone", "Remote", "Gamepad", "Keyboard", "Cast", "Web", "Speed"
    val summary: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class TvLiveUiState(
    val serverRunning: Boolean = false,
    val tcpPort: Int = 48722,
    val connectedPhoneName: String? = null,
    val connectedPhoneIp: String? = null,
    val lastToastMessage: String? = null,
    val lastActivityPulseMs: Long = 0L,
    val recentEvents: List<TvActivityEvent> = emptyList(),
    val lastSpeedMbps: Double? = null,
    val pendingCastLaunchSeq: Long = 0L,
    val pendingMirrorLaunchSeq: Long = 0L,
    val mirrorActive: Boolean = false,
    val mirrorUrl: String? = null,
    val mirrorDeviceName: String = "",
    val mirrorQuality: String = "720p",
    val sleepMinutesRemaining: Int = 0,
    val dimmerLevel: Float = 0f,
    val warmFilter: Boolean = true,
    val keepAwake: Boolean = false,
    val castState: CastPlaybackState = CastPlaybackState()
)

/**
 * Single-process reactive event bus connecting TvCompanionService, BeamDeckImeService,
 * BeamDeckAccessibilityService, TvCastPlayerActivity, TvScreenMirrorActivity, and Compose TV UI.
 * Includes direct zero-permission foreground Activity KeyEvent, Back, Home, and Gamepad dispatch
 * so Phone Remote & Gamepad work reliably even on stripped Vitron TVs without Accessibility!
 */
object TvBridgeBus {
    private val _uiState = MutableStateFlow(TvLiveUiState())
    val uiState: StateFlow<TvLiveUiState> = _uiState.asStateFlow()

    private val _imeTextEvents = MutableSharedFlow<IncomingTextCommand>(extraBufferCapacity = 32)
    val imeTextEvents: SharedFlow<IncomingTextCommand> = _imeTextEvents.asSharedFlow()

    private val _imeKeyEvents = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val imeKeyEvents: SharedFlow<String> = _imeKeyEvents.asSharedFlow()

    private val _castCommands = MutableSharedFlow<CastPlayerCommand>(extraBufferCapacity = 16)
    val castCommands: SharedFlow<CastPlayerCommand> = _castCommands.asSharedFlow()

    private val _mirrorStopEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    val mirrorStopEvents: SharedFlow<Unit> = _mirrorStopEvents.asSharedFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val eventIdGen = AtomicLong(1L)

    fun emitMirrorStop() {
        _mirrorStopEvents.tryEmit(Unit)
    }

    @Volatile
    private var foregroundActivityRef: WeakReference<Activity>? = null

    @Volatile
    var activeImeInstance: BeamDeckImeService? = null

    @Volatile
    var activeAccessibilityInstance: BeamDeckAccessibilityService? = null

    @Volatile
    var isAppInForeground: Boolean = false

    @Volatile
    var latestCastQueue: List<CastQueueEntry> = emptyList()

    fun setForegroundActivity(activity: Activity?) {
        foregroundActivityRef = activity?.let { WeakReference(it) }
        isAppInForeground = activity != null
    }

    fun clearForegroundActivity(activity: Activity) {
        if (foregroundActivityRef?.get() === activity) {
            foregroundActivityRef = null
            isAppInForeground = false
        }
    }

    /**
     * Launches an Activity directly from the currently foregrounded BeamDeck Activity context
     * (100% exempt from Android 10+ background activity launch restrictions).
     */
    fun startActivityFromForeground(intent: Intent): Boolean {
        val act = foregroundActivityRef?.get() ?: return false
        if (act.isFinishing || act.isDestroyed) return false
        mainHandler.post {
            runCatching { act.startActivity(intent) }
        }
        return true
    }

    /**
     * Launches TV Home directly from the foreground Activity context (exempt from Android 10+ BAL!).
     */
    fun launchHomeFromForegroundActivity(): Boolean {
        return startActivityFromForeground(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Dispatches a hardware KeyEvent tap directly to our foreground TV Activity Window
     * (zero Accessibility permission required!).
     */
    fun dispatchKeyToForegroundActivity(keyName: String): Boolean {
        val act = foregroundActivityRef?.get() ?: return false
        if (act.isFinishing || act.isDestroyed) return false
        if (keyName == "BACK") {
            mainHandler.post {
                runCatching {
                    val downHandled = act.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                    val upHandled = act.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
                    if (!downHandled && !upHandled && act is ComponentActivity) {
                        act.onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
            return true
        }
        val keyCode = when (keyName) {
            "DPAD_UP" -> KeyEvent.KEYCODE_DPAD_UP
            "DPAD_DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
            "DPAD_LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
            "DPAD_RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "DPAD_CENTER", "ENTER" -> KeyEvent.KEYCODE_DPAD_CENTER
            "MENU" -> KeyEvent.KEYCODE_MENU
            "MEDIA_PLAY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "MEDIA_NEXT" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "MEDIA_PREV" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "VOL_UP" -> KeyEvent.KEYCODE_VOLUME_UP
            "VOL_DOWN" -> KeyEvent.KEYCODE_VOLUME_DOWN
            "MUTE" -> KeyEvent.KEYCODE_VOLUME_MUTE
            "SEARCH" -> KeyEvent.KEYCODE_SEARCH
            else -> return false
        }
        mainHandler.post {
            runCatching {
                act.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                act.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            }
        }
        return true
    }

    /**
     * Dispatches a raw press (ACTION_DOWN) or release (ACTION_UP) KeyEvent (used by Gamepad hold-to-move/fire).
     */
    fun dispatchRawKeyToForegroundActivity(keyCode: Int, isDown: Boolean): Boolean {
        val act = foregroundActivityRef?.get() ?: return false
        if (act.isFinishing || act.isDestroyed) return false
        val action = if (isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        val now = SystemClock.uptimeMillis()
        val ev = KeyEvent(
            now, now, action, keyCode, 0, 0, -1, 0, 0,
            InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD or InputDevice.SOURCE_KEYBOARD
        )
        mainHandler.post {
            runCatching {
                if (keyCode == KeyEvent.KEYCODE_BACK && !isDown) {
                    val handled = act.dispatchKeyEvent(ev)
                    if (!handled && act is ComponentActivity) {
                        act.onBackPressedDispatcher.onBackPressed()
                    }
                } else {
                    act.dispatchKeyEvent(ev)
                }
            }
        }
        return true
    }

    fun recordActivity(category: String, summary: String) {
        val now = System.currentTimeMillis()
        val ev = TvActivityEvent(
            id = eventIdGen.getAndIncrement(),
            category = category,
            summary = summary,
            timestampMs = now
        )
        updateState { st ->
            st.copy(
                lastActivityPulseMs = now,
                lastToastMessage = "$category · $summary",
                recentEvents = (listOf(ev) + st.recentEvents).take(8)
            )
        }
    }

    fun updateState(transform: (TvLiveUiState) -> TvLiveUiState) {
        _uiState.value = transform(_uiState.value)
    }

    fun emitTextToIme(cmd: IncomingTextCommand): Boolean = _imeTextEvents.tryEmit(cmd)

    fun emitKeyToIme(keyName: String): Boolean = _imeKeyEvents.tryEmit(keyName)

    fun emitCastCommand(cmd: CastPlayerCommand) {
        when (cmd) {
            is CastPlayerCommand.PlayQueue -> latestCastQueue = cmd.entries
            is CastPlayerCommand.Enqueue -> latestCastQueue = latestCastQueue + cmd.entry
            else -> Unit
        }
        _castCommands.tryEmit(cmd)
    }
}
