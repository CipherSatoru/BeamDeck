package com.beamdeck.app.ui.tv

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.tv.TvCompanionService
import com.beamdeck.app.tv.TvLiveUiState
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.HardwareCard
import com.beamdeck.app.ui.theme.StatusPill
import com.beamdeck.app.ui.theme.StatusTone
import com.beamdeck.app.ui.theme.TvFocusableSurface
import com.beamdeck.app.vitron.DiscoveredRomActivity
import com.beamdeck.app.vitron.NightDimmerController
import com.beamdeck.app.vitron.VitronDevOptionsUnlocker
import com.beamdeck.app.vitron.VitronPermId
import com.beamdeck.app.vitron.VitronPermissionItem
import com.beamdeck.app.vitron.VitronPermissionManager
import com.beamdeck.app.vitron.VitronRomExplorer
import com.beamdeck.app.vitron.VitronSystemHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Smart TV Tools — EXCLUSIVELY rendered on verified Vitron TVs (NEVER on Phones).
 * Hardened for real stripped Wisdom Share / CVTE Android 11 (1 GB RAM) Vitron TVs:
 * - Honestly shows Active / Built-In / Needed / Removed by TV firmware
 * - Deep Runtime ROM Activity Scanner discovers & launches hidden exported system screens on THIS TV
 * - Includes Vitron Factory Menu remote codes (Menu -> 1147, Source -> 2580) & ADB unlock guide
 */
@Composable
fun TvVitronSuiteScreen(
    prefs: PrefsStore,
    tvUiState: TvLiveUiState,
    initialSubTab: Int = 0
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    var subTab by remember(initialSubTab) { mutableIntStateOf(initialSubTab) }
    var feedbackBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // message to isWarn
    var refreshTick by remember { mutableIntStateOf(0) }
    var scannedActivities by remember { mutableStateOf<List<DiscoveredRomActivity>>(emptyList()) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
                TvCompanionService.instance?.broadcastStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(refreshTick) {
        scannedActivities = withContext(Dispatchers.IO) {
            VitronRomExplorer.scanHiddenRomActivities(context)
        }
    }

    val permissions = remember(refreshTick, tvUiState) {
        VitronPermissionManager.getAllApplicablePermissions(context)
    }
    val devStatus = remember(refreshTick) {
        VitronDevOptionsUnlocker.inspectStatus(context, prefs)
    }
    val health = remember(refreshTick) {
        VitronSystemHub.captureSystemHealth(context)
    }

    LaunchedEffect(subTab) { refreshTick++ }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Smart TV Tools", color = BeamColors.InkPrimary, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("Setup & Fix", "Comfort", "TV Settings", "Developer").forEachIndexed { idx, label ->
                TvFocusableSurface(
                    onClick = { subTab = idx; refreshTick++ },
                    selected = subTab == idx,
                    shape = RoundedCornerShape(999.dp),
                    defaultFill = BeamColors.Surface1,
                    contentPadding = 11.dp
                ) {
                    Text(
                        text = label,
                        color = BeamColors.InkPrimary,
                        fontSize = 16.sp,
                        fontWeight = if (subTab == idx) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }

        feedbackBanner?.let { (msg, isWarn) ->
            HardwareCard(fill = if (isWarn) BeamColors.StatusWarnSoft else BeamColors.Surface2, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = msg,
                    color = if (isWarn) BeamColors.StatusWarn else BeamColors.StatusOk,
                    fontSize = 16.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                )
            }
        }

        when (subTab) {
            0 -> VitronSetupFixTab(
                permissions = permissions,
                discoveredCount = scannedActivities.size,
                onForceRequest = { perm ->
                    val outcome = VitronPermissionManager.forceRequestPermission(context, perm.id, activity)
                    feedbackBanner = outcome.message to !outcome.opened
                    refreshTick++
                },
                onSecondaryAction = { perm ->
                    val outcome = when (perm.id) {
                        VitronPermId.KEYBOARD_IME -> VitronPermissionManager.showInputMethodPicker(context)
                        else -> VitronPermissionManager.openAppDetails(context)
                    }
                    feedbackBanner = outcome.message to !outcome.opened
                    refreshTick++
                },
                onOpenHiddenScanner = { subTab = 2 },
                onRefresh = {
                    refreshTick++
                    TvCompanionService.instance?.broadcastStatus()
                }
            )

            1 -> VitronComfortTab(
                prefs = prefs,
                tvUiState = tvUiState,
                onFeedback = { feedbackBanner = it to false }
            )

            2 -> VitronHiddenSettingsTab(
                scannedActivities = scannedActivities,
                onFeedback = { msg, ok -> feedbackBanner = msg to !ok }
            )

            3 -> VitronDeveloperAndInfoTab(
                prefs = prefs,
                devStatus = devStatus,
                health = health,
                onFeedback = { msg, ok ->
                    feedbackBanner = msg to !ok
                    refreshTick++
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VitronSetupFixTab(
    permissions: List<VitronPermissionItem>,
    discoveredCount: Int,
    onForceRequest: (VitronPermissionItem) -> Unit,
    onSecondaryAction: (VitronPermissionItem) -> Unit,
    onOpenHiddenScanner: () -> Unit,
    onRefresh: () -> Unit
) {
    val essential = permissions.filter { it.isEssential }
    val optional = permissions.filter { !it.isEssential }
    val nextActionable = essential.firstOrNull { !it.isGranted && it.supportedByRom }
        ?: optional.firstOrNull { !it.isGranted && it.supportedByRom }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val missingEssentialCount = essential.count { !it.isGranted }
                    Text(
                        text = if (missingEssentialCount == 0) "Core TV Setup Ready" else "$missingEssentialCount Essential Items Left",
                        color = BeamColors.InkPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Bypasses your TV's stripped menu to open hidden Android settings when present, and uses built-in workarounds where firmware removed menus.",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (nextActionable != null) {
                            TvFocusableSurface(
                                onClick = { onForceRequest(nextActionable) },
                                defaultFill = BeamColors.Accent,
                                contentPadding = 13.dp
                            ) { isFocused ->
                                Text(
                                    text = "Fix Next Item",
                                    color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        TvFocusableSurface(
                            onClick = onOpenHiddenScanner,
                            defaultFill = BeamColors.Surface2,
                            contentPadding = 13.dp
                        ) {
                            Text("Hidden TV Menus ($discoveredCount)", color = BeamColors.InkPrimary, fontSize = 16.sp)
                        }
                        TvFocusableSurface(
                            onClick = onRefresh,
                            defaultFill = BeamColors.Surface2,
                            contentPadding = 13.dp
                        ) {
                            Text("Re-Check", color = BeamColors.InkPrimary, fontSize = 16.sp)
                        }
                    }
                }
            }
        }

        item {
            Text("Essential (${essential.size})", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }
        items(essential, key = { it.id.name }) { item ->
            PermissionRescueRow(item, onForceRequest, onSecondaryAction)
        }

        if (optional.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text("Optional & Built-In Workarounds", color = BeamColors.InkSecondary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
            items(optional, key = { it.id.name }) { item ->
                PermissionRescueRow(item, onForceRequest, onSecondaryAction)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionRescueRow(
    item: VitronPermissionItem,
    onForceRequest: (VitronPermissionItem) -> Unit,
    onSecondaryAction: (VitronPermissionItem) -> Unit
) {
    HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(item.title, color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                val (pillLabel, pillTone) = when {
                    item.isGranted -> "Active" to StatusTone.OK
                    !item.supportedByRom && item.builtInWorkaround != null -> "Built-In Mode" to StatusTone.OK
                    !item.supportedByRom -> "Hidden by TV" to StatusTone.NEUTRAL
                    else -> "Needed" to StatusTone.WARN
                }
                StatusPill(text = pillLabel, tone = pillTone, isTv = true)
            }
            Text(item.subtitle, color = BeamColors.InkSecondary, fontSize = 16.sp)
            if (!item.isGranted && item.builtInWorkaround != null) {
                Text(item.builtInWorkaround, color = BeamColors.StatusOk, fontSize = 16.sp)
            }
            if (!item.isGranted && item.guidanceHint != null) {
                Text(item.guidanceHint, color = BeamColors.StatusWarn, fontSize = 16.sp)
            }

            if (item.supportedByRom || item.secondaryActionLabel != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (item.supportedByRom) {
                        TvFocusableSurface(
                            onClick = { onForceRequest(item) },
                            defaultFill = if (item.isGranted) BeamColors.Surface2 else BeamColors.Accent,
                            contentPadding = 12.dp
                        ) { isFocused ->
                            Text(
                                text = if (item.isGranted) "Open Settings" else "Force Open",
                                color = if (item.isGranted || isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    if (item.secondaryActionLabel != null) {
                        TvFocusableSurface(
                            onClick = { onSecondaryAction(item) },
                            defaultFill = BeamColors.Surface2,
                            contentPadding = 12.dp
                        ) {
                            Text(item.secondaryActionLabel, color = BeamColors.InkPrimary, fontSize = 16.sp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VitronComfortTab(
    prefs: PrefsStore,
    tvUiState: TvLiveUiState,
    onFeedback: (String) -> Unit
) {
    val context = LocalContext.current
    val lowRamRestricted = remember { VitronPermissionManager.isLowRamOverlayRestricted(context) }
    var autoBoot by remember { mutableStateOf(prefs.autoStartOnBoot) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Night Dimmer", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        TvFocusableSurface(
                            onClick = {
                                val nextWarm = !prefs.nightWarmFilter
                                prefs.nightWarmFilter = nextWarm
                                NightDimmerController.apply(context, prefs.nightDimmerLevel, nextWarm)
                                onFeedback(if (nextWarm) "Warm evening tint ON." else "Neutral dark tint ON.")
                            },
                            selected = tvUiState.warmFilter,
                            defaultFill = BeamColors.Surface2,
                            contentPadding = 10.dp
                        ) {
                            Text(
                                text = if (tvUiState.warmFilter) "Warm Tint: ON" else "Warm Tint: OFF",
                                color = BeamColors.InkPrimary,
                                fontSize = 16.sp
                            )
                        }
                    }
                    Text(
                        text = if (lowRamRestricted) {
                            "Works right away inside BeamDeck and the Movie Player (Android 11 1 GB restricts system-wide overlays)."
                        } else {
                            "Softens harsh TV brightness at night—works right away inside BeamDeck & Movie Player, and across all apps if overlay is allowed."
                        },
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        listOf(0f to "Off", 0.2f to "20%", 0.4f to "40%", 0.58f to "60%", 0.7f to "70%").forEach { (lvl, lbl) ->
                            val selected = kotlin.math.abs(tvUiState.dimmerLevel - lvl) < 0.05f
                            TvFocusableSurface(
                                onClick = {
                                    prefs.nightDimmerLevel = lvl
                                    val systemApplied = NightDimmerController.apply(context, lvl, prefs.nightWarmFilter)
                                    TvCompanionService.instance?.broadcastStatus()
                                    onFeedback(
                                        when {
                                            lvl <= 0.01f -> "Night Dimmer turned off."
                                            systemApplied -> "Night Dimmer set to $lbl across your TV."
                                            else -> "Night Dimmer set to $lbl inside BeamDeck & Movie Player."
                                        }
                                    )
                                },
                                selected = selected,
                                defaultFill = BeamColors.Surface2,
                                contentPadding = 12.dp
                            ) {
                                Text(lbl, color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("TV Sleep Timer", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        if (tvUiState.sleepMinutesRemaining > 0) {
                            StatusPill("${tvUiState.sleepMinutesRemaining} min left", StatusTone.OK, isTv = true)
                        }
                    }
                    Text(
                        text = "Stops playback, dims the screen dark, and returns Home after the timer ends.",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 60 to "60 min", 90 to "90 min").forEach { (mins, lbl) ->
                            TvFocusableSurface(
                                onClick = {
                                    TvCompanionService.instance?.startSleepTimer(mins)
                                    onFeedback(if (mins > 0) "Sleep Timer set for $mins minutes." else "Sleep Timer turned off.")
                                },
                                selected = tvUiState.sleepMinutesRemaining == mins && mins > 0,
                                defaultFill = BeamColors.Surface2,
                                contentPadding = 12.dp
                            ) {
                                Text(lbl, color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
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
                        val next = !tvUiState.keepAwake
                        TvCompanionService.instance?.applyKeepAwake(next)
                        onFeedback(if (next) "TV will stay awake." else "Normal TV sleep restored.")
                    },
                    selected = tvUiState.keepAwake,
                    defaultFill = BeamColors.Surface1,
                    modifier = Modifier.weight(1f),
                    contentPadding = 16.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Keep TV Awake", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (tvUiState.keepAwake) "Active — prevents auto-dimming" else "Off — uses TV timeout",
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp
                        )
                    }
                }

                TvFocusableSurface(
                    onClick = {
                        autoBoot = !autoBoot
                        prefs.autoStartOnBoot = autoBoot
                        onFeedback(if (autoBoot) "BeamDeck will start automatically when TV turns on." else "Auto-start on boot disabled.")
                    },
                    selected = autoBoot,
                    defaultFill = BeamColors.Surface1,
                    modifier = Modifier.weight(1f),
                    contentPadding = 16.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Start When TV Turns On", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (autoBoot) "Enabled — ready automatically" else "Disabled",
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VitronHiddenSettingsTab(
    scannedActivities: List<DiscoveredRomActivity>,
    onFeedback: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val shortcuts = remember { VitronSystemHub.getHiddenSettingsShortcuts() }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Direct Android Settings Shortcuts", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        }

        items(shortcuts.chunked(2)) { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                pair.forEach { item ->
                    TvFocusableSurface(
                        onClick = {
                            val outcome = VitronSystemHub.launchShortcut(context, item)
                            onFeedback(outcome.message, outcome.opened)
                        },
                        defaultFill = BeamColors.Surface1,
                        contentPadding = 14.dp,
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(item.title, color = BeamColors.InkPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(item.subtitle, color = BeamColors.InkSecondary, fontSize = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }

        // Deep ROM Scanner results: REAL exported system/factory/settings activities found on THIS TV!
        item {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Hidden System Screens Found on This TV (${scannedActivities.size})",
                color = BeamColors.InkPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Live scan of every hidden Settings, Developer, and Factory menu actually installed on this TV firmware. Press OK to try opening any screen.",
                color = BeamColors.InkSecondary,
                fontSize = 16.sp
            )
        }

        if (scannedActivities.isEmpty()) {
            item {
                HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No extra exported system activities found. Use your TV remote Factory Menu code (Menu → 1147 or Source → 2580) in the Developer tab.",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(scannedActivities.take(30), key = { "${it.packageName}/${it.className}" }) { act ->
                TvFocusableSurface(
                    onClick = {
                        val outcome = VitronRomExplorer.launchDiscoveredActivity(context, act)
                        onFeedback(outcome.message, outcome.opened)
                    },
                    defaultFill = BeamColors.Surface1,
                    contentPadding = 14.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(act.label, color = BeamColors.InkPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(act.packageName, color = BeamColors.InkSecondary, fontSize = 16.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        StatusPill(
                            text = act.category,
                            tone = if (act.category == "Developer" || act.category == "Factory") StatusTone.WARN else StatusTone.NEUTRAL,
                            isTv = true
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VitronDeveloperAndInfoTab(
    prefs: PrefsStore,
    devStatus: com.beamdeck.app.vitron.DevOptionsStatus,
    health: com.beamdeck.app.vitron.SystemHealthSnapshot,
    onFeedback: (String, Boolean) -> Unit
) {
    val context = LocalContext.current
    var showAdvancedAdb by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Hidden Developer Options Unlocker Card
        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Smart TV Developer Options", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                        StatusPill(
                            text = if (devStatus.developerOptionsEnabled) "Unlocked" else "Locked by TV",
                            tone = if (devStatus.developerOptionsEnabled) StatusTone.OK else StatusTone.WARN,
                            isTv = true
                        )
                    }
                    Text(
                        text = if (devStatus.aospSettingsInstalled) {
                            "Hidden Android Settings detected underneath your TV menu! Try Step 1 (About TV → Build 7×) then Step 2."
                        } else {
                            "This TV firmware stripped Android's Developer UI. Try Step 2 below, or use your TV Remote Factory Menu code to turn on ADB Debugging."
                        },
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        TvFocusableSurface(
                            onClick = {
                                val res = VitronDevOptionsUnlocker.openBuildNumberAboutScreen(context, prefs)
                                onFeedback(res.message, res.opened)
                            },
                            defaultFill = BeamColors.Surface2,
                            contentPadding = 13.dp
                        ) {
                            Text("Step 1: About TV (Tap Build 7×)", color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        }
                        TvFocusableSurface(
                            onClick = {
                                val res = VitronDevOptionsUnlocker.openHiddenDeveloperOptions(context, prefs)
                                onFeedback(res.message, res.opened)
                            },
                            defaultFill = BeamColors.Accent,
                            contentPadding = 13.dp
                        ) { isFocused ->
                            Text(
                                text = "Step 2: Open Developer Options",
                                color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (devStatus.hasWriteSecureSettings) {
                            TvFocusableSurface(
                                onClick = {
                                    val res = VitronDevOptionsUnlocker.setDirectDeveloperMode(
                                        context,
                                        prefs,
                                        !devStatus.developerOptionsEnabled
                                    )
                                    onFeedback(res.message, res.opened)
                                },
                                defaultFill = BeamColors.StatusOkSoft,
                                contentPadding = 13.dp
                            ) { isFocused ->
                                Text(
                                    text = if (devStatus.developerOptionsEnabled) "Disable Directly" else "Unlock Directly",
                                    color = if (isFocused) BeamColors.InkPrimary else BeamColors.StatusOk,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // Directly launchable Factory / Engineering activities discovered on THIS TV
                    if (devStatus.discoveredFactoryActivities.isNotEmpty()) {
                        Text("Detected Factory Menus on This TV:", color = BeamColors.StatusWarn, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            devStatus.discoveredFactoryActivities.take(6).forEach { act ->
                                TvFocusableSurface(
                                    onClick = {
                                        val res = VitronRomExplorer.launchDiscoveredActivity(context, act)
                                        onFeedback(res.message, res.opened)
                                    },
                                    defaultFill = BeamColors.Surface2,
                                    contentPadding = 11.dp
                                ) {
                                    Text(act.label, color = BeamColors.InkPrimary, fontSize = 16.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Vitron Wisdom Share Remote Factory Menu Codes (always works on CVTE/MStar/Wisdom Share Vitron TVs!)
        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("TV Remote Secret Factory Menu (Enable ADB)", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "On Smart TVs where Developer Settings is missing, press these buttons on your physical TV remote from TV/Live screen to open the hidden Factory Menu and switch ADB / Debug ON:",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp
                    )
                    VitronRomExplorer.VITRON_FACTORY_CODES.forEach { (code, desc) ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(text = code, tone = StatusTone.WARN, isTv = true)
                            Text(desc, color = BeamColors.InkPrimary, fontSize = 16.sp, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        // System Health
        item {
            HardwareCard(fill = BeamColors.Surface1, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("TV Memory & Storage", color = BeamColors.InkPrimary, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    val usedRam = (health.totalRamMb - health.freeRamMb).coerceAtLeast(0L)
                    val ramFrac = (usedRam.toFloat() / health.totalRamMb.toFloat()).coerceIn(0f, 1f)
                    Text("RAM: ${health.freeRamMb} MB free of ${health.totalRamMb} MB", color = BeamColors.InkSecondary, fontSize = 16.sp)
                    LinearProgressIndicator(
                        progress = { ramFrac },
                        color = if (ramFrac > 0.85f) BeamColors.StatusWarn else BeamColors.Accent,
                        trackColor = BeamColors.Surface3,
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(999.dp))
                    )
                    val usedStorage = (health.totalStorageGb - health.freeStorageGb).coerceAtLeast(0f)
                    val storFrac = if (health.totalStorageGb > 0f) (usedStorage / health.totalStorageGb).coerceIn(0f, 1f) else 0f
                    Text(
                        text = "Storage: ${"%.1f".format(health.freeStorageGb)} GB free of ${"%.1f".format(health.totalStorageGb)} GB",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp
                    )
                    LinearProgressIndicator(
                        progress = { storFrac },
                        color = BeamColors.StatusOk,
                        trackColor = BeamColors.Surface3,
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(999.dp))
                    )
                    Text(
                        text = "Android ${health.androidVersion} (API ${health.apiLevel}) · ${health.screenRes} · ${health.primaryAbi}",
                        color = BeamColors.InkSecondary,
                        fontSize = 16.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // Expandable Advanced (ADB) Section
        item {
            TvFocusableSurface(
                onClick = { showAdvancedAdb = !showAdvancedAdb },
                defaultFill = BeamColors.Surface1,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = 16.dp
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = if (showAdvancedAdb) "Hide Advanced (ADB) Commands" else "Advanced (ADB) Unlock Commands",
                        color = BeamColors.InkPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (showAdvancedAdb) {
                        Text(
                            text = "Once ADB is turned on (via USB or TV Factory Menu), run these from a computer to unlock Developer Options and Remote Accessibility:",
                            color = BeamColors.InkSecondary,
                            fontSize = 16.sp
                        )
                        VitronRomExplorer.ADB_UNLOCK_COMMANDS.forEach { (title, cmd) ->
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(title, color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                                Text(cmd, color = BeamColors.Accent, fontSize = 16.sp, fontFamily = FontFamily.Monospace)
                            }
                        }
                    }
                }
            }
        }
    }
}
