package com.beamdeck.app.tv

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import com.beamdeck.app.net.TextSendMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * BeamDeck TV Virtual Keyboard & Remote/Gamepad Input Bridge (InputMethodService).
 * - Never hijacks landscape TV screens (onEvaluateFullscreenMode = false)
 * - Uses instant single-char commit for Live Typing, and smooth character-by-character burst typing
 *   for Review First / Paste so quirky TV apps (YouTube TV, Opera Browser, Play Store, Vitron search bars)
 *   that ignore bulk multi-char commitText accept 100% of pasted text reliably!
 * - Handles Back, Home, Menu, Volume, Media, D-Pad, and full press/release Gamepad KeyEvents
 *   so remote and gaming pad controls work even on Vitron TVs without Accessibility Service!
 */
class BeamDeckImeService : InputMethodService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var typingJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        TvBridgeBus.activeImeInstance = this

        scope.launch {
            TvBridgeBus.imeTextEvents.collect { cmd ->
                handleTextCommit(cmd)
            }
        }
        scope.launch {
            TvBridgeBus.imeKeyEvents.collect { keyName ->
                handleKeyEvent(keyName)
            }
        }
    }

    override fun onDestroy() {
        if (TvBridgeBus.activeImeInstance === this) {
            TvBridgeBus.activeImeInstance = null
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        val density = resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padV = (14 * density).toInt()

        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#16181D"))
            setPadding(padH, padV, padH, padV)

            val dot = View(context).apply {
                setBackgroundColor(Color.parseColor("#E86A33"))
                layoutParams = LinearLayout.LayoutParams(
                    (10 * density).toInt(),
                    (10 * density).toInt()
                ).apply { rightMargin = (14 * density).toInt() }
            }
            addView(dot)

            val label = TextView(context).apply {
                text = "BeamDeck Keyboard active — type, paste, or use remote from your phone"
                setTextColor(Color.parseColor("#F4F2EC"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            }
            addView(label)
        }
    }

    fun hasActiveInputConnection(): Boolean = currentInputConnection != null

    fun readClipboardIfPossible(): String? = runCatching {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
    }.getOrNull()

    fun handleTextCommit(cmd: IncomingTextCommand): Boolean {
        val initialIc = currentInputConnection ?: return false

        // Fast path for single-character Live Typing (zero delay!)
        if (!cmd.clearFirst && cmd.mode == TextSendMode.TYPE_ONLY && cmd.text.length == 1) {
            initialIc.finishComposingText()
            initialIc.commitText(cmd.text, 1)
            return true
        }

        // Batch / Review First / Paste path: type smoothly in character bursts so YouTube TV,
        // Opera Browser, and Android TV WebViews accept 100% of pasted text just like Live Typing!
        typingJob?.cancel()
        typingJob = scope.launch {
            val ic = currentInputConnection ?: return@launch
            ic.finishComposingText()

            if (cmd.clearFirst) {
                ic.performContextMenuAction(android.R.id.selectAll)
                delay(20L)
                ic.commitText("", 1)
                delay(20L)
            }

            if (cmd.mode != TextSendMode.CLIPBOARD_ONLY && cmd.text.isNotEmpty()) {
                val text = cmd.text
                if (text.length <= 140) {
                    // 1-char cadence (10ms) — indistinguishable from Live Typing to every TV app!
                    for (ch in text) {
                        val liveIc = currentInputConnection ?: break
                        if (ch == '\n') {
                            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
                        } else {
                            liveIc.commitText(ch.toString(), 1)
                        }
                        delay(10L)
                    }
                } else {
                    // Long paragraph paste: 8-char bursts every 12ms
                    var offset = 0
                    while (offset < text.length) {
                        val liveIc = currentInputConnection ?: break
                        val end = minOf(offset + 8, text.length)
                        liveIc.commitText(text.substring(offset, end), 1)
                        offset = end
                        delay(12L)
                    }
                }
            }

            if (cmd.mode == TextSendMode.TYPE_AND_ENTER) {
                delay(90L)
                triggerEditorActionOrEnter()
            }
        }
        return true
    }

    fun handleKeyEvent(keyName: String): Boolean {
        val ic = currentInputConnection
        return when (keyName) {
            "BACKSPACE" -> {
                if (ic == null) return false
                val selected = ic.getSelectedText(0)
                if (!selected.isNullOrEmpty()) {
                    ic.commitText("", 1)
                } else {
                    ic.deleteSurroundingText(1, 0)
                }
                true
            }
            "CLEAR" -> {
                if (ic == null) return false
                ic.performContextMenuAction(android.R.id.selectAll)
                ic.commitText("", 1)
                true
            }
            "SPACE" -> {
                if (ic == null) return false
                ic.commitText(" ", 1)
                true
            }
            "ENTER" -> {
                if (ic == null) return false
                triggerEditorActionOrEnter()
                true
            }
            "DPAD_UP" -> sendKey(KeyEvent.KEYCODE_DPAD_UP)
            "DPAD_DOWN" -> sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
            "DPAD_LEFT" -> sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
            "DPAD_RIGHT" -> sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
            "DPAD_CENTER" -> sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
            "BACK" -> {
                val sent = sendKey(KeyEvent.KEYCODE_BACK)
                runCatching { requestHideSelf(0) }
                sent
            }
            "HOME" -> {
                val sent = sendKey(KeyEvent.KEYCODE_HOME)
                runCatching {
                    startActivity(
                        Intent(Intent.ACTION_MAIN)
                            .addCategory(Intent.CATEGORY_HOME)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
                sent
            }
            "MENU" -> sendKey(KeyEvent.KEYCODE_MENU)
            "VOL_UP" -> sendKey(KeyEvent.KEYCODE_VOLUME_UP)
            "VOL_DOWN" -> sendKey(KeyEvent.KEYCODE_VOLUME_DOWN)
            "MUTE" -> sendKey(KeyEvent.KEYCODE_VOLUME_MUTE)
            "MEDIA_PLAY_PAUSE" -> sendKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "MEDIA_NEXT" -> sendKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            "MEDIA_PREV" -> sendKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "SEARCH" -> sendKey(KeyEvent.KEYCODE_SEARCH)
            else -> false
        }
    }

    /**
     * Dispatches authentic press (ACTION_DOWN) or release (ACTION_UP) Gamepad events via InputConnection
     * so games and emulators receive continuous directional holds and multi-button presses.
     */
    fun handleGamepadKey(keyCode: Int, isDown: Boolean): Boolean {
        val ic = currentInputConnection ?: return false
        val action = if (isDown) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        val now = SystemClock.uptimeMillis()
        val ev = KeyEvent(
            now, now, action, keyCode, 0, 0, -1, 0, 0,
            InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD or InputDevice.SOURCE_KEYBOARD
        )
        return runCatching { ic.sendKeyEvent(ev) }.getOrDefault(false)
    }

    private fun triggerEditorActionOrEnter() {
        val ic = currentInputConnection ?: return
        val editorInfo = currentInputEditorInfo
        val action = (editorInfo?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val handled = when (action) {
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_NEXT -> ic.performEditorAction(action)
            else -> false
        }
        if (!handled) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun sendKey(keyCode: Int): Boolean {
        val ic = currentInputConnection ?: return false
        val downOk = ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        val upOk = ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        return downOk || upOk
    }
}
