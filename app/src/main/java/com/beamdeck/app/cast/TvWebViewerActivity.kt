package com.beamdeck.app.cast

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.beamdeck.app.BeamDeckApp
import com.beamdeck.app.core.ThemeMode
import com.beamdeck.app.net.UrlSafety
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.BeamDeckTheme
import com.beamdeck.app.ui.theme.TvFocusableSurface

/**
 * Clean built-in TV Web Viewer fallback so shared phone browser tabs open reliably
 * even on Smart TVs that do not ship with a full browser app.
 * - Enforces strict http/https URL scheme safety on ALL API levels (21-35)
 * - Handles onNewIntent so sharing a second browser tab loads immediately
 */
class TvWebViewerActivity : ComponentActivity() {

    private var webView: WebView? = null
    private var currentUrl by mutableStateOf("")

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val safeUrl = UrlSafety.normalizeWebUrl(intent.getStringExtra(EXTRA_URL).orEmpty())
        if (safeUrl == null) {
            finish()
            return
        }
        currentUrl = safeUrl
        val savedTheme = BeamDeckApp.instance.prefs.themeMode
        val effectiveTheme = if (savedTheme == ThemeMode.SYSTEM) ThemeMode.DARK else savedTheme

        setContent {
            BeamDeckTheme(themeMode = effectiveTheme) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(BeamColors.Canvas)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(BeamColors.Surface1)
                            .padding(start = 48.dp, end = 48.dp, top = 28.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = currentUrl,
                            color = BeamColors.InkPrimary,
                            fontSize = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(12.dp))
                        TvFocusableSurface(
                            onClick = { finish() },
                            defaultFill = BeamColors.Accent,
                            contentPadding = 12.dp
                        ) { isFocused ->
                            Text(
                                text = "Close",
                                color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                fontSize = 16.sp
                            )
                        }
                    }

                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            webViewClient = object : WebViewClient() {
                                // API 24+
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val next = request?.url?.toString().orEmpty()
                                    val allowed = UrlSafety.isSafeWebUrl(next)
                                    if (allowed) currentUrl = next
                                    return !allowed
                                }

                                // API 21-23 mandatory scheme safety override
                                @Suppress("DEPRECATION")
                                @Deprecated("Required for API 21-23 URL safety")
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    url: String?
                                ): Boolean {
                                    val next = url.orEmpty()
                                    val allowed = UrlSafety.isSafeWebUrl(next)
                                    if (allowed) currentUrl = next
                                    return !allowed
                                }
                            }
                            loadUrl(currentUrl)
                            webView = this
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val newSafe = UrlSafety.normalizeWebUrl(intent.getStringExtra(EXTRA_URL).orEmpty()) ?: return
        currentUrl = newSafe
        webView?.loadUrl(newSafe)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val wv = webView
        if (keyCode == KeyEvent.KEYCODE_BACK && wv != null && wv.canGoBack()) {
            wv.goBack()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onResume() {
        super.onResume()
        com.beamdeck.app.tv.TvBridgeBus.setForegroundActivity(this)
    }

    override fun onPause() {
        com.beamdeck.app.tv.TvBridgeBus.clearForegroundActivity(this)
        super.onPause()
    }

    override fun onDestroy() {
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "extra_url"
    }
}
