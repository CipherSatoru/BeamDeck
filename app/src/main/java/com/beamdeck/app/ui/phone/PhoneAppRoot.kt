package com.beamdeck.app.ui.phone

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Gamepad
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beamdeck.app.BuildConfig
import com.beamdeck.app.cast.PhoneMediaHostService
import com.beamdeck.app.cast.PhoneMediaRepository
import com.beamdeck.app.core.DeviceModeOverride
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.core.ThemeMode
import com.beamdeck.app.net.ConnectionPhase
import com.beamdeck.app.net.PairingQrCodec
import com.beamdeck.app.net.PhoneControlClient
import com.beamdeck.app.net.UrlOpenMode
import com.beamdeck.app.net.UrlSafety
import com.beamdeck.app.qr.QrScannerActivity
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.update.AppUpdateManager
import com.beamdeck.app.update.InstallLaunchResult
import com.beamdeck.app.update.UpdateUiState

sealed class IncomingSharePayload {
    data class WebUrl(val url: String) : IncomingSharePayload()
    data class PlainText(val text: String) : IncomingSharePayload()
    data class MediaUris(val uris: List<Uri>) : IncomingSharePayload()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneAppRoot(
    prefs: PrefsStore,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    incomingShare: IncomingSharePayload?,
    onConsumeIncomingShare: () -> Unit,
    onSwitchDeviceMode: (DeviceModeOverride) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val client = remember { PhoneControlClient(context.applicationContext, prefs) }
    val clientState by client.state.collectAsState()
    val updateState by AppUpdateManager.state.collectAsState()
    val isDarkNow = BeamColors.isDark

    DisposableEffect(client) {
        onDispose { client.disconnect() }
    }

    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
                AppUpdateManager.onHostResumed(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var selectedTab by remember { mutableIntStateOf(0) } // 0=Remote, 1=Keyboard, 2=Cast, 3=Connect
    var keyboardIncomingDraft by remember { mutableStateOf<String?>(null) }
    var pendingShareUrl by remember { mutableStateOf<String?>(null) }
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showUpdateSheet by remember { mutableStateOf(false) }
    var showTvModeConfirm by remember { mutableStateOf(false) }
    var installHint by remember { mutableStateOf<String?>(null) }

    val savedTvs = remember(clientState.phase) { prefs.getSavedTvs() }
    val lastSavedTv = savedTvs.firstOrNull()
    val canInstallUpdates = remember(resumeTick, showSettingsSheet, updateState) {
        AppUpdateManager.canInstallPackages(context)
    }

    // Auto-reconnect quietly to last remembered TV + throttled GitHub update check on startup
    LaunchedEffect(Unit) {
        val last = prefs.getSavedTvs().firstOrNull()
        if (last != null && last.authToken.isNotBlank() && clientState.phase == ConnectionPhase.DISCONNECTED) {
            client.connect(last.ip, last.port, last.name, authToken = last.authToken)
        }
        AppUpdateManager.checkForUpdate(context, prefs, force = false)
    }

    // Handle Android Share Sheet intents (Browser Tabs / Links, Text, Videos, Photos, APKs)
    LaunchedEffect(incomingShare, clientState.phase) {
        when (val share = incomingShare) {
            is IncomingSharePayload.WebUrl -> {
                pendingShareUrl = share.url
                onConsumeIncomingShare()
            }
            is IncomingSharePayload.PlainText -> {
                keyboardIncomingDraft = share.text
                selectedTab = 1
                onConsumeIncomingShare()
            }
            is IncomingSharePayload.MediaUris -> {
                if (clientState.phase == ConnectionPhase.CONNECTED) {
                    share.uris.forEachIndexed { idx, uri ->
                        val entry = PhoneMediaRepository.inspectPickedUri(context, uri)
                        val hosted = PhoneMediaHostService.ensureHostingAndRegister(
                            context, entry.uri, entry.title, entry.fileName, entry.mimeType, entry.sizeBytes,
                            preferredLocalIp = client.localIpForConnectedTv()
                        )
                        if (hosted != null) {
                            val (item, url) = hosted
                            client.sendCastStart(
                                url = url,
                                title = item.title,
                                mediaType = entry.mediaType,
                                mimeType = item.mimeType,
                                fileName = item.fileName,
                                fileSize = item.knownSize,
                                enqueueOnly = idx > 0
                            )
                        }
                    }
                    selectedTab = 2
                    onConsumeIncomingShare()
                } else {
                    selectedTab = 3
                }
            }
            null -> Unit
        }
    }

    // Pure-JVM QR Scanner Launcher
    val qrLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val raw = res.data?.getStringExtra(QrScannerActivity.EXTRA_QR_RESULT).orEmpty()
            val payload = PairingQrCodec.decode(raw)
            if (payload != null) {
                client.connect(payload.ip, payload.port, payload.name, pin = payload.pin)
                selectedTab = 0
            }
        }
    }

    Scaffold(
        containerColor = BeamColors.Canvas,
        bottomBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(thickness = 1.dp, color = BeamColors.Surface3)
                NavigationBar(
                    containerColor = BeamColors.Surface1,
                    tonalElevation = 0.dp
                ) {
                    val navItems = listOf(
                        Triple("Remote", Icons.Rounded.Gamepad, 0),
                        Triple("Keyboard", Icons.Rounded.Keyboard, 1),
                        Triple("Cast", Icons.Rounded.Cast, 2),
                        Triple("Connect", Icons.Rounded.Wifi, 3)
                    )
                    navItems.forEach { (label, icon, idx) ->
                        NavigationBarItem(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            icon = { Icon(icon, contentDescription = label) },
                            label = { Text(label, fontSize = 12.sp, fontWeight = if (selectedTab == idx) FontWeight.SemiBold else FontWeight.Medium) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = BeamColors.Accent,
                                selectedTextColor = BeamColors.Accent,
                                indicatorColor = BeamColors.AccentSoft,
                                unselectedIconColor = BeamColors.InkSecondary,
                                unselectedTextColor = BeamColors.InkSecondary
                            )
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // Compact non-intrusive automatic update banner whenever a newer release is found
            when (val u = updateState) {
                is UpdateUiState.Available,
                is UpdateUiState.Downloading,
                is UpdateUiState.ReadyToInstall -> {
                    val bannerTitle = when (u) {
                        is UpdateUiState.Available -> "Update v${u.info.versionName} available"
                        is UpdateUiState.Downloading -> "Downloading v${u.info.versionName} · ${(u.progress * 100).toInt()}%"
                        is UpdateUiState.ReadyToInstall -> "v${u.info.versionName} ready to install"
                        else -> ""
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(BeamColors.AccentSoft)
                            .border(1.dp, BeamColors.Accent.copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                            .clickable { showUpdateSheet = true }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Rounded.SystemUpdate,
                                contentDescription = null,
                                tint = BeamColors.Accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = bannerTitle,
                                color = BeamColors.InkPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (u is UpdateUiState.ReadyToInstall) "Install" else "Update",
                            color = BeamColors.Accent,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                else -> Unit
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (selectedTab) {
                    0 -> PhoneRemoteScreen(
                        clientState = clientState,
                        client = client,
                        lastSavedTv = lastSavedTv,
                        onGoToConnect = { selectedTab = 3 },
                        onReconnectLast = { tv ->
                            client.connect(tv.ip, tv.port, tv.name, authToken = tv.authToken)
                        },
                        onQuickToggleTheme = {
                            onThemeModeChange(if (isDarkNow) ThemeMode.LIGHT else ThemeMode.DARK)
                        },
                        onOpenSettingsSheet = { showSettingsSheet = true }
                    )
                    1 -> PhoneKeyboardScreen(
                        clientState = clientState,
                        client = client,
                        prefs = prefs,
                        incomingDraftText = keyboardIncomingDraft,
                        onConsumeIncomingDraft = { keyboardIncomingDraft = null },
                        onGoToConnect = { selectedTab = 3 }
                    )
                    2 -> PhoneCastScreen(
                        clientState = clientState,
                        client = client,
                        onGoToConnect = { selectedTab = 3 }
                    )
                    3 -> PhoneConnectScreen(
                        clientState = clientState,
                        client = client,
                        prefs = prefs,
                        onLaunchQrScanner = {
                            qrLauncher.launch(Intent(context, QrScannerActivity::class.java))
                        }
                    )
                }
            }
        }
    }

    // Shared Browser Tab / Web Link Action Sheet
    pendingShareUrl?.let { sharedUrl ->
        ModalBottomSheet(
            onDismissRequest = { pendingShareUrl = null },
            containerColor = BeamColors.Surface1,
            contentColor = BeamColors.InkPrimary
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Send Link to TV", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = sharedUrl,
                    color = BeamColors.InkSecondary,
                    fontSize = 13.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (clientState.phase != ConnectionPhase.CONNECTED) {
                    Text("Connect to your TV first to open this link.", color = BeamColors.StatusWarn, fontSize = 13.sp)
                    Button(
                        onClick = { pendingShareUrl = null; selectedTab = 3 },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                    ) {
                        Text("Connect to TV", fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    val isDrive = com.beamdeck.app.cast.GoogleDriveResolver.isGoogleDriveUrl(sharedUrl)
                    val isDirectVideo = isDrive || UrlSafety.isLikelyDirectVideoUrl(sharedUrl)
                    val driveSignedIn = com.beamdeck.app.cast.DriveOAuthManager.isConnected(context)
                    Button(
                        onClick = {
                            if (isDrive && driveSignedIn) {
                                val fileId = com.beamdeck.app.cast.GoogleDriveResolver.extractFileId(sharedUrl)
                                val proxyUrl = if (fileId != null) {
                                    PhoneMediaHostService.ensureDriveProxyUrl(
                                        context,
                                        fileId,
                                        preferredLocalIp = client.localIpForConnectedTv()
                                    )
                                } else null
                                if (proxyUrl != null) {
                                    client.sendCastStart(
                                        url = proxyUrl,
                                        title = "Google Drive Video",
                                        mediaType = com.beamdeck.app.net.CastMediaType.VIDEO,
                                        mimeType = "video/mp4",
                                        fileName = "drive_video.mp4",
                                        fileSize = -1L
                                    )
                                    selectedTab = 2
                                } else {
                                    client.sendOpenUrl(sharedUrl, UrlOpenMode.VIDEO_PLAYER)
                                }
                            } else {
                                val mode = if (isDirectVideo) UrlOpenMode.VIDEO_PLAYER else UrlOpenMode.BROWSER
                                client.sendOpenUrl(sharedUrl, mode)
                            }
                            pendingShareUrl = null
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                    ) {
                        Text(
                            when {
                                isDrive && driveSignedIn -> "Play Private Drive Video"
                                isDrive -> "Play Drive Video (Fullscreen)"
                                isDirectVideo -> "Play Video on TV"
                                else -> "Open on TV"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                keyboardIncomingDraft = sharedUrl
                                selectedTab = 1
                                pendingShareUrl = null
                            },
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                        ) {
                            Text("Review & Type", fontSize = 13.sp)
                        }
                        Button(
                            onClick = {
                                client.sendOpenUrl(sharedUrl, UrlOpenMode.CLIPBOARD)
                                pendingShareUrl = null
                            },
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                        ) {
                            Text("Copy to TV", fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // Close Update Sheet via effect (never inside composition!) if state returns to Idle/UpToDate
    LaunchedEffect(updateState) {
        if (updateState is UpdateUiState.Idle || updateState is UpdateUiState.UpToDate) {
            showUpdateSheet = false
        }
    }

    // In-App Update Sheet (downloads in-app + installs immediately; stays open on Error with Try Again)
    if (showUpdateSheet) {
        when (val u = updateState) {
            is UpdateUiState.Error -> {
                ModalBottomSheet(
                    onDismissRequest = {
                        showUpdateSheet = false
                        AppUpdateManager.clearError()
                    },
                    containerColor = BeamColors.Surface1,
                    contentColor = BeamColors.InkPrimary
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Update Failed", color = BeamColors.InkPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                        Text(u.message, color = BeamColors.StatusErr, fontSize = 14.sp, lineHeight = 20.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    showUpdateSheet = false
                                    AppUpdateManager.clearError()
                                },
                                modifier = Modifier.weight(1f).height(46.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                            ) {
                                Text("Close", maxLines = 1)
                            }
                            Button(
                                onClick = {
                                    val retry = u.retryInfo
                                    if (retry != null) AppUpdateManager.downloadAndInstall(context, retry)
                                    else AppUpdateManager.checkForUpdate(context, prefs, force = true)
                                },
                                modifier = Modifier.weight(1.4f).height(46.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                            ) {
                                Text("Try Again", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }
            is UpdateUiState.Available,
            is UpdateUiState.Downloading,
            is UpdateUiState.ReadyToInstall -> {
                val info = when (u) {
                    is UpdateUiState.Available -> u.info
                    is UpdateUiState.Downloading -> u.info
                    is UpdateUiState.ReadyToInstall -> u.info
                    else -> null
                }
                if (info != null) {
                    ModalBottomSheet(
                        onDismissRequest = { showUpdateSheet = false },
                        containerColor = BeamColors.Surface1,
                        contentColor = BeamColors.InkPrimary
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Update to v${info.versionName}",
                                    color = BeamColors.InkPrimary,
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                val sizeLabel = AppUpdateManager.formatBytes(info.sizeBytes)
                                if (sizeLabel.isNotEmpty()) {
                                    Text(sizeLabel, color = BeamColors.InkMuted, fontSize = 13.sp)
                                }
                            }
                            if (info.changelog.isNotBlank()) {
                                Text(
                                    text = info.changelog.take(500),
                                    color = BeamColors.InkSecondary,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                )
                            }

                            when (u) {
                                is UpdateUiState.Downloading -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        LinearProgressIndicator(
                                            progress = { u.progress.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                                            color = BeamColors.Accent,
                                            trackColor = BeamColors.Surface3
                                        )
                                        val doneStr = AppUpdateManager.formatBytes(u.downloadedBytes)
                                        val totalStr = AppUpdateManager.formatBytes(u.totalBytes)
                                        val speedStr = AppUpdateManager.formatSpeed(u.bytesPerSec)
                                        val speedPart = if (speedStr.isNotEmpty()) " · $speedStr" else ""
                                        Text(
                                            text = "Downloading ${(u.progress * 100).toInt()}% ($doneStr / $totalStr)$speedPart",
                                            color = BeamColors.InkSecondary,
                                            fontSize = 12.sp
                                        )
                                    }
                                    Button(
                                        onClick = { AppUpdateManager.cancelDownload() },
                                        modifier = Modifier.fillMaxWidth().height(46.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                    ) {
                                        Text("Cancel")
                                    }
                                }
                                is UpdateUiState.ReadyToInstall -> {
                                    if (u.needsInstallPermission || !canInstallUpdates || installHint != null) {
                                        Text(
                                            text = installHint
                                                ?: "Allow 'Install unknown apps' for BeamDeck — installation starts automatically as soon as you come back.",
                                            color = BeamColors.StatusWarn,
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            val res = AppUpdateManager.launchApkInstaller(context, u.apkFile)
                                            installHint = when (res) {
                                                InstallLaunchResult.NEED_INSTALL_PERMISSION ->
                                                    "Turn on 'Allow from this source', then press Back — BeamDeck will install right away."
                                                InstallLaunchResult.FAILED ->
                                                    "Could not open Android installer. Try again."
                                                InstallLaunchResult.LAUNCHED -> null
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth().height(48.dp),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                                    ) {
                                        Text(
                                            if (!canInstallUpdates) "Allow & Install Now" else "Install Now",
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                                else -> {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = {
                                                AppUpdateManager.dismissUpdate(prefs, info.tagName)
                                                showUpdateSheet = false
                                            },
                                            modifier = Modifier.weight(1f).height(46.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                        ) {
                                            Text("Later", maxLines = 1)
                                        }
                                        Button(
                                            onClick = {
                                                installHint = null
                                                AppUpdateManager.downloadAndInstall(context, info)
                                            },
                                            modifier = Modifier.weight(1.5f).height(46.dp),
                                            contentPadding = PaddingValues(horizontal = 10.dp),
                                            shape = RoundedCornerShape(12.dp),
                                            colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                                        ) {
                                            Text("Download & Install", fontWeight = FontWeight.SemiBold, maxLines = 1)
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                        }
                    }
                }
            }
            else -> Unit
        }
    }

    // Settings Sheet: Appearance (System / Light / Dark), In-App Updates, Permissions & Device Mode
    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            containerColor = BeamColors.Surface1,
            contentColor = BeamColors.InkPrimary
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Settings", color = BeamColors.InkPrimary, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Text("BeamDeck v${BuildConfig.VERSION_NAME}", color = BeamColors.InkMuted, fontSize = 13.sp)
                }

                // Appearance: System / Light / Dark
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Appearance", color = BeamColors.InkSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(BeamColors.Surface2)
                            .border(1.dp, BeamColors.Surface3, RoundedCornerShape(11.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        ThemeMode.entries.forEach { option ->
                            val selected = themeMode == option
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) BeamColors.Surface1 else BeamColors.Surface2)
                                    .border(
                                        width = if (selected) 1.dp else 0.dp,
                                        color = if (selected) BeamColors.Accent else BeamColors.Surface2,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable { onThemeModeChange(option) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = option.label,
                                    color = if (selected) BeamColors.Accent else BeamColors.InkSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }

                // In-App Updates & Install Permission
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val updateSubtitle = when (val u = updateState) {
                        is UpdateUiState.Checking -> "Checking for updates…"
                        is UpdateUiState.UpToDate -> "You're up to date (v${BuildConfig.VERSION_NAME})."
                        is UpdateUiState.Available -> "v${u.info.versionName} is ready to download and install."
                        is UpdateUiState.Downloading -> "Downloading v${u.info.versionName} (${(u.progress * 100).toInt()}%)…"
                        is UpdateUiState.ReadyToInstall -> "v${u.info.versionName} downloaded — ready to install."
                        is UpdateUiState.Error -> u.message
                        UpdateUiState.Idle -> "Downloads and installs updates right inside the app."
                    }
                    Text("App Updates", color = BeamColors.InkSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        text = updateSubtitle,
                        color = if (updateState is UpdateUiState.Error) BeamColors.StatusErr else BeamColors.InkSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Button(
                        onClick = {
                            when (updateState) {
                                is UpdateUiState.Available,
                                is UpdateUiState.Downloading,
                                is UpdateUiState.ReadyToInstall -> {
                                    showSettingsSheet = false
                                    showUpdateSheet = true
                                }
                                else -> AppUpdateManager.checkForUpdate(context, prefs, force = true)
                            }
                        },
                        enabled = updateState !is UpdateUiState.Checking,
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                    ) {
                        Text(
                            when (val u = updateState) {
                                is UpdateUiState.Checking -> "Checking…"
                                is UpdateUiState.Available -> "Download & Install v${u.info.versionName}"
                                is UpdateUiState.Downloading -> "View Download Progress"
                                is UpdateUiState.ReadyToInstall -> "Install v${u.info.versionName}"
                                else -> "Check for Updates"
                            },
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallUpdates) {
                        Button(
                            onClick = { AppUpdateManager.openInstallPermissionSettings(context) },
                            modifier = Modifier.fillMaxWidth().height(44.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BeamColors.StatusWarnSoft, contentColor = BeamColors.StatusWarn)
                        ) {
                            Text("Allow In-App Update Installs", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                HorizontalDivider(thickness = 1.dp, color = BeamColors.Surface3)

                Button(
                    onClick = {
                        showSettingsSheet = false
                        showTvModeConfirm = true
                    },
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                ) {
                    Text("Switch to TV Receiver Mode")
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }

    // Explicit Guard Confirmation for Switching Phone -> TV Mode
    if (showTvModeConfirm) {
        AlertDialog(
            onDismissRequest = { showTvModeConfirm = false },
            containerColor = BeamColors.Surface1,
            title = { Text("Switch to TV Mode?", color = BeamColors.InkPrimary) },
            text = {
                Text(
                    "Only switch to TV Mode if this device is actually a TV or TV box. You can switch back anytime in TV Settings.",
                    color = BeamColors.InkSecondary,
                    fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showTvModeConfirm = false
                    onSwitchDeviceMode(DeviceModeOverride.FORCE_TV)
                }) {
                    Text("Switch to TV", color = BeamColors.Accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showTvModeConfirm = false }) {
                    Text("Stay on Phone", color = BeamColors.InkSecondary)
                }
            }
        )
    }
}
