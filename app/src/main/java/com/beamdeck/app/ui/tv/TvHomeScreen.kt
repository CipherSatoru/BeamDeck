package com.beamdeck.app.ui.tv

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.net.LanNetworkUtil
import com.beamdeck.app.net.PairingQrCodec
import com.beamdeck.app.qr.QrCodeUtil
import com.beamdeck.app.tv.TvActivityEvent
import com.beamdeck.app.tv.TvCompanionService
import com.beamdeck.app.tv.TvLiveUiState
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.HardwareCard
import com.beamdeck.app.ui.theme.StatusPill
import com.beamdeck.app.ui.theme.StatusTone
import com.beamdeck.app.ui.theme.TvFocusableSurface
import com.beamdeck.app.vitron.VitronPermId
import com.beamdeck.app.vitron.VitronPermissionManager
import kotlinx.coroutines.delay

/**
 * Dual-State 10-Foot TV Home Screen (strictly non-scrolling, 1080p 5% overscan safe):
 * - DISCONNECTED: Crisp 2-column Pairing Screen (4-digit HeroCode + Pure-White QR Code).
 * - CONNECTED: Immediately replaces Pairing/QR with a Live Connected Dashboard showing
 *   active phone name, real-time incoming activity feed, live command pulse, readiness status,
 *   quick TV shortcuts, Disconnect, and on-demand "Pair Another Phone" modal!
 */
@Composable
fun TvHomeScreen(
    tvUiState: TvLiveUiState,
    prefs: PrefsStore,
    isVitronSuiteEnabled: Boolean,
    onOpenApps: () -> Unit,
    onOpenVitronSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onRegeneratePin: () -> Unit,
    currentPin: String
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    var showPairAnotherModal by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
                TvCompanionService.instance?.broadcastStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val netInfo = remember(tvUiState.serverRunning, resumeTick) { LanNetworkUtil.getLocalNetworkInfo(context) }
    val imeReady = remember(tvUiState, resumeTick) {
        VitronPermissionManager.isImeEnabled(context) && VitronPermissionManager.isImeSelected(context)
    }

    val qrPayload = remember(netInfo.ipAddress, tvUiState.tcpPort, currentPin, prefs.tvFriendlyName) {
        PairingQrCodec.encode(
            ip = netInfo.ipAddress,
            port = tvUiState.tcpPort,
            pin = currentPin,
            name = prefs.tvFriendlyName
        )
    }
    val qrBitmap = remember(qrPayload) { QrCodeUtil.generateQrBitmap(qrPayload, 440) }

    val connectedPhone = tvUiState.connectedPhoneName

    if (connectedPhone != null) {
        // STATE 2: LIVE CONNECTED DASHBOARD (replaces QR/Pairing instructions completely!)
        TvConnectedDashboard(
            phoneName = connectedPhone,
            phoneIp = tvUiState.connectedPhoneIp.orEmpty(),
            tvUiState = tvUiState,
            netLinkType = netInfo.linkType,
            tvIp = netInfo.ipAddress,
            imeReady = imeReady,
            isVitronSuiteEnabled = isVitronSuiteEnabled,
            onOpenApps = onOpenApps,
            onOpenVitronSetup = onOpenVitronSetup,
            onOpenSettings = onOpenSettings,
            onShowPairAnother = { showPairAnotherModal = true },
            onDisconnect = { TvCompanionService.instance?.disconnectAllPhones() }
        )
    } else {
        // STATE 1: WAITING TO PAIR SCREEN
        TvPairingView(
            tvName = prefs.tvFriendlyName,
            isVitronSuiteEnabled = isVitronSuiteEnabled,
            netLinkType = netInfo.linkType,
            tvIp = netInfo.ipAddress,
            currentPin = currentPin,
            imeReady = imeReady,
            qrBitmap = qrBitmap,
            onRegeneratePin = onRegeneratePin,
            onOpenVitronSetup = onOpenVitronSetup,
            onOpenNetworkSettings = {
                VitronPermissionManager.launchFirstWorking(
                    context,
                    listOf(Intent(Settings.ACTION_WIFI_SETTINGS), Intent(Settings.ACTION_SETTINGS)),
                    "Opened Wi-Fi Settings"
                )
            },
            onOpenKeyboardSettings = {
                if (isVitronSuiteEnabled) onOpenVitronSetup()
                else VitronPermissionManager.forceRequestPermission(context, VitronPermId.KEYBOARD_IME)
            }
        )
    }

    // On-demand QR + Pairing Code dialog when user wants to pair a 2nd phone while already connected
    if (showPairAnotherModal) {
        val closeFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { closeFocus.requestFocus() } }
        AlertDialog(
            onDismissRequest = { showPairAnotherModal = false },
            containerColor = BeamColors.Surface1,
            title = { Text("Pair Another Phone", color = BeamColors.InkPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(172.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(BeamColors.QrCanvas)
                            .padding(14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (qrBitmap != null) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = "TV Pairing QR",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("4-DIGIT CODE", color = BeamColors.InkSecondary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = currentPin.chunked(1).joinToString(" "),
                            color = BeamColors.InkPrimary,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(netInfo.ipAddress, color = BeamColors.InkSecondary, fontSize = 16.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            },
            confirmButton = {
                TvFocusableSurface(
                    onClick = { showPairAnotherModal = false },
                    defaultFill = BeamColors.Accent,
                    contentPadding = 12.dp,
                    modifier = Modifier.focusRequester(closeFocus)
                ) { isFocused ->
                    Text("Done", color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TvFocusableSurface(
                    onClick = onRegeneratePin,
                    defaultFill = BeamColors.Surface2,
                    contentPadding = 12.dp
                ) {
                    Text("New Code", color = BeamColors.InkPrimary, fontSize = 16.sp)
                }
            }
        )
    }
}

@Composable
private fun TvConnectedDashboard(
    phoneName: String,
    phoneIp: String,
    tvUiState: TvLiveUiState,
    netLinkType: String,
    tvIp: String,
    imeReady: Boolean,
    isVitronSuiteEnabled: Boolean,
    onOpenApps: () -> Unit,
    onOpenVitronSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onShowPairAnother: () -> Unit,
    onDisconnect: () -> Unit
) {
    // Live clock tick every 5s so relative timestamps ("Just now", "10s ago") stay fresh + pulse decays
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(tvUiState.lastActivityPulseMs) {
        nowMs = System.currentTimeMillis()
        while (true) {
            delay(2_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val isPulsing = (nowMs - tvUiState.lastActivityPulseMs) < 1_800L
    val dotColor by animateColorAsState(
        targetValue = if (isPulsing) BeamColors.Accent else BeamColors.StatusOk,
        label = "pulseDot"
    )

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // LEFT COLUMN (1.08f): Active Phone Hero + Live Incoming Feedback Feed + Controls
        Column(
            modifier = Modifier.weight(1.08f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Hero Connected Banner
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(dotColor)
                            )
                            StatusPill(text = "CONNECTED", tone = StatusTone.OK, isTv = true)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = tvIp,
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = phoneName,
                        color = BeamColors.InkPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (phoneIp.isNotBlank()) "$netLinkType · Controlling TV ($phoneIp)"
                        else "$netLinkType · Controlling this TV",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Live Incoming Activity Feed (immediate feedback for every phone tap, paste, cast, or link!)
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Live Activity", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (isPulsing) "Receiving…" else "Listening",
                            color = if (isPulsing) BeamColors.Accent else BeamColors.StatusOk,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    if (tvUiState.recentEvents.isEmpty()) {
                        Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                            Text(
                                text = "Ready! Try pressing Volume, sending text, mirroring your screen, or playing a movie from your phone.",
                                color = BeamColors.InkSecondary,
                                fontSize = 16.sp,
                                lineHeight = 24.sp
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            tvUiState.recentEvents.take(4).forEach { ev ->
                                LiveEventRow(ev = ev, nowMs = nowMs)
                            }
                        }
                    }
                }
            }

            // Bottom Action Row: Pair Another Phone + Disconnect
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TvFocusableSurface(
                    onClick = onShowPairAnother,
                    defaultFill = BeamColors.Surface2,
                    contentPadding = 13.dp,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "Pair Another Phone",
                        color = BeamColors.InkPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TvFocusableSurface(
                    onClick = onDisconnect,
                    defaultFill = BeamColors.StatusErrSoft,
                    contentPadding = 13.dp
                ) { isFocused ->
                    Text(
                        text = "Disconnect",
                        color = if (isFocused) BeamColors.InkPrimary else BeamColors.StatusErr,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        // RIGHT COLUMN (0.92f): Ready Capabilities + Quick TV Actions
        Column(
            modifier = Modifier.weight(0.92f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.weight(1f).fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(18.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Ready on TV", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CapabilityStatusLine(
                            label = "Typing",
                            status = if (imeReady) "Ready" else "Set up",
                            ok = imeReady
                        )
                        CapabilityStatusLine(
                            label = "Movie Cast",
                            status = tvUiState.lastSpeedMbps?.let { "${"%.0f".format(it)} Mbps" } ?: "Ready",
                            ok = true
                        )
                        CapabilityStatusLine(
                            label = "Volume",
                            status = "Ready",
                            ok = true
                        )
                        CapabilityStatusLine(
                            label = "Web Share",
                            status = "Ready",
                            ok = true
                        )
                    }

                    Text(
                        text = "Cast movies, Drive videos, or mirror your screen from $phoneName.",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Quick TV Jumps
            TvFocusableSurface(
                onClick = onOpenApps,
                defaultFill = BeamColors.Surface1,
                contentPadding = 14.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Open All Installed Apps",
                    color = BeamColors.InkPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TvFocusableSurface(
                onClick = if (isVitronSuiteEnabled) onOpenVitronSetup else onOpenSettings,
                defaultFill = BeamColors.Surface1,
                contentPadding = 14.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isVitronSuiteEnabled) "Open Smart TV Tools" else "Open TV Settings",
                    color = BeamColors.InkPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LiveEventRow(ev: TvActivityEvent, nowMs: Long) {
    val ageSec = ((nowMs - ev.timestampMs) / 1000L).coerceAtLeast(0L)
    val ageText = when {
        ageSec < 5 -> "Just now"
        ageSec < 60 -> "${ageSec}s ago"
        else -> "${ageSec / 60}m ago"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(BeamColors.Surface2)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = ev.category,
                color = BeamColors.Accent,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = ev.summary,
                color = BeamColors.InkPrimary,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(text = ageText, color = BeamColors.InkSecondary, fontSize = 16.sp)
    }
}

@Composable
private fun CapabilityStatusLine(label: String, status: String, ok: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = BeamColors.InkPrimary,
            fontSize = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        StatusPill(text = status, tone = if (ok) StatusTone.OK else StatusTone.WARN, isTv = true)
    }
}

@Composable
private fun TvPairingView(
    tvName: String,
    isVitronSuiteEnabled: Boolean,
    netLinkType: String,
    tvIp: String,
    currentPin: String,
    imeReady: Boolean,
    qrBitmap: android.graphics.Bitmap?,
    onRegeneratePin: () -> Unit,
    onOpenVitronSetup: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onOpenKeyboardSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1.12f).fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = tvName,
                        color = BeamColors.InkPrimary,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isVitronSuiteEnabled) {
                        StatusPill(text = "Smart TV", tone = StatusTone.OK, isTv = true)
                    }
                }
                Text(
                    text = "Open BeamDeck on your phone on the same Wi-Fi to connect",
                    color = BeamColors.InkSecondary,
                    fontSize = 17.sp,
                    lineHeight = 23.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                TvFocusableSurface(
                    onClick = onOpenNetworkSettings,
                    defaultFill = if (tvIp != "0.0.0.0") BeamColors.StatusOkSoft else BeamColors.StatusErrSoft,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = 10.dp
                ) { isFocused ->
                    Text(
                        text = if (tvIp != "0.0.0.0") {
                            "$netLinkType · $tvIp · Ready"
                        } else {
                            "No Wi-Fi / LAN — Press OK for Network"
                        },
                        color = when {
                            isFocused -> BeamColors.InkPrimary
                            tvIp != "0.0.0.0" -> BeamColors.StatusOk
                            else -> BeamColors.StatusErr
                        },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "TV PAIRING CODE",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.5.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = currentPin.chunked(1).joinToString(" "),
                            color = BeamColors.InkPrimary,
                            fontSize = 38.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 2.sp,
                            maxLines = 1
                        )
                        TvFocusableSurface(
                            onClick = onRegeneratePin,
                            defaultFill = BeamColors.Surface2,
                            contentPadding = 12.dp
                        ) {
                            Text("New Code", color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TvReadinessCard(
                    title = "Direct Typing",
                    ready = imeReady,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenKeyboardSettings
                )
                TvReadinessCard(
                    title = if (isVitronSuiteEnabled) "TV Tools" else "Cast & Remote",
                    ready = true,
                    modifier = Modifier.weight(1f),
                    onClick = if (isVitronSuiteEnabled) onOpenVitronSetup else onOpenNetworkSettings
                )
            }
        }

        HardwareCard(
            fill = BeamColors.Surface1,
            modifier = Modifier.weight(0.88f).fillMaxHeight()
        ) {
            Column(
                modifier = Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .sizeIn(maxWidth = 216.dp, maxHeight = 216.dp)
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(BeamColors.QrCanvas)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (qrBitmap != null) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "Scan with BeamDeck on your phone",
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("QR Unavailable", color = BeamColors.QrInk, fontSize = 16.sp)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    text = "Scan with BeamDeck",
                    color = BeamColors.InkPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Instant pairing on your phone",
                    color = BeamColors.InkSecondary,
                    fontSize = 16.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun TvReadinessCard(
    title: String,
    ready: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier,
        defaultFill = BeamColors.Surface1,
        contentPadding = 14.dp
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = title,
                color = BeamColors.InkPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            StatusPill(
                text = if (ready) "Ready" else "Set up",
                tone = if (ready) StatusTone.OK else StatusTone.WARN,
                isTv = true
            )
        }
    }
}
