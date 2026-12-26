package com.beamdeck.app.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamdeck.app.net.TvAppInfo
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.StatusPill
import com.beamdeck.app.ui.theme.StatusTone
import com.beamdeck.app.ui.theme.TvFocusableSurface
import com.beamdeck.app.vitron.VitronSystemHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Universal TV App Launcher (shows BOTH Leanback TV apps AND sideloaded phone apps hidden by Vitron stock home!).
 * Single focus stop per card; OK launches, Hold-OK or Menu opens auto-focused Options dialog.
 */
@Composable
fun TvAppsScreen() {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<TvAppInfo>>(emptyList()) }
    var filterIdx by remember { mutableIntStateOf(0) }
    var menuTarget by remember { mutableStateOf<TvAppInfo?>(null) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            VitronSystemHub.loadAllLaunchableApps(context)
        }
    }

    val filtered = remember(apps, filterIdx) {
        when (filterIdx) {
            1 -> apps.filter { it.isLeanbackTvApp }
            2 -> apps.filter { !it.isLeanbackTvApp }
            else -> apps
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("All Installed Apps", color = BeamColors.InkPrimary, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
            Text(
                text = "Includes sideloaded apps hidden from your TV home screen · Hold OK or press Menu for Info or Uninstall",
                color = BeamColors.InkSecondary,
                fontSize = 16.sp
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf(
                "All (${apps.size})",
                "TV Apps (${apps.count { it.isLeanbackTvApp }})",
                "Sideloaded (${apps.count { !it.isLeanbackTvApp }})"
            ).forEachIndexed { idx, label ->
                TvFocusableSurface(
                    onClick = { filterIdx = idx },
                    selected = filterIdx == idx,
                    shape = RoundedCornerShape(999.dp),
                    defaultFill = BeamColors.Surface1,
                    contentPadding = 12.dp
                ) {
                    Text(
                        text = label,
                        color = BeamColors.InkPrimary,
                        fontSize = 16.sp,
                        fontWeight = if (filterIdx == idx) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 190.dp),
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items(filtered, key = { it.packageName }) { app ->
                TvFocusableSurface(
                    onClick = { VitronSystemHub.launchApp(context, app.packageName) },
                    onMenuOrLongPress = { menuTarget = app },
                    defaultFill = BeamColors.Surface1,
                    contentPadding = 16.dp
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(BeamColors.Surface2),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = app.label.take(1).uppercase(),
                                    color = BeamColors.Accent,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            StatusPill(
                                text = if (app.isLeanbackTvApp) "TV" else "Sideloaded",
                                tone = if (app.isLeanbackTvApp) StatusTone.NEUTRAL else StatusTone.WARN,
                                isTv = true
                            )
                        }
                        Text(
                            text = app.label,
                            color = BeamColors.InkPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    // Auto-focused App Options Dialog (Open / App Info / Uninstall / Close)
    menuTarget?.let { app ->
        val firstOptionFocus = remember { FocusRequester() }
        LaunchedEffect(app.packageName) {
            runCatching { firstOptionFocus.requestFocus() }
        }
        AlertDialog(
            onDismissRequest = { menuTarget = null },
            containerColor = BeamColors.Surface1,
            title = { Text(app.label, color = BeamColors.InkPrimary, fontSize = 22.sp, fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvFocusableSurface(
                        onClick = {
                            menuTarget = null
                            VitronSystemHub.launchApp(context, app.packageName)
                        },
                        defaultFill = BeamColors.Accent,
                        modifier = Modifier.fillMaxWidth().focusRequester(firstOptionFocus)
                    ) { isFocused ->
                        Text(
                            text = "Open App",
                            color = if (isFocused) BeamColors.InkPrimary else BeamColors.OnAccent,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    TvFocusableSurface(
                        onClick = {
                            menuTarget = null
                            VitronSystemHub.openAppInfo(context, app.packageName)
                        },
                        defaultFill = BeamColors.Surface2,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("App Info & Clear Cache", color = BeamColors.InkPrimary, fontSize = 18.sp)
                    }
                    TvFocusableSurface(
                        onClick = {
                            menuTarget = null
                            VitronSystemHub.requestUninstallApp(context, app.packageName)
                        },
                        defaultFill = BeamColors.StatusErrSoft,
                        modifier = Modifier.fillMaxWidth()
                    ) { isFocused ->
                        Text(
                            text = "Uninstall App",
                            color = if (isFocused) BeamColors.InkPrimary else BeamColors.StatusErr,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    TvFocusableSurface(
                        onClick = { menuTarget = null },
                        defaultFill = BeamColors.Surface2,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Close", color = BeamColors.InkSecondary, fontSize = 18.sp)
                    }
                }
            },
            confirmButton = {}
        )
    }
}
