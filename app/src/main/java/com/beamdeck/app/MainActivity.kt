package com.beamdeck.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.beamdeck.app.core.DeviceDetector
import com.beamdeck.app.core.DeviceModeOverride
import com.beamdeck.app.core.ThemeMode
import com.beamdeck.app.net.UrlSafety
import com.beamdeck.app.tv.TvBridgeBus
import com.beamdeck.app.tv.TvCompanionService
import com.beamdeck.app.ui.phone.IncomingSharePayload
import com.beamdeck.app.ui.phone.PhoneAppRoot
import com.beamdeck.app.ui.theme.BeamDeckTheme
import com.beamdeck.app.ui.tv.TvAppRoot

/**
 * Universal Entry Point:
 * - Automatically detects Phone vs Android TV
 * - Routes Android Share Sheet intents (Browser Tabs/Links, Selected Text, Videos, Photos, Audio, APKs)
 *   directly into the Phone Controller flow.
 */
class MainActivity : ComponentActivity() {

    private var isTvModeState by mutableStateOf(false)
    private var themeModeState by mutableStateOf(ThemeMode.SYSTEM)
    private var incomingShareState by mutableStateOf<IncomingSharePayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = BeamDeckApp.instance.prefs
        isTvModeState = DeviceDetector.isTvMode(this, prefs)
        themeModeState = prefs.themeMode
        parseShareIntent(intent)

        setContent {
            // TV defaults to cinema dark when ThemeMode is SYSTEM; users can explicitly choose Light or Dark anytime
            val effectiveTheme = if (isTvModeState && themeModeState == ThemeMode.SYSTEM) {
                ThemeMode.DARK
            } else {
                themeModeState
            }
            BeamDeckTheme(themeMode = effectiveTheme) {
                if (isTvModeState) {
                    TvAppRoot(
                        prefs = prefs,
                        themeMode = themeModeState,
                        onThemeModeChange = { next ->
                            prefs.themeMode = next
                            themeModeState = next
                        },
                        onSwitchDeviceMode = { mode ->
                            prefs.deviceModeOverride = mode
                            isTvModeState = DeviceDetector.isTvMode(this, prefs)
                            if (!isTvModeState) TvCompanionService.stop(this)
                        }
                    )
                } else {
                    PhoneAppRoot(
                        prefs = prefs,
                        themeMode = themeModeState,
                        onThemeModeChange = { next ->
                            prefs.themeMode = next
                            themeModeState = next
                        },
                        incomingShare = incomingShareState,
                        onConsumeIncomingShare = { incomingShareState = null },
                        onSwitchDeviceMode = { mode ->
                            prefs.deviceModeOverride = mode
                            isTvModeState = DeviceDetector.isTvMode(this, prefs)
                            if (isTvModeState) TvCompanionService.start(this)
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        TvBridgeBus.setForegroundActivity(this)
    }

    override fun onPause() {
        TvBridgeBus.clearForegroundActivity(this)
        super.onPause()
    }

    private fun parseShareIntent(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val type = intent.type.orEmpty()
                if (type == "text/plain") {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
                    if (sharedText.isNotEmpty()) {
                        // Extract web URL if sharing a Chrome/Firefox/YouTube browser tab
                        val extractedUrl = extractFirstWebUrl(sharedText)
                        incomingShareState = if (extractedUrl != null) {
                            IncomingSharePayload.WebUrl(extractedUrl)
                        } else {
                            IncomingSharePayload.PlainText(sharedText)
                        }
                    }
                } else {
                    val uri = getStreamUriCompat(intent)
                    if (uri != null) {
                        incomingShareState = IncomingSharePayload.MediaUris(listOf(uri))
                    }
                }
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = getStreamUrisCompat(intent)
                if (uris.isNotEmpty()) {
                    incomingShareState = IncomingSharePayload.MediaUris(uris)
                }
            }
        }
    }

    private fun extractFirstWebUrl(text: String): String? {
        val tokens = text.split(Regex("\\s+"))
        for (tok in tokens) {
            val cleaned = tok.trim('"', '\'', '<', '>', '(', ')')
            if (UrlSafety.isSafeWebUrl(cleaned)) return cleaned
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun getStreamUriCompat(intent: Intent): Uri? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
    }

    @Suppress("DEPRECATION")
    private fun getStreamUrisCompat(intent: Intent): List<Uri> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        }
    }
}
