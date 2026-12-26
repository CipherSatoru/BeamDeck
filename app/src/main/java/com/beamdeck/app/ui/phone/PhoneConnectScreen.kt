package com.beamdeck.app.ui.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamdeck.app.cast.PhoneMediaHostService
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.net.BeamDeckPorts
import com.beamdeck.app.net.ConnectionPhase
import com.beamdeck.app.net.DiscoveredTv
import com.beamdeck.app.net.PhoneClientState
import com.beamdeck.app.net.PhoneControlClient
import com.beamdeck.app.net.PhoneLanScanner
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.HardwareCard
import com.beamdeck.app.ui.theme.SectionHeader
import com.beamdeck.app.ui.theme.StatusPill
import com.beamdeck.app.ui.theme.StatusTone
import kotlinx.coroutines.launch

/**
 * Connect Tab (Phone Mode):
 * - Auto-opens 4-digit PIN modal if a remembered TV token is rejected (no dead-end auth loop!)
 * - Forget button on Remembered TVs
 * - Feedback banner visible for ALL TVs (Vitron and non-Vitron)
 * - 360dp-safe button contentPadding with ellipsis
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneConnectScreen(
    clientState: PhoneClientState,
    client: PhoneControlClient,
    prefs: PrefsStore,
    onLaunchQrScanner: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isConnected = clientState.phase == ConnectionPhase.CONNECTED

    var scanning by remember { mutableStateOf(false) }
    var discovered by remember { mutableStateOf<List<DiscoveredTv>>(emptyList()) }
    var savedTvs by remember { mutableStateOf(prefs.getSavedTvs()) }

    var pendingPinTarget by remember { mutableStateOf<Triple<String, Int, String>?>(null) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showHiddenMenusSheet by remember { mutableStateOf(false) }

    fun triggerScan() {
        if (scanning) return
        scanning = true
        scope.launch {
            discovered = PhoneLanScanner.scanForTvs(context)
            savedTvs = prefs.getSavedTvs()
            scanning = false
        }
    }

    LaunchedEffect(Unit) { triggerScan() }

    // Auto-open PIN modal when a stale remembered authToken fails AUTH_ERR!
    LaunchedEffect(clientState.phase, clientState.authError) {
        if (clientState.phase == ConnectionPhase.CONNECTED) {
            savedTvs = prefs.getSavedTvs()
            pendingPinTarget = null
        } else if (clientState.phase == ConnectionPhase.AUTH_ERROR &&
            clientState.usedSavedToken &&
            clientState.tvIp.isNotBlank() &&
            pendingPinTarget == null
        ) {
            pendingPinTarget = Triple(clientState.tvIp, clientState.tvPort, clientState.tvName.ifBlank { clientState.tvIp })
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(BeamColors.Canvas)
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (isConnected) {
            item {
                HardwareCard(fill = BeamColors.Surface1) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(clientState.tvName, color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(clientState.tvIp, color = BeamColors.InkSecondary, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                            }
                            StatusPill(
                                text = "Connected",
                                tone = StatusTone.OK
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val url = PhoneMediaHostService.ensureSpeedTestUrl(
                                        context,
                                        preferredLocalIp = client.localIpForConnectedTv()
                                    )
                                    if (url != null) client.requestSpeedTest(url)
                                },
                                modifier = Modifier.weight(1f).height(44.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                shape = RoundedCornerShape(11.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                            ) {
                                Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(18.dp), tint = BeamColors.Accent)
                                Spacer(Modifier.width(6.dp))
                                Text("4K Speed Check", fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Button(
                                onClick = { client.disconnect() },
                                modifier = Modifier.height(44.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                shape = RoundedCornerShape(11.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BeamColors.StatusErrSoft, contentColor = BeamColors.StatusErr)
                            ) {
                                Text("Disconnect", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }

                        val st = clientState.speedTest
                        if (st.running) {
                            Text("Measuring local Wi-Fi speed to your TV…", color = BeamColors.InkSecondary, fontSize = 13.sp)
                        } else if (st.mbps != null) {
                            val verdict = when {
                                st.mbps >= 80.0 -> "Ready for 4K HDR movies with zero lag"
                                st.mbps >= 35.0 -> "Ready for smooth 4K & 1080p movies"
                                else -> "Best for 1080p — move closer to router for 4K"
                            }
                            Text(
                                text = "${"%.0f".format(st.mbps)} Mbps · $verdict",
                                color = if (st.mbps >= 35.0) BeamColors.StatusOk else BeamColors.StatusWarn,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        } else if (st.error != null) {
                            Text(st.error, color = BeamColors.StatusErr, fontSize = 13.sp)
                        }
                    }
                }
            }

            // General TV Action Feedback Banner (visible for ALL TVs, not just Vitron!)
            clientState.lastFeedbackMessage?.let { msg ->
                item {
                    HardwareCard(fill = if (clientState.lastFeedbackIsError) BeamColors.StatusErrSoft else BeamColors.StatusOkSoft) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = msg,
                                color = if (clientState.lastFeedbackIsError) BeamColors.StatusErr else BeamColors.StatusOk,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { client.clearFeedback() }) {
                                Text("Dismiss", color = BeamColors.InkPrimary, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // Remote Smart TV Quick Controls (ONLY visible when connected to a verified Vitron TV!)
            if (clientState.tvStatus.isVitronTv) {
                item {
                    HardwareCard(fill = BeamColors.Surface1) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.Build, contentDescription = null, tint = BeamColors.Accent, modifier = Modifier.size(20.dp))
                                Text("Smart TV Quick Controls", color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                text = "Scan hidden TV menus, open Developer Options, or trigger comfort tools directly from your phone.",
                                color = BeamColors.InkSecondary,
                                fontSize = 13.sp
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        client.requestVitronRomScan()
                                        showHiddenMenusSheet = true
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                                ) {
                                    Text("Hidden TV Menus", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = { client.sendVitronAction("OPEN_DATE_TIME") },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                ) {
                                    Text("TV Date & Time", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { client.sendVitronAction("OPEN_DEV_OPTIONS") },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                ) {
                                    Text("Developer Options", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Button(
                                    onClick = { client.sendVitronAction("OPEN_FULL_SETTINGS") },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                ) {
                                    Text("Full TV Settings", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        val nextLevel = if (clientState.tvStatus.nightDimmerLevel > 0.05f) 0.0 else 0.45
                                        client.sendVitronAction("SET_DIMMER", mapOf("level" to nextLevel, "warm" to true))
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                ) {
                                    Text(
                                        if (clientState.tvStatus.nightDimmerLevel > 0.05f) "Night Dimmer: ON" else "Night Dimmer",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = {
                                        val nextMin = if (clientState.tvStatus.sleepTimerMinutesRemaining > 0) 0 else 30
                                        client.sendVitronAction("SET_SLEEP_TIMER", mapOf("minutes" to nextMin))
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                ) {
                                    Text(
                                        if (clientState.tvStatus.sleepTimerMinutesRemaining > 0) "Sleep: ${clientState.tvStatus.sleepTimerMinutesRemaining}m" else "Sleep 30m",
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Quick Pair Actions: Scan QR + Enter IP
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onLaunchQrScanner,
                    modifier = Modifier.weight(1f).height(48.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Scan TV QR", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = { showManualDialog = true },
                    modifier = Modifier.weight(1f).height(48.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                ) {
                    Text("Enter IP Address", fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        if (clientState.authError != null && pendingPinTarget == null) {
            item {
                HardwareCard(fill = BeamColors.StatusErrSoft) {
                    Text(
                        text = clientState.authError,
                        color = BeamColors.StatusErr,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }

        item {
            SectionHeader(
                title = "TVs on Your Wi-Fi",
                modifier = Modifier.fillMaxWidth(),
                trailing = {
                    Row(
                        modifier = Modifier.clickable { triggerScan() }.padding(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (scanning) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = BeamColors.Accent)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Scan", tint = BeamColors.Accent, modifier = Modifier.size(18.dp))
                        }
                        Text(if (scanning) "Scanning…" else "Refresh", color = BeamColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            )
        }

        if (discovered.isEmpty() && !scanning) {
            item {
                HardwareCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("No TV found automatically yet", color = BeamColors.InkPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "1. Open BeamDeck on your TV.\n2. Make sure your phone and TV are on the same home Wi-Fi.\n3. Tap Scan TV QR above for instant pairing.",
                            color = BeamColors.InkSecondary,
                            fontSize = 13.sp,
                            lineHeight = 20.sp
                        )
                    }
                }
            }
        } else {
            items(discovered, key = { it.ip }) { tv ->
                val remembered = savedTvs.firstOrNull { it.ip == tv.ip }
                TvDeviceRow(
                    title = tv.name,
                    subtitle = tv.ip,
                    badge = if (remembered != null) "Paired" else "Tap to pair",
                    tone = if (remembered != null) StatusTone.OK else StatusTone.NEUTRAL
                ) {
                    if (remembered != null && remembered.authToken.isNotBlank()) {
                        client.connect(tv.ip, tv.port, tv.name, authToken = remembered.authToken)
                    } else {
                        pendingPinTarget = Triple(tv.ip, tv.port, tv.name)
                    }
                }
            }
        }

        if (savedTvs.isNotEmpty()) {
            item {
                SectionHeader(title = "Remembered TVs", modifier = Modifier.fillMaxWidth())
            }
            items(savedTvs, key = { "saved_${it.ip}" }) { saved ->
                TvDeviceRow(
                    title = saved.name,
                    subtitle = saved.ip,
                    badge = "Reconnect",
                    tone = StatusTone.NEUTRAL,
                    onForget = {
                        prefs.removeSavedTv(saved.ip)
                        savedTvs = prefs.getSavedTvs()
                    }
                ) {
                    client.connect(saved.ip, saved.port, saved.name, authToken = saved.authToken)
                }
            }
        }
    }

    if (showHiddenMenusSheet) {
        ModalBottomSheet(
            onDismissRequest = { showHiddenMenusSheet = false },
            containerColor = BeamColors.Surface1,
            contentColor = BeamColors.InkPrimary
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(460.dp).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Text("Hidden TV Menus", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Factory menu on the TV remote: Menu → 1147, Source → 2580, Menu → 2008, Home → 1147. Or tap a screen below to open it on the TV.",
                        color = BeamColors.InkSecondary, fontSize = 13.sp
                    )
                }
                if (clientState.discoveredRomScreens.isEmpty()) {
                    item { Text("Scanning TV…", color = BeamColors.InkMuted, fontSize = 14.sp) }
                }
                items(clientState.discoveredRomScreens, key = { it.packageName + it.className }) { s ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .background(BeamColors.Surface2, RoundedCornerShape(12.dp))
                            .clickable { client.launchVitronRomScreen(s.packageName, s.className) }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(s.label, color = BeamColors.InkPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.width(8.dp))
                        StatusPill(text = s.category, tone = StatusTone.NEUTRAL)
                    }
                }
                item { Spacer(Modifier.height(20.dp)) }
            }
        }
    }

    // 4-Digit PIN Modal (auto-submits on 4th digit + handles stale token re-pairing!)
    pendingPinTarget?.let { (ip, port, name) ->
        var pinInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingPinTarget = null },
            containerColor = BeamColors.Surface1,
            title = { Text("Enter TV Code", color = BeamColors.InkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (clientState.usedSavedToken) {
                            "Your TV asked to pair again. Type the 4-digit code shown on $name:"
                        } else {
                            "Type the 4-digit code shown on $name:"
                        },
                        color = BeamColors.InkSecondary,
                        fontSize = 14.sp
                    )
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { raw ->
                            val clean = raw.filter { it.isDigit() }.take(4)
                            pinInput = clean
                            if (clean.length == 4) {
                                client.connect(ip, port, name, pin = clean)
                            }
                        },
                        placeholder = { Text("e.g. 4829") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    if (clientState.authError != null && !clientState.usedSavedToken) {
                        Text(clientState.authError, color = BeamColors.StatusErr, fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pinInput.length == 4,
                    onClick = { client.connect(ip, port, name, pin = pinInput) }
                ) {
                    Text("Pair", color = BeamColors.Accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingPinTarget = null }) {
                    Text("Cancel", color = BeamColors.InkSecondary)
                }
            }
        )
    }

    if (showManualDialog) {
        var ipText by remember { mutableStateOf("192.168.1.") }
        var pinText by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showManualDialog = false },
            containerColor = BeamColors.Surface1,
            title = { Text("Connect by IP Address", color = BeamColors.InkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Enter the IP address and 4-digit code shown on your TV:", color = BeamColors.InkSecondary, fontSize = 13.sp)
                    OutlinedTextField(
                        value = ipText,
                        onValueChange = { ipText = it.trim() },
                        label = { Text("TV IP Address") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = pinText,
                        onValueChange = { pinText = it.filter { c -> c.isDigit() }.take(4) },
                        label = { Text("4-Digit TV Code") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = ipText.count { it == '.' } == 3 && pinText.length == 4,
                    onClick = {
                        showManualDialog = false
                        client.connect(ipText, BeamDeckPorts.TCP_CONTROL_DEFAULT, ipText, pin = pinText)
                    }
                ) {
                    Text("Connect", color = BeamColors.Accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualDialog = false }) {
                    Text("Cancel", color = BeamColors.InkSecondary)
                }
            }
        )
    }
}

@Composable
private fun TvDeviceRow(
    title: String,
    subtitle: String,
    badge: String,
    tone: StatusTone,
    onForget: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(13.dp),
        color = BeamColors.Surface1,
        border = BorderStroke(1.dp, BeamColors.Surface3),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .background(BeamColors.Surface2, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Tv, contentDescription = null, tint = BeamColors.Accent, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = BeamColors.InkPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = BeamColors.InkSecondary, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
            StatusPill(text = badge, tone = tone)
            if (onForget != null) {
                IconButton(onClick = onForget, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Forget TV", tint = BeamColors.InkMuted, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}
