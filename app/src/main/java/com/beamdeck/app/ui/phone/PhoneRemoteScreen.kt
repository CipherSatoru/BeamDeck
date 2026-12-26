package com.beamdeck.app.ui.phone

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamdeck.app.core.SavedTv
import com.beamdeck.app.net.ConnectionPhase
import com.beamdeck.app.net.PhoneClientState
import com.beamdeck.app.net.PhoneControlClient
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.HardwareCard
import com.beamdeck.app.ui.theme.StatusPill
import com.beamdeck.app.ui.theme.StatusTone
import com.beamdeck.app.ui.theme.holdRepeatClickable

private enum class RemoteSurfaceMode {
    DPAD, TRACKPAD, GAMEPAD
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneRemoteScreen(
    clientState: PhoneClientState,
    client: PhoneControlClient,
    lastSavedTv: SavedTv?,
    onGoToConnect: () -> Unit,
    onReconnectLast: (SavedTv) -> Unit,
    onQuickToggleTheme: () -> Unit,
    onOpenSettingsSheet: () -> Unit
) {
    var mode by remember { mutableStateOf(RemoteSurfaceMode.DPAD) }
    var arcadeProfile by remember { mutableStateOf(false) }
    var showAppsSheet by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val isConnected = clientState.phase == ConnectionPhase.CONNECTED
    val isDark = BeamColors.isDark

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BeamColors.Canvas)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // 1. Compact Top Bar (TV Status + Apps + Light/Dark + Settings) + Clean Mode Selector below
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().height(44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(999.dp))
                        .clickable(onClick = onGoToConnect)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when (clientState.phase) {
                                    ConnectionPhase.CONNECTED -> BeamColors.StatusOk
                                    ConnectionPhase.CONNECTING -> BeamColors.StatusWarn
                                    else -> BeamColors.StatusErr
                                }
                            )
                    )
                    Text(
                        text = if (isConnected) clientState.tvName.ifBlank { "Connected TV" } else "Tap to connect",
                        color = BeamColors.InkPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = {
                        if (isConnected) client.requestTvApps()
                        showAppsSheet = true
                    },
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(10.dp))
                ) {
                    Icon(Icons.Rounded.Apps, contentDescription = "TV Apps", tint = BeamColors.InkPrimary, modifier = Modifier.size(20.dp))
                }

                IconButton(
                    onClick = onQuickToggleTheme,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(10.dp))
                ) {
                    Icon(
                        imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                        contentDescription = if (isDark) "Switch to Light Mode" else "Switch to Dark Mode",
                        tint = BeamColors.InkSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                IconButton(
                    onClick = onOpenSettingsSheet,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(10.dp))
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = BeamColors.InkSecondary, modifier = Modifier.size(20.dp))
                }
            }

            // 3-Way Deck Switcher (Remote | Trackpad | Gamepad)
            if (isConnected) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(11.dp))
                        .padding(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    CompactModeChip("Remote", mode == RemoteSurfaceMode.DPAD, Modifier.weight(1f)) {
                        mode = RemoteSurfaceMode.DPAD
                    }
                    CompactModeChip("Trackpad", mode == RemoteSurfaceMode.TRACKPAD, Modifier.weight(1f)) {
                        mode = RemoteSurfaceMode.TRACKPAD
                    }
                    CompactModeChip("Gamepad", mode == RemoteSurfaceMode.GAMEPAD, Modifier.weight(1f)) {
                        mode = RemoteSurfaceMode.GAMEPAD
                    }
                }
            }
        }

        // 2. Hero Middle Stage (or calm Disconnected state)
        if (!isConnected) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                HardwareCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(BeamColors.AccentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Tv, contentDescription = null, tint = BeamColors.Accent, modifier = Modifier.size(28.dp))
                        }
                        Text(
                            text = if (clientState.phase == ConnectionPhase.CONNECTING) "Connecting…" else "No TV Connected",
                            color = BeamColors.InkPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Open BeamDeck on your TV on the same Wi-Fi, then connect.",
                            color = BeamColors.InkSecondary,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 20.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        if (lastSavedTv != null) {
                            Button(
                                onClick = { onReconnectLast(lastSavedTv) },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BeamColors.Accent,
                                    contentColor = BeamColors.OnAccent
                                )
                            ) {
                                Text("Reconnect to ${lastSavedTv.name}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Button(
                            onClick = onGoToConnect,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (lastSavedTv == null) BeamColors.Accent else BeamColors.Surface2,
                                contentColor = if (lastSavedTv == null) BeamColors.OnAccent else BeamColors.InkPrimary
                            )
                        ) {
                            Text("Find TV", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        } else if (mode == RemoteSurfaceMode.GAMEPAD) {
            // FULL TACTILE INDUSTRIAL GAMING PAD
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                HardwareGamepadDeck(
                    arcadeProfile = arcadeProfile,
                    onToggleProfile = { arcadeProfile = !arcadeProfile },
                    onButtonChange = { btn, isDown ->
                        if (isDown) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        client.sendGamepadKey(btn, isDown, arcadeProfile)
                    }
                )
            }

            // Compact Volume + Home bar at the bottom of Gamepad mode
            Row(
                modifier = Modifier.fillMaxWidth().height(48.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TactileActionKey(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    label = "Back",
                    modifier = Modifier.weight(1f),
                    heightDp = 46
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    client.sendKey("BACK")
                }
                TactileActionKey(
                    icon = Icons.Rounded.Home,
                    label = "Home",
                    modifier = Modifier.weight(1f),
                    heightDp = 46
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    client.sendKey("HOME")
                }
                TactileActionKey(
                    icon = Icons.AutoMirrored.Rounded.VolumeDown,
                    label = "Vol-",
                    modifier = Modifier.weight(0.9f),
                    heightDp = 46
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    client.sendKey("VOL_DOWN")
                }
                TactileActionKey(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    label = "Vol+",
                    modifier = Modifier.weight(0.9f),
                    heightDp = 46
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    client.sendKey("VOL_UP")
                }
            }
        } else {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                if (mode == RemoteSurfaceMode.DPAD) {
                    CircularHardwareDpad(
                        onDirection = { key -> client.sendKey(key) },
                        onOk = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            client.sendKey("DPAD_CENTER")
                        }
                    )
                } else {
                    HardwareTrackpadSurface(
                        cursorMode = clientState.tvStatus.accessibilityReady,
                        onMove = { dx, dy -> client.sendTouchMove(dx, dy) },
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            client.sendTouchClick()
                        },
                        onScroll = { dy -> client.sendTouchScroll(dy) }
                    )
                }
            }

            // 3. Tactile Back / Home / Menu Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TactileActionKey(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    label = "Back",
                    modifier = Modifier.weight(1f)
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    client.sendKey("BACK")
                }
                TactileActionKey(
                    icon = Icons.Rounded.Home,
                    label = "Home",
                    modifier = Modifier.weight(1f)
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    client.sendKey("HOME")
                }
                TactileActionKey(
                    icon = Icons.Rounded.Menu,
                    label = "Menu",
                    modifier = Modifier.weight(1f)
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    client.sendKey("MENU")
                }
            }

            Spacer(Modifier.height(10.dp))

            // 4. Bottom Volume Rocker + Play/Pause Strip with visual press highlight
            var volDownPressed by remember { mutableStateOf(false) }
            var volUpPressed by remember { mutableStateOf(false) }

            Row(
                modifier = Modifier.fillMaxWidth().height(54.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1.7f)
                        .height(54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(BeamColors.Surface1)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(14.dp)),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .background(if (volDownPressed) BeamColors.Surface2 else BeamColors.Surface1)
                            .holdRepeatClickable(onPressedChange = { volDownPressed = it }) {
                                client.sendKey("VOL_DOWN")
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.VolumeDown,
                            contentDescription = "Volume Down",
                            tint = if (volDownPressed) BeamColors.Accent else BeamColors.InkPrimary
                        )
                    }
                    Box(modifier = Modifier.width(1.dp).height(26.dp).background(BeamColors.Surface3))
                    Box(
                        modifier = Modifier
                            .weight(0.85f)
                            .fillMaxSize()
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                client.sendKey("MUTE")
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.VolumeOff, contentDescription = "Mute", tint = BeamColors.InkSecondary, modifier = Modifier.size(20.dp))
                    }
                    Box(modifier = Modifier.width(1.dp).height(26.dp).background(BeamColors.Surface3))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .background(if (volUpPressed) BeamColors.Surface2 else BeamColors.Surface1)
                            .holdRepeatClickable(onPressedChange = { volUpPressed = it }) {
                                client.sendKey("VOL_UP")
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "Volume Up",
                            tint = if (volUpPressed) BeamColors.Accent else BeamColors.InkPrimary
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(BeamColors.Surface2)
                        .border(1.dp, BeamColors.Surface3, RoundedCornerShape(14.dp))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            client.sendKey("MEDIA_PLAY_PAUSE")
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "Play Pause", tint = BeamColors.Accent)
                        Text("Play", color = BeamColors.InkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }

    if (showAppsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAppsSheet = false },
            containerColor = BeamColors.Surface1,
            contentColor = BeamColors.InkPrimary
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Open App on TV", color = BeamColors.InkPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                if (!isConnected) {
                    Text("Connect to your TV first to see its installed apps.", color = BeamColors.InkSecondary, fontSize = 14.sp)
                    Spacer(Modifier.height(20.dp))
                } else if (clientState.tvApps.isEmpty()) {
                    Text("Loading TV apps…", color = BeamColors.InkSecondary, fontSize = 14.sp)
                    Spacer(Modifier.height(20.dp))
                } else {
                    LazyColumn(
                        modifier = Modifier.height(340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(clientState.tvApps, key = { it.packageName }) { app ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(BeamColors.Surface2)
                                    .clickable {
                                        client.launchTvApp(app.packageName)
                                        showAppsSheet = false
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = app.label,
                                    color = BeamColors.InkPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                StatusPill(
                                    text = if (app.isLeanbackTvApp) "TV" else "App",
                                    tone = StatusTone.NEUTRAL
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
    }
}

/**
 * Multi-touch Industrial Hardware Gamepad:
 * - True press (DOWN) and release (UP) events on every shoulder, D-pad, and ABXY face button
 * - Supports holding D-Pad Left/Right while pressing A/B/X/Y simultaneously
 * - Switchable between Standard Gamepad (BUTTON_A/B/X/Y/L1/R1) & TV/Arcade Keys (OK/Back/Space/Menu)
 */
@Composable
private fun HardwareGamepadDeck(
    arcadeProfile: Boolean,
    onToggleProfile: () -> Unit,
    onButtonChange: (String, Boolean) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Profile Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Rounded.SportsEsports, contentDescription = null, tint = BeamColors.Accent, modifier = Modifier.size(18.dp))
                Text(
                    text = if (arcadeProfile) "TV / Arcade Keys" else "Standard Gamepad",
                    color = BeamColors.InkPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(BeamColors.Surface2)
                    .border(1.dp, BeamColors.Surface3, RoundedCornerShape(8.dp))
                    .clickable(onClick = onToggleProfile)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (arcadeProfile) "Switch to Standard" else "Switch to TV Keys",
                    color = BeamColors.Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        // Shoulder Triggers Row: L2 | L1    R1 | R2
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GamepadTriggerKey("L2", Modifier.weight(1f)) { onButtonChange("L2", it) }
            GamepadTriggerKey("L1", Modifier.weight(1f)) { onButtonChange("L1", it) }
            Spacer(Modifier.width(12.dp))
            GamepadTriggerKey("R1", Modifier.weight(1f)) { onButtonChange("R1", it) }
            GamepadTriggerKey("R2", Modifier.weight(1f)) { onButtonChange("R2", it) }
        }

        // Main Dual-Zone Deck: Left Cross D-Pad + Right ABXY Diamond
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left: Tactile Cross D-Pad (152dp x 152dp)
            Box(
                modifier = Modifier.size(152.dp),
                contentAlignment = Alignment.Center
            ) {
                // Center pivot
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(BeamColors.Surface2, RoundedCornerShape(6.dp))
                )
                GamepadDpadKey(Icons.Rounded.KeyboardArrowUp, "DPAD_UP", Modifier.align(Alignment.TopCenter).size(50.dp, 54.dp)) {
                    onButtonChange("DPAD_UP", it)
                }
                GamepadDpadKey(Icons.Rounded.KeyboardArrowDown, "DPAD_DOWN", Modifier.align(Alignment.BottomCenter).size(50.dp, 54.dp)) {
                    onButtonChange("DPAD_DOWN", it)
                }
                GamepadDpadKey(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, "DPAD_LEFT", Modifier.align(Alignment.CenterStart).size(54.dp, 50.dp)) {
                    onButtonChange("DPAD_LEFT", it)
                }
                GamepadDpadKey(Icons.AutoMirrored.Rounded.KeyboardArrowRight, "DPAD_RIGHT", Modifier.align(Alignment.CenterEnd).size(54.dp, 50.dp)) {
                    onButtonChange("DPAD_RIGHT", it)
                }
            }

            // Right: Diamond Face Buttons Y / X / B / A (152dp x 152dp)
            Box(
                modifier = Modifier.size(152.dp),
                contentAlignment = Alignment.Center
            ) {
                GamepadFaceButton(
                    label = "Y",
                    sublabel = if (arcadeProfile) "MENU" else null,
                    accent = false,
                    modifier = Modifier.align(Alignment.TopCenter)
                ) { onButtonChange("Y", it) }

                GamepadFaceButton(
                    label = "X",
                    sublabel = if (arcadeProfile) "SPC" else null,
                    accent = false,
                    modifier = Modifier.align(Alignment.CenterStart)
                ) { onButtonChange("X", it) }

                GamepadFaceButton(
                    label = "B",
                    sublabel = if (arcadeProfile) "BACK" else null,
                    accent = false,
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) { onButtonChange("B", it) }

                GamepadFaceButton(
                    label = "A",
                    sublabel = if (arcadeProfile) "OK" else null,
                    accent = true,
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) { onButtonChange("A", it) }
            }
        }

        // Center Console: SELECT & START pills
        Row(
            modifier = Modifier.fillMaxWidth(0.74f),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GamepadTriggerKey("SELECT", Modifier.weight(1f), heightDp = 38) { onButtonChange("SELECT", it) }
            GamepadTriggerKey("START", Modifier.weight(1f), heightDp = 38, accentBorder = true) { onButtonChange("START", it) }
        }
    }
}

@Composable
private fun GamepadTriggerKey(
    label: String,
    modifier: Modifier = Modifier,
    heightDp: Int = 42,
    accentBorder: Boolean = false,
    onPressChange: (Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnPressChange by rememberUpdatedState(onPressChange)
    Box(
        modifier = modifier
            .height(heightDp.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (pressed) BeamColors.Accent else BeamColors.Surface1)
            .border(
                1.dp,
                when {
                    pressed -> BeamColors.Accent
                    accentBorder -> BeamColors.Accent.copy(alpha = 0.65f)
                    else -> BeamColors.Surface3
                },
                RoundedCornerShape(10.dp)
            )
            .pointerInput(label) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    currentOnPressChange(true)
                    waitForUpOrCancellation()
                    pressed = false
                    currentOnPressChange(false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (pressed) BeamColors.OnAccent else BeamColors.InkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun GamepadDpadKey(
    icon: ImageVector,
    id: String,
    modifier: Modifier,
    onPressChange: (Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnPressChange by rememberUpdatedState(onPressChange)
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (pressed) BeamColors.Accent else BeamColors.Surface1)
            .border(1.dp, if (pressed) BeamColors.Accent else BeamColors.Surface3, RoundedCornerShape(11.dp))
            .pointerInput(id) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    currentOnPressChange(true)
                    waitForUpOrCancellation()
                    pressed = false
                    currentOnPressChange(false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = id,
            tint = if (pressed) BeamColors.OnAccent else BeamColors.InkPrimary,
            modifier = Modifier.size(26.dp)
        )
    }
}

@Composable
private fun GamepadFaceButton(
    label: String,
    sublabel: String?,
    accent: Boolean,
    modifier: Modifier,
    onPressChange: (Boolean) -> Unit
) {
    var pressed by remember { mutableStateOf(false) }
    val currentOnPressChange by rememberUpdatedState(onPressChange)
    val fill: Color = when {
        pressed && accent -> BeamColors.InkPrimary
        pressed -> BeamColors.Accent
        accent -> BeamColors.Accent
        else -> BeamColors.Surface1
    }
    val ink: Color = when {
        pressed && accent -> BeamColors.Canvas
        pressed -> BeamColors.OnAccent
        accent -> BeamColors.OnAccent
        else -> BeamColors.InkPrimary
    }
    Box(
        modifier = modifier
            .size(54.dp)
            .clip(CircleShape)
            .background(fill)
            .border(1.5.dp, if (accent || pressed) BeamColors.Accent else BeamColors.Surface3, CircleShape)
            .pointerInput(label) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    currentOnPressChange(true)
                    waitForUpOrCancellation()
                    pressed = false
                    currentOnPressChange(false)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text = label, color = ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (sublabel != null) {
                Text(text = sublabel, color = ink.copy(alpha = 0.85f), fontSize = 10.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun CompactModeChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) BeamColors.Accent else BeamColors.Surface1)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) BeamColors.OnAccent else BeamColors.InkSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun CircularHardwareDpad(
    onDirection: (String) -> Unit,
    onOk: () -> Unit
) {
    var pressedDir by remember { mutableStateOf<String?>(null) }

    Box(
        modifier = Modifier
            .size(230.dp)
            .clip(CircleShape)
            .background(BeamColors.Surface1)
            .border(1.5.dp, BeamColors.Surface3, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        // UP
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(width = 102.dp, height = 72.dp)
                .clip(RoundedCornerShape(topStart = 48.dp, topEnd = 48.dp, bottomStart = 12.dp, bottomEnd = 12.dp))
                .background(if (pressedDir == "DPAD_UP") BeamColors.Surface2 else BeamColors.Surface1)
                .holdRepeatClickable(onPressedChange = { pressedDir = if (it) "DPAD_UP" else null }) {
                    onDirection("DPAD_UP")
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.KeyboardArrowUp,
                contentDescription = "Up",
                tint = if (pressedDir == "DPAD_UP") BeamColors.Accent else BeamColors.InkPrimary,
                modifier = Modifier.size(34.dp)
            )
        }
        // DOWN
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .size(width = 102.dp, height = 72.dp)
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp, bottomStart = 48.dp, bottomEnd = 48.dp))
                .background(if (pressedDir == "DPAD_DOWN") BeamColors.Surface2 else BeamColors.Surface1)
                .holdRepeatClickable(onPressedChange = { pressedDir = if (it) "DPAD_DOWN" else null }) {
                    onDirection("DPAD_DOWN")
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Down",
                tint = if (pressedDir == "DPAD_DOWN") BeamColors.Accent else BeamColors.InkPrimary,
                modifier = Modifier.size(34.dp)
            )
        }
        // LEFT
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(width = 72.dp, height = 102.dp)
                .clip(RoundedCornerShape(topStart = 48.dp, bottomStart = 48.dp, topEnd = 12.dp, bottomEnd = 12.dp))
                .background(if (pressedDir == "DPAD_LEFT") BeamColors.Surface2 else BeamColors.Surface1)
                .holdRepeatClickable(onPressedChange = { pressedDir = if (it) "DPAD_LEFT" else null }) {
                    onDirection("DPAD_LEFT")
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                contentDescription = "Left",
                tint = if (pressedDir == "DPAD_LEFT") BeamColors.Accent else BeamColors.InkPrimary,
                modifier = Modifier.size(34.dp)
            )
        }
        // RIGHT
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(width = 72.dp, height = 102.dp)
                .clip(RoundedCornerShape(topEnd = 48.dp, bottomEnd = 48.dp, topStart = 12.dp, bottomStart = 12.dp))
                .background(if (pressedDir == "DPAD_RIGHT") BeamColors.Surface2 else BeamColors.Surface1)
                .holdRepeatClickable(onPressedChange = { pressedDir = if (it) "DPAD_RIGHT" else null }) {
                    onDirection("DPAD_RIGHT")
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "Right",
                tint = if (pressedDir == "DPAD_RIGHT") BeamColors.Accent else BeamColors.InkPrimary,
                modifier = Modifier.size(34.dp)
            )
        }

        // Recessed Signal Vermilion OK center button
        Box(
            modifier = Modifier
                .size(82.dp)
                .clip(CircleShape)
                .background(BeamColors.Accent)
                .border(2.dp, BeamColors.Canvas, CircleShape)
                .clickable(onClick = onOk),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "OK",
                color = BeamColors.OnAccent,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun HardwareTrackpadSurface(
    cursorMode: Boolean,
    onMove: (Float, Float) -> Unit,
    onClick: () -> Unit,
    onScroll: (Float) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(236.dp)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onClick() })
            }
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    if (change.position.x > size.width * 0.84f) {
                        onScroll(dragAmount.y)
                    } else {
                        onMove(dragAmount.x, dragAmount.y)
                    }
                }
            },
        shape = RoundedCornerShape(18.dp),
        color = BeamColors.Surface1,
        border = BorderStroke(1.dp, BeamColors.Surface3)
    ) {
        Box(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            StatusPill(
                text = if (cursorMode) "Cursor Mode" else "Swipe Nav Mode",
                tone = StatusTone.OK,
                modifier = Modifier.align(Alignment.TopEnd)
            )
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.TouchApp, contentDescription = null, tint = BeamColors.InkMuted, modifier = Modifier.size(28.dp))
                Text(
                    text = if (cursorMode) "Slide to move TV pointer · Tap to click" else "Swipe to navigate TV · Tap for OK",
                    color = BeamColors.InkSecondary,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Text("Drag right edge to scroll", color = BeamColors.InkMuted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun TactileActionKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    heightDp: Int = 52,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .height(heightDp.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(BeamColors.Surface1)
            .border(1.dp, BeamColors.Surface3, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = label, tint = BeamColors.InkPrimary, modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, color = BeamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
