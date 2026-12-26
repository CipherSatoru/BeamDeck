package com.beamdeck.app.tv

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Global TV Remote, Visible Trackpad Cursor Overlay, and Fallback Text Injector (API 21-35 safe).
 * - Renders a clean non-touchable vermilion ring pointer on TV via TYPE_ACCESSIBILITY_OVERLAY
 *   (API 22+, requires zero extra overlay permission!) that pulses on tap and auto-hides after 4s.
 */
class BeamDeckAccessibilityService : AccessibilityService() {

    private var cursorX: Float = 640f
    private var cursorY: Float = 360f

    private val mainHandler = Handler(Looper.getMainLooper())
    private var cursorView: View? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    private val hideCursorRunnable = Runnable { hideCursor() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        TvBridgeBus.activeAccessibilityInstance = this
        val dm = resources.displayMetrics
        cursorX = dm.widthPixels / 2f
        cursorY = dm.heightPixels / 2f
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        removeCursorOverlay()
        if (TvBridgeBus.activeAccessibilityInstance === this) {
            TvBridgeBus.activeAccessibilityInstance = null
        }
        super.onDestroy()
    }

    fun performRemoteKey(keyName: String): Boolean {
        return when (keyName) {
            "BACK" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "HOME" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "MENU", "RECENTS" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "DPAD_UP" -> dispatchDpad(keyName, View.FOCUS_UP, GLOBAL_ACTION_DPAD_UP_COMPAT)
            "DPAD_DOWN" -> dispatchDpad(keyName, View.FOCUS_DOWN, GLOBAL_ACTION_DPAD_DOWN_COMPAT)
            "DPAD_LEFT" -> dispatchDpad(keyName, View.FOCUS_LEFT, GLOBAL_ACTION_DPAD_LEFT_COMPAT)
            "DPAD_RIGHT" -> dispatchDpad(keyName, View.FOCUS_RIGHT, GLOBAL_ACTION_DPAD_RIGHT_COMPAT)
            "DPAD_CENTER", "ENTER" -> dispatchCenter()
            else -> false
        }
    }

    private fun dispatchDpad(keyName: String, focusDirection: Int, api33GlobalAction: Int): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (performGlobalAction(api33GlobalAction)) return true
        }
        val ime = TvBridgeBus.activeImeInstance
        if (ime != null && ime.hasActiveInputConnection()) {
            if (ime.handleKeyEvent(keyName)) return true
        }
        val root = rootInActiveWindow ?: return false
        val current = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
            ?: findFirstFocusable(root)

        if (current != null) {
            val next = current.focusSearch(focusDirection)
            if (next != null && next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)) {
                return true
            }
        }
        if (focusDirection == View.FOCUS_DOWN || focusDirection == View.FOCUS_RIGHT) {
            return findScrollable(root)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true
        }
        if (focusDirection == View.FOCUS_UP || focusDirection == View.FOCUS_LEFT) {
            return findScrollable(root)?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true
        }
        return false
    }

    private fun dispatchCenter(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (performGlobalAction(GLOBAL_ACTION_DPAD_CENTER_COMPAT)) return true
        }
        val root = rootInActiveWindow ?: return false
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        if (focused != null) {
            var node: AccessibilityNodeInfo? = focused
            while (node != null) {
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return true
                }
                node = node.parent
            }
        }
        return false
    }

    fun injectText(text: String, clearFirst: Boolean, pressEnter: Boolean): Boolean {
        val root = rootInActiveWindow ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
            ?: return false

        val applied = if (clearFirst) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } else {
            val pasted = runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("BeamDeck", text))
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }.getOrDefault(false)

            if (pasted) {
                true
            } else {
                val existing = if (target.isPassword) "" else target.text?.toString().orEmpty()
                val combined = existing + text
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, combined)
                }
                target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
        }

        if (applied && pressEnter && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return applied
    }

    fun handleTouchMove(dx: Float, dy: Float) {
        val dm = resources.displayMetrics
        cursorX = (cursorX + dx * 1.8f).coerceIn(16f, (dm.widthPixels - 16).coerceAtLeast(32).toFloat())
        cursorY = (cursorY + dy * 1.8f).coerceIn(16f, (dm.heightPixels - 16).coerceAtLeast(32).toFloat())
        mainHandler.post { showOrMoveCursor(pulse = false) }
    }

    fun handleTouchClick(): Boolean {
        mainHandler.post { showOrMoveCursor(pulse = true) }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return dispatchCenter()
        }
        return runCatching {
            val path = Path().apply { moveTo(cursorX, cursorY) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 45L)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }.getOrDefault(false)
    }

    fun handleTouchScroll(dy: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return if (dy > 0) performRemoteKey("DPAD_DOWN") else performRemoteKey("DPAD_UP")
        }
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val startY = dm.heightPixels * 0.55f
        val delta = (dy * 3f).coerceIn(-350f, 350f)
        val endY = (startY - delta).coerceIn(80f, dm.heightPixels - 80f)
        return runCatching {
            val path = Path().apply {
                moveTo(cx, startY)
                lineTo(cx, endY)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 180L)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }.getOrDefault(false)
    }

    private fun showOrMoveCursor(pulse: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP_MR1) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val density = resources.displayMetrics.density
        val sizePx = (26 * density).toInt()
        val half = sizePx / 2

        runCatching {
            if (cursorView == null) {
                val dot = View(this).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#E86A33"))
                        setStroke((2.5f * density).toInt(), Color.parseColor("#F4F2EC"))
                    }
                }
                val params = WindowManager.LayoutParams(
                    sizePx,
                    sizePx,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    x = (cursorX - half).toInt()
                    y = (cursorY - half).toInt()
                }
                wm.addView(dot, params)
                cursorView = dot
                cursorParams = params
            } else {
                val view = cursorView!!
                val params = cursorParams!!
                view.visibility = View.VISIBLE
                params.x = (cursorX - half).toInt()
                params.y = (cursorY - half).toInt()
                wm.updateViewLayout(view, params)
                if (pulse) {
                    view.animate().scaleX(1.35f).scaleY(1.35f).setDuration(90).withEndAction {
                        view.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
                    }.start()
                }
            }
            mainHandler.removeCallbacks(hideCursorRunnable)
            mainHandler.postDelayed(hideCursorRunnable, 4_000L)
        }
    }

    private fun hideCursor() {
        runCatching { cursorView?.visibility = View.GONE }
    }

    private fun removeCursorOverlay() {
        val view = cursorView ?: return
        cursorView = null
        cursorParams = null
        runCatching {
            val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.removeViewImmediate(view)
        }
    }

    private fun findFirstFocusable(node: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 16) return null
        if (node.isFocusable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstFocusable(child, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 16) return null
        if (node.isEditable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstEditable(child, depth + 1)
            if (found != null) return found
        }
        return null
    }

    private fun findScrollable(node: AccessibilityNodeInfo, depth: Int = 0): AccessibilityNodeInfo? {
        if (depth > 16) return null
        if (node.isScrollable && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findScrollable(child, depth + 1)
            if (found != null) return found
        }
        return null
    }

    companion object {
        private const val GLOBAL_ACTION_DPAD_UP_COMPAT = 16
        private const val GLOBAL_ACTION_DPAD_DOWN_COMPAT = 17
        private const val GLOBAL_ACTION_DPAD_LEFT_COMPAT = 18
        private const val GLOBAL_ACTION_DPAD_RIGHT_COMPAT = 19
        private const val GLOBAL_ACTION_DPAD_CENTER_COMPAT = 20
    }
}
