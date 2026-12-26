package com.beamdeck.app.ui.tv

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beamdeck.app.BuildConfig
import com.beamdeck.app.core.DeviceDetector
import com.beamdeck.app.core.DeviceModeOverride
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.core.ThemeMode
import com.beamdeck.app.core.VitronDetector
import com.beamdeck.app.net.LanNetworkUtil
import com.beamdeck.app.tv.TvCompanionService
import com.beamdeck.app.tv.TvLiveUiState
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.HardwareCard
import com.beamdeck.app.ui.theme.TvFocusableSurface
import com.beamdeck.app.update.AppUpdateManager
import com.beamdeck.app.update.InstallLaunchResult
import com.beamdeck.app.update.UpdateUiState

/**
 * TV Settings Screen:
 * - Automatic GitHub Releases updater (10-foot D-pad focusable, installs right in-app)
 * - Appearance switcher (Dark / Light / System)
 * - Plain-English TV toggles on primary view
 * - Raw port/Build/Board/ABI/API tucked cleanly inside expandable Technical Details
 * - Discreet Smart TV Tools toggle ONLY on physical TV candidates where hardware wasn't auto-matched
 * - Guarded Device Mode switch back to Phone
 */
@Composable
fun TvSettingsScreen(
    prefs: PrefsStore,
    tvUiState: TvLiveUiState,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    onVitronStateChanged: () -> Unit,
    onSwitchDeviceMode: (DeviceModeOverride) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val profile = remember { DeviceDetector.captureProfile(context) }
    val netInfo = remember { LanNetworkUtil.getLocalNetworkInfo(context) }
    val canOfferManualVitron = remember(prefs.vitronManualConfirmed) {
        VitronDetector.canOfferManualVitronConfirmation(context, prefs)
    }
    val updateState by AppUpdateManager.state.collectAsState()
    val canInstallUpdates = remember(resumeTick, updateState) { AppUpdateManager.canInstallPackages(context) }

    var autoStart by remember { mutableStateOf(prefs.autoStartOnBoot) }
    var vitronConfirmed by remember { mutableStateOf(prefs.vitronManualConfirmed) }
    var showTechDetails by remember { mutableStateOf(false) }
    var showPhoneModeConfirm by remember { mutableStateOf(false) }
    var installHint by remember { mutableStateOf<String?>(null) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("TV Settings", color = BeamColors.InkPrimary, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
        }

        // 10-foot Automatic GitHub Releases Updater Card
        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("App Updates", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text("v${BuildConfig.VERSION_NAME}", color = BeamColors.InkSecondary, fontSize = 16.sp, fontFamily = FontFamily.Monospace)
                    }

                    val statusText = when (val u = updateState) {
                        is UpdateUiState.Checking -> "Checking for updates…"
                        is UpdateUiState.UpToDate -> "BeamDeck v${BuildConfig.VERSION_NAME} is up to date."
                        is UpdateUiState.Available -> {
                            val sz = AppUpdateManager.formatBytes(u.info.sizeBytes)
                            "Update v${u.info.versionName} available" + if (sz.isNotEmpty()) " ($sz)." else "."
                        }
                        is UpdateUiState.Downloading -> {
                            val done = AppUpdateManager.formatBytes(u.downloadedBytes)
                            val tot = AppUpdateManager.formatBytes(u.totalBytes)
                            val spd = AppUpdateManager.formatSpeed(u.bytesPerSec)
                            val spdPart = if (spd.isNotEmpty()) " · $spd" else ""
                            "Downloading v${u.info.versionName}: ${(u.progress * 100).toInt()}% ($done / $tot)$spdPart"
                        }
                        is UpdateUiState.ReadyToInstall -> {
                            installHint ?: if (u.needsInstallPermission || !canInstallUpdates) {
                                "Allow 'Install unknown apps' for BeamDeck, then press Back — installation starts automatically."
                            } else {
                                "Update v${u.info.versionName} downloaded and ready to install."
                            }
                        }
                        is UpdateUiState.Error -> u.message
                        UpdateUiState.Idle -> "Downloads and installs updates directly on your TV."
                    }

                    Text(
                        text = statusText,
                        color = when (updateState) {
                            is UpdateUiState.Error -> BeamColors.StatusErr
                            is UpdateUiState.Available, is UpdateUiState.ReadyToInstall -> BeamColors.StatusOk
                            else -> BeamColors.InkSecondary
                        },
                        fontSize = 16.sp,
                        lineHeight = 22.sp
                    )

                    if (updateState is UpdateUiState.Downloading) {
                        val dl = updateState as UpdateUiState.Downloading
                        LinearProgressIndicator(
                            progress = { dl.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                            color = BeamColors.Accent,
                            trackColor = BeamColors.Surface3
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        when (val u = updateState) {
                            is UpdateUiState.Available -> {
                                TvFocusableSurface(
                                    onClick = {
                                        installHint = null
                                        AppUpdateManager.downloadAndInstall(context, u.info)
                                    },
                                    defaultFill = BeamColors.Accent,
                                    contentPadding = 14.dp
                                ) { isFocused ->
                                    Text(
                                        text = "Download & Install v${u.info.versionName}",
                                        color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                TvFocusableSurface(
                                    onClick = { AppUpdateManager.dismissUpdate(prefs, u.info.tagName) },
                                    defaultFill = BeamColors.Surface2,
                                    contentPadding = 14.dp
                                ) {
                                    Text("Later", color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                            is UpdateUiState.Downloading -> {
                                TvFocusableSurface(
                                    onClick = { AppUpdateManager.cancelDownload() },
                                    defaultFill = BeamColors.Surface2,
                                    contentPadding = 14.dp
                                ) {
                                    Text("Cancel Download", color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                            is UpdateUiState.ReadyToInstall -> {
                                TvFocusableSurface(
                                    onClick = {
                                        val res = AppUpdateManager.launchApkInstaller(context, u.apkFile)
                                        installHint = when (res) {
                                            InstallLaunchResult.NEED_INSTALL_PERMISSION ->
                                                "Allow 'Install unknown apps' in TV Settings, then press Back — install starts automatically."
                                            InstallLaunchResult.FAILED ->
                                                "Could not launch TV package installer."
                                            InstallLaunchResult.LAUNCHED -> null
                                        }
                                    },
                                    defaultFill = BeamColors.Accent,
                                    contentPadding = 14.dp
                                ) { isFocused ->
                                    Text(
                                        text = if (!canInstallUpdates) "Allow & Install v${u.info.versionName}" else "Install v${u.info.versionName} Now",
                                        color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            is UpdateUiState.Error -> {
                                TvFocusableSurface(
                                    onClick = {
                                        val retry = u.retryInfo
                                        if (retry != null) AppUpdateManager.downloadAndInstall(context, retry)
                                        else AppUpdateManager.checkForUpdate(context, prefs, force = true)
                                    },
                                    defaultFill = BeamColors.Accent,
                                    contentPadding = 14.dp
                                ) { isFocused ->
                                    Text(
                                        text = "Try Again",
                                        color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            else -> {
                                TvFocusableSurface(
                                    onClick = { AppUpdateManager.checkForUpdate(context, prefs, force = true) },
                                    defaultFill = BeamColors.Surface2,
                                    contentPadding = 14.dp
                                ) {
                                    Text(
                                        text = if (u is UpdateUiState.Checking) "Checking…" else "Check for Updates",
                                        color = BeamColors.InkPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallUpdates && updateState !is UpdateUiState.Downloading) {
                            TvFocusableSurface(
                                onClick = { AppUpdateManager.openInstallPermissionSettings(context) },
                                defaultFill = BeamColors.StatusWarnSoft,
                                contentPadding = 14.dp
                            ) { isFocused ->
                                Text(
                                    text = "Install Permission",
                                    color = if (isFocused) BeamColors.InkPrimary else BeamColors.StatusWarn,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }

        // 10-foot Appearance Switcher (Dark / Light / System)
        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Appearance", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM).forEach { option ->
                            val selected = themeMode == option
                            TvFocusableSurface(
                                onClick = { onThemeModeChange(option) },
                                selected = selected,
                                defaultFill = BeamColors.Surface2,
                                contentPadding = 14.dp,
                                modifier = Modifier.weight(1f)
                            ) { isFocused ->
                                Text(
                                    text = option.label,
                                    color = if (isFocused || selected) BeamColors.Accent else BeamColors.InkPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
                TvFocusableSurface(
                    onClick = {
                        autoStart = !autoStart
                        prefs.autoStartOnBoot = autoStart
                    },
                    selected = autoStart,
                    defaultFill = BeamColors.Surface1,
                    modifier = Modifier.weight(1f),
                    contentPadding = 16.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Start Automatically on Boot", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (autoStart) "Enabled — ready when TV turns on" else "Disabled",
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp
                        )
                    }
                }

                TvFocusableSurface(
                    onClick = {
                        val next = !tvUiState.keepAwake
                        TvCompanionService.instance?.applyKeepAwake(next)
                    },
                    selected = tvUiState.keepAwake,
                    defaultFill = BeamColors.Surface1,
                    modifier = Modifier.weight(1f),
                    contentPadding = 16.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Keep TV Screen Awake", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (tvUiState.keepAwake) "On" else "Off",
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp
                        )
                    }
                }
            }
        }

        // Optional Advanced TV Tools toggle for non-auto-detected TVs (TV-hardware only, neutral branding)
        if (canOfferManualVitron) {
            item {
                HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Advanced Smart TV Tools", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Enable extra TV utilities (Hidden Android Settings, Night Dimmer, Sleep Timer, and Developer Options helper) for ${profile.brand} ${profile.model}.",
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp
                        )
                        TvFocusableSurface(
                            onClick = {
                                vitronConfirmed = !vitronConfirmed
                                prefs.vitronManualConfirmed = vitronConfirmed
                                TvCompanionService.instance?.broadcastStatus()
                                onVitronStateChanged()
                            },
                            selected = vitronConfirmed,
                            defaultFill = if (vitronConfirmed) BeamColors.Surface2 else BeamColors.Accent,
                            contentPadding = 14.dp
                        ) { isFocused ->
                            Text(
                                text = if (vitronConfirmed) "Smart TV Tools Enabled (Tap to Turn Off)" else "Enable Smart TV Tools",
                                color = if (vitronConfirmed || isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        // Expandable Technical Details (keeps primary TV Settings clean for non-tech users)
        item {
            TvFocusableSurface(
                onClick = { showTechDetails = !showTechDetails },
                defaultFill = BeamColors.Surface1,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = 16.dp
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (showTechDetails) "Hide Technical Details" else "Technical Details",
                        color = BeamColors.InkPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (showTechDetails) {
                        Text(
                            text = "Network: ${netInfo.linkType} (${netInfo.interfaceName}) · ${netInfo.ipAddress}:${tvUiState.tcpPort}\n" +
                                "Hardware: ${profile.manufacturer} / ${profile.brand} / ${profile.model}\n" +
                                "Board: ${profile.board} · ${profile.hardware} · ABI: ${Build.SUPPORTED_ABIS?.firstOrNull().orEmpty()}\n" +
                                "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${profile.widthPx}×${profile.heightPx}",
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 24.sp
                        )
                    }
                }
            }
        }

        // Guarded Device Mode Switcher
        item {
            TvFocusableSurface(
                onClick = { showPhoneModeConfirm = true },
                defaultFill = BeamColors.Surface1,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = 16.dp
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Switch to Phone Controller Mode", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.Medium)
                    Text("Only use this if you accidentally opened TV Mode on a phone or tablet.", color = BeamColors.InkSecondary, fontSize = 16.sp)
                }
            }
        }
    }

    if (showPhoneModeConfirm) {
        val stayFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            runCatching { stayFocus.requestFocus() }
        }
        AlertDialog(
            onDismissRequest = { showPhoneModeConfirm = false },
            containerColor = BeamColors.Surface1,
            title = { Text("Switch to Phone Mode?", color = BeamColors.InkPrimary, fontSize = 22.sp) },
            text = {
                Text(
                    "Your TV should stay in TV Mode so your phone can connect to it. Switch to Phone Mode only if this device is a handheld phone.",
                    color = BeamColors.InkSecondary,
                    fontSize = 16.sp
                )
            },
            confirmButton = {
                TvFocusableSurface(
                    onClick = {
                        showPhoneModeConfirm = false
                        onSwitchDeviceMode(DeviceModeOverride.FORCE_PHONE)
                    },
                    defaultFill = BeamColors.Accent,
                    contentPadding = 12.dp
                ) { isFocused ->
                    Text("Switch to Phone", color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TvFocusableSurface(
                    onClick = { showPhoneModeConfirm = false },
                    defaultFill = BeamColors.Surface2,
                    contentPadding = 12.dp,
                    modifier = Modifier.focusRequester(stayFocus)
                ) {
                    Text("Stay in TV Mode", color = BeamColors.InkPrimary, fontSize = 16.sp)
                }
            }
        )
    }
}
