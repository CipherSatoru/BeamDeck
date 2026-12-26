package com.beamdeck.app.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beamdeck.app.core.DeviceModeOverride
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.core.ThemeMode
import com.beamdeck.app.core.VitronDetector
import com.beamdeck.app.tv.TvBridgeBus
import com.beamdeck.app.tv.TvCompanionService
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.TvFocusableSurface
import com.beamdeck.app.update.AppUpdateManager
import com.beamdeck.app.update.UpdateUiState
import com.beamdeck.app.vitron.NightDimmerController
import kotlinx.coroutines.delay

private enum class TvNavDest(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    APPS("Apps", Icons.Rounded.Apps),
    VITRON("TV Tools", Icons.Rounded.Build),
    SETTINGS("Settings", Icons.Rounded.Settings)
}

/**
 * 10-Foot TV Root Layout:
 * - True 5% overscan safe padding (48dp horizontal / 28dp vertical)
 * - Live connected phone status indicator in Left Rail footer
 * - Non-intrusive top-right live feedback pill whenever phone sends a command while browsing Apps/TV Tools/Settings
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvAppRoot(
    prefs: PrefsStore,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onSwitchDeviceMode: (DeviceModeOverride) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val tvUiState by TvBridgeBus.uiState.collectAsState()
    val updateState by AppUpdateManager.state.collectAsState()

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AppUpdateManager.onHostResumed(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var vitronCheckTick by remember { mutableIntStateOf(0) }
    val isVitronSuite = remember(vitronCheckTick) {
        VitronDetector.isVitronSuiteEnabled(context, prefs)
    }

    val destinations = remember(isVitronSuite) {
        if (isVitronSuite) listOf(TvNavDest.HOME, TvNavDest.APPS, TvNavDest.VITRON, TvNavDest.SETTINGS)
        else listOf(TvNavDest.HOME, TvNavDest.APPS, TvNavDest.SETTINGS)
    }

    var currentDest by remember { mutableStateOf(TvNavDest.HOME) }
    var vitronInitialSubTab by remember { mutableIntStateOf(0) }
    var currentPin by remember { mutableStateOf(prefs.tvPairingCode) }
    var railHasFocus by remember { mutableStateOf(true) }
    var liveFeedbackPill by remember { mutableStateOf<String?>(null) }

    val railRequesters = remember {
        TvNavDest.entries.associateWith { FocusRequester() }
    }

    LaunchedEffect(Unit) {
        TvCompanionService.start(context)
        runCatching { railRequesters[TvNavDest.HOME]?.requestFocus() }
        AppUpdateManager.checkForUpdate(context, prefs, force = false)
    }

    // Launch TvCastPlayerActivity directly from foreground Activity context (100% exempt from Android 10+ BAL!)
    LaunchedEffect(tvUiState.pendingCastLaunchSeq) {
        if (tvUiState.pendingCastLaunchSeq > 0L && TvBridgeBus.latestCastQueue.isNotEmpty()) {
            TvBridgeBus.updateState { it.copy(pendingCastLaunchSeq = 0L) }
            runCatching {
                context.startActivity(
                    android.content.Intent(context, com.beamdeck.app.cast.TvCastPlayerActivity::class.java).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                )
            }
        }
    }

    // Launch TvScreenMirrorActivity directly from foreground Activity context (100% exempt from Android 10+ BAL!)
    LaunchedEffect(tvUiState.pendingMirrorLaunchSeq) {
        val mUrl = tvUiState.mirrorUrl
        if (tvUiState.pendingMirrorLaunchSeq > 0L && tvUiState.mirrorActive && !mUrl.isNullOrBlank()) {
            TvBridgeBus.updateState { it.copy(pendingMirrorLaunchSeq = 0L) }
            runCatching {
                context.startActivity(
                    android.content.Intent(context, com.beamdeck.app.cast.TvScreenMirrorActivity::class.java).apply {
                        putExtra(com.beamdeck.app.cast.TvScreenMirrorActivity.EXTRA_URL, mUrl)
                        putExtra(com.beamdeck.app.cast.TvScreenMirrorActivity.EXTRA_DEVICE_NAME, tvUiState.mirrorDeviceName)
                        putExtra(com.beamdeck.app.cast.TvScreenMirrorActivity.EXTRA_QUALITY, tvUiState.mirrorQuality)
                        addFlags(android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                )
            }
        }
    }

    // Show brief floating feedback pill on non-Home tabs whenever phone sends a command
    LaunchedEffect(tvUiState.lastActivityPulseMs) {
        val msg = tvUiState.lastToastMessage
        if (tvUiState.lastActivityPulseMs > 0L && !msg.isNullOrBlank() && currentDest != TvNavDest.HOME) {
            liveFeedbackPill = msg
            delay(2_600L)
            liveFeedbackPill = null
        }
    }

    BackHandler(enabled = !railHasFocus || currentDest != TvNavDest.HOME) {
        if (!railHasFocus) {
            runCatching { railRequesters[currentDest]?.requestFocus() }
        } else if (currentDest != TvNavDest.HOME) {
            currentDest = TvNavDest.HOME
            runCatching { railRequesters[TvNavDest.HOME]?.requestFocus() }
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(BeamColors.Canvas)) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 48.dp, vertical = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // 200dp Left Navigation Rail
            Column(
                modifier = Modifier
                    .width(200.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(16.dp))
                    .background(BeamColors.Surface1)
                    .padding(14.dp)
                    .focusRestorer { railRequesters[currentDest] ?: FocusRequester.Default }
                    .focusGroup()
                    .onFocusChanged { railHasFocus = it.hasFocus },
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(BeamColors.Accent)
                    )
                    Text(
                        text = "BeamDeck",
                        color = BeamColors.InkPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(Modifier.height(6.dp))

                destinations.forEach { dest ->
                    val isSelected = currentDest == dest
                    val requester = railRequesters[dest] ?: remember { FocusRequester() }
                    val hasUpdateBadge = dest == TvNavDest.SETTINGS &&
                        (updateState is UpdateUiState.Available || updateState is UpdateUiState.ReadyToInstall)

                    TvFocusableSurface(
                        onClick = { currentDest = dest },
                        selected = isSelected,
                        defaultFill = BeamColors.Surface1,
                        contentPadding = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(requester)
                    ) { isFocused ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(22.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        when {
                                            isFocused -> BeamColors.Accent
                                            isSelected -> BeamColors.InkPrimary
                                            else -> BeamColors.Surface1
                                        }
                                    )
                            )
                            Icon(
                                imageVector = dest.icon,
                                contentDescription = dest.label,
                                tint = if (isFocused) BeamColors.Accent else if (isSelected) BeamColors.InkPrimary else BeamColors.InkSecondary,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                text = dest.label,
                                color = if (isSelected || isFocused) BeamColors.InkPrimary else BeamColors.InkSecondary,
                                fontSize = 18.sp,
                                fontWeight = if (isSelected || isFocused) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                            if (hasUpdateBadge) {
                                Box(
                                    modifier = Modifier
                                        .size(9.dp)
                                        .clip(CircleShape)
                                        .background(BeamColors.Accent)
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.weight(1f))

                // Non-overlapping update indicator in Left Rail footer when an update is ready
                val railUpdateLabel = when (val u = updateState) {
                    is UpdateUiState.Available -> "v${u.info.versionName} available"
                    is UpdateUiState.ReadyToInstall -> "v${u.info.versionName} ready"
                    else -> null
                }
                if (railUpdateLabel != null) {
                    Text(
                        text = railUpdateLabel,
                        color = BeamColors.Accent,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }

                // Live Connection Footer in Rail
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    tvUiState.connectedPhoneName != null -> BeamColors.StatusOk
                                    tvUiState.serverRunning -> BeamColors.StatusWarn
                                    else -> BeamColors.InkMuted
                                }
                            )
                    )
                    Text(
                        text = tvUiState.connectedPhoneName ?: if (tvUiState.serverRunning) "Ready to pair" else "Starting…",
                        color = if (tvUiState.connectedPhoneName != null) BeamColors.StatusOk else BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        fontWeight = if (tvUiState.connectedPhoneName != null) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Right Content Stage
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                when (currentDest) {
                    TvNavDest.HOME -> TvHomeScreen(
                        tvUiState = tvUiState,
                        prefs = prefs,
                        isVitronSuiteEnabled = isVitronSuite,
                        onOpenApps = { currentDest = TvNavDest.APPS },
                        onOpenVitronSetup = {
                            vitronInitialSubTab = 0
                            currentDest = TvNavDest.VITRON
                        },
                        onOpenSettings = { currentDest = TvNavDest.SETTINGS },
                        onRegeneratePin = { currentPin = prefs.regeneratePairingCode() },
                        currentPin = currentPin
                    )
                    TvNavDest.APPS -> TvAppsScreen()
                    TvNavDest.VITRON -> {
                        if (isVitronSuite) {
                            TvVitronSuiteScreen(
                                prefs = prefs,
                                tvUiState = tvUiState,
                                initialSubTab = vitronInitialSubTab
                            )
                        } else {
                            currentDest = TvNavDest.HOME
                        }
                    }
                    TvNavDest.SETTINGS -> TvSettingsScreen(
                        prefs = prefs,
                        tvUiState = tvUiState,
                        themeMode = themeMode,
                        onThemeModeChange = onThemeModeChange,
                        onVitronStateChanged = { vitronCheckTick++ },
                        onSwitchDeviceMode = onSwitchDeviceMode
                    )
                }

                // Floating live command feedback pill on non-Home tabs (strictly transient!)
                liveFeedbackPill?.let { pillText ->
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(999.dp))
                            .background(BeamColors.Surface2)
                            .border(1.dp, BeamColors.Accent, RoundedCornerShape(999.dp))
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = pillText,
                            color = BeamColors.InkPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Non-blocking in-app Night Dimmer scrim when system overlay isn't active
        if (tvUiState.dimmerLevel > 0.01f && !NightDimmerController.isSystemOverlayActive) {
            val scrimColor = if (tvUiState.warmFilter) {
                Color(0xFF1C0C00).copy(alpha = tvUiState.dimmerLevel)
            } else {
                Color.Black.copy(alpha = tvUiState.dimmerLevel)
            }
            Box(modifier = Modifier.fillMaxSize().background(scrimColor))
        }
    }
}
