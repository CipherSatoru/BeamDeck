package com.beamdeck.app.ui.phone

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SpaceBar
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beamdeck.app.core.PrefsStore
import com.beamdeck.app.core.TextSnippet
import com.beamdeck.app.net.ConnectionPhase
import com.beamdeck.app.net.PhoneClientState
import com.beamdeck.app.net.PhoneControlClient
import com.beamdeck.app.net.TextSendMode
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.HardwareCard
import com.beamdeck.app.ui.theme.StatusPill
import com.beamdeck.app.ui.theme.StatusTone
import java.util.UUID

/**
 * Unified Keyboard Paste & Pre-Send Review Screen:
 * - Single Unified Review Stage card pinned above imePadding()
 * - Auto-switches to Review First whenever Paste, Voice, Snippet, Recent, or Pulled TV Clipboard loads text
 * - Surfaces repeated clipboard pull responses cleanly via clipboardPullSeq
 * - Snippet chips include compact remove (×) action; 360dp-safe header & 44dp touch targets
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneKeyboardScreen(
    clientState: PhoneClientState,
    client: PhoneControlClient,
    prefs: PrefsStore,
    incomingDraftText: String?,
    onConsumeIncomingDraft: () -> Unit,
    onGoToConnect: () -> Unit
) {
    val context = LocalContext.current
    val isConnected = clientState.phase == ConnectionPhase.CONNECTED

    var liveMode by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }
    var lastLiveSent by remember { mutableStateOf("") }
    var passwordMask by remember { mutableStateOf(false) }
    var clearTvBeforeSend by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showAddSnippetDialog by remember { mutableStateOf(false) }
    var localBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // message to isError

    var snippets by remember { mutableStateOf(prefs.getSnippets()) }
    var recentTexts by remember { mutableStateOf(prefs.getRecentTexts()) }

    LaunchedEffect(incomingDraftText) {
        if (!incomingDraftText.isNullOrBlank()) {
            liveMode = false
            draftText = incomingDraftText
            localBanner = "Shared text loaded — check it below, then tap Send to TV." to false
            onConsumeIncomingDraft()
        }
    }

    // React to EVERY TV clipboard pull (even identical text or empty/blocked feedback!)
    LaunchedEffect(clientState.clipboardPullSeq) {
        if (clientState.clipboardPullSeq > 0) {
            val pulled = clientState.lastPulledClipboard
            if (!pulled.isNullOrBlank()) {
                liveMode = false
                draftText = pulled
                localBanner = "Loaded text from your TV clipboard." to false
            } else {
                localBanner = (clientState.lastFeedbackMessage ?: "TV clipboard is empty.") to true
            }
        }
    }

    // Surface real delivery confirmation from TV (e.g. "Typed directly into TV" vs "No TV text box active")
    LaunchedEffect(clientState.feedbackSeq) {
        val msg = clientState.lastFeedbackMessage
        if (clientState.feedbackSeq > 0 && !msg.isNullOrBlank()) {
            localBanner = msg to clientState.lastFeedbackIsError
        }
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                liveMode = false
                draftText = if (draftText.isBlank()) spoken else "$draftText $spoken"
                localBanner = "Check your voice text below before sending." to false
            }
        }
    }

    fun sendDraft(mode: TextSendMode) {
        if (!isConnected) {
            onGoToConnect()
            return
        }
        if (draftText.isEmpty()) return
        client.sendText(
            text = draftText,
            mode = mode,
            clearFirst = clearTvBeforeSend,
            sensitive = passwordMask
        )
        if (!passwordMask) {
            prefs.addRecentText(draftText)
            recentTexts = prefs.getRecentTexts()
        } else {
            draftText = ""
        }
        localBanner = when (mode) {
            TextSendMode.TYPE_ONLY -> (if (passwordMask) "Password sent privately & cleared." else "Sent to TV.") to false
            TextSendMode.TYPE_AND_ENTER -> "Sent and pressed Search/Enter on TV." to false
            TextSendMode.CLIPBOARD_ONLY -> "Copied to TV clipboard." to false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BeamColors.Canvas)
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 360dp-safe Mode Switcher + Compact Delivery Pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(BeamColors.Surface1)
                            .border(1.dp, BeamColors.Surface3, RoundedCornerShape(10.dp))
                            .padding(3.dp)
                    ) {
                        KeyboardModeTab("Review First", !liveMode) { liveMode = false }
                        KeyboardModeTab("Live Typing", liveMode) {
                            liveMode = true
                            lastLiveSent = draftText
                        }
                    }
                }
                if (isConnected) {
                    StatusPill(
                        text = if (clientState.tvStatus.directTypingReady) "Direct Typing" else "Clipboard",
                        tone = if (clientState.tvStatus.directTypingReady) StatusTone.OK else StatusTone.WARN
                    )
                } else {
                    StatusPill(text = "Offline", tone = StatusTone.NEUTRAL)
                }
            }

            if (isConnected && !clientState.tvStatus.directTypingReady) {
                HardwareCard(fill = BeamColors.StatusWarnSoft) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Text will copy to TV clipboard. Turn on BeamDeck TV Keyboard on your TV for direct typing.",
                            color = BeamColors.StatusWarn,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (clientState.tvStatus.isVitronTv) {
                            Spacer(Modifier.width(8.dp))
                            TextButton(onClick = { client.sendVitronAction("OPEN_KEYBOARD_SETUP") }) {
                                Text("Open on TV", color = BeamColors.InkPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }

            // Unified Review Stage Card
            HardwareCard(fill = BeamColors.Surface1) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            SmallToolChip(icon = Icons.Rounded.ContentPaste, label = "Paste") {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val pasted = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                                    ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (pasted.isNotEmpty()) {
                                    liveMode = false
                                    draftText = if (draftText.isEmpty()) pasted else "$draftText$pasted"
                                    localBanner = "Pasted — check below before sending to TV." to false
                                } else {
                                    localBanner = "Your phone clipboard is empty." to true
                                }
                            }
                            SmallToolChip(icon = Icons.Rounded.Mic, label = "Voice") {
                                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak text to review before sending to TV")
                                }
                                val launched = runCatching { voiceLauncher.launch(intent); true }.getOrDefault(false)
                                if (!launched) {
                                    localBanner = "Voice typing is not available on this phone." to true
                                }
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { passwordMask = !passwordMask },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    imageVector = if (passwordMask) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                    contentDescription = "Password privacy mode",
                                    tint = if (passwordMask) BeamColors.Accent else BeamColors.InkSecondary,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            if (draftText.isNotEmpty()) {
                                IconButton(
                                    onClick = { draftText = ""; lastLiveSent = "" },
                                    modifier = Modifier.size(44.dp)
                                ) {
                                    Icon(Icons.Rounded.Clear, contentDescription = "Clear", tint = BeamColors.InkSecondary, modifier = Modifier.size(21.dp))
                                }
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(BeamColors.Surface2)
                            .border(
                                1.dp,
                                if (passwordMask) BeamColors.Accent else BeamColors.Surface3,
                                RoundedCornerShape(12.dp)
                            )
                            .padding(14.dp)
                    ) {
                        if (draftText.isEmpty()) {
                            Text(
                                text = if (liveMode) {
                                    "Type here — each letter appears on your TV immediately…"
                                } else {
                                    "Type or paste here. Check your exact text before sending to your TV…"
                                },
                                color = BeamColors.InkMuted,
                                fontSize = 15.sp,
                                lineHeight = 22.sp
                            )
                        }
                        BasicTextField(
                            value = draftText,
                            onValueChange = { updated ->
                                draftText = updated
                                if (liveMode && isConnected) {
                                    if (updated.length > lastLiveSent.length && updated.startsWith(lastLiveSent)) {
                                        val delta = updated.substring(lastLiveSent.length)
                                        client.sendText(delta, TextSendMode.TYPE_ONLY, false, passwordMask)
                                    } else if (updated.length < lastLiveSent.length && lastLiveSent.startsWith(updated)) {
                                        repeat(lastLiveSent.length - updated.length) {
                                            client.sendKey("BACKSPACE")
                                        }
                                    } else {
                                        client.sendText(updated, TextSendMode.TYPE_ONLY, clearFirst = true, sensitive = passwordMask)
                                    }
                                    lastLiveSent = updated
                                }
                            },
                            textStyle = TextStyle(
                                color = BeamColors.InkPrimary,
                                fontSize = 16.sp,
                                lineHeight = 23.sp,
                                fontFamily = if (draftText.contains("http") || passwordMask) FontFamily.Monospace else FontFamily.SansSerif
                            ),
                            visualTransformation = if (passwordMask) PasswordVisualTransformation() else VisualTransformation.None,
                            cursorBrush = SolidColor(BeamColors.Accent),
                            modifier = Modifier.fillMaxWidth().height(if (liveMode) 68.dp else 112.dp)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val lineCount = if (draftText.isEmpty()) 0 else draftText.count { it == '\n' } + 1
                        Text(
                            text = when {
                                passwordMask -> "Private mode · Not saved or shown on TV"
                                draftText.isEmpty() -> "Ready to type or paste"
                                lineCount > 1 -> "${draftText.length} chars · $lineCount lines (↵ included)"
                                else -> "${draftText.length} characters ready to send"
                            },
                            color = if (passwordMask) BeamColors.Accent else BeamColors.InkSecondary,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )

                        if (!liveMode) {
                            Text(
                                text = if (clearTvBeforeSend) "Replace TV box: ON" else "Append",
                                color = if (clearTvBeforeSend) BeamColors.Accent else BeamColors.InkMuted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { clearTvBeforeSend = !clearTvBeforeSend }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            )
                        }
                    }

                    localBanner?.let { (msg, isError) ->
                        Text(
                            text = msg,
                            color = if (isError) BeamColors.StatusWarn else BeamColors.StatusOk,
                            fontSize = 13.sp
                        )
                    }

                    // Compact Pre-Send Preview strip inside Review card (single Send/Search CTA pair stays pinned in sticky bar above keyboard)
                    if (!liveMode && draftText.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(BeamColors.Canvas)
                                .border(1.dp, BeamColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "WILL SEND TO TV",
                                color = BeamColors.Accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.8.sp
                            )
                            Text(
                                text = if (passwordMask) "•".repeat(draftText.length.coerceAtMost(24)) else draftText,
                                color = BeamColors.InkPrimary,
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                fontFamily = if (draftText.contains("http") || passwordMask) FontFamily.Monospace else FontFamily.SansSerif
                            )
                        }
                    }
                }
            }

            // Saved Quick Text with compact delete button
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Saved Quick Text", color = BeamColors.InkSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showAddSnippetDialog = true }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = BeamColors.Accent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add", color = BeamColors.Accent, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    snippets.forEach { snip ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = BeamColors.Surface1,
                            border = BorderStroke(1.dp, BeamColors.Surface3)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable {
                                    liveMode = false
                                    draftText = snip.text
                                    localBanner = ("Loaded '${snip.label}' — review and tap Send to TV.") to false
                                }
                            ) {
                                Text(
                                    text = snip.label,
                                    color = BeamColors.InkPrimary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .clickable {
                                            val updated = snippets.filterNot { it.id == snip.id }
                                            prefs.saveSnippets(updated)
                                            snippets = updated
                                        }
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = "Remove ${snip.label}",
                                        tint = BeamColors.InkMuted,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (recentTexts.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Recent", color = BeamColors.InkSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Clear",
                            color = BeamColors.InkMuted,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    prefs.clearRecentTexts()
                                    recentTexts = emptyList()
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                    recentTexts.take(6).forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(BeamColors.Surface1)
                                .border(1.dp, BeamColors.Surface3, RoundedCornerShape(10.dp))
                                .clickable {
                                    liveMode = false
                                    draftText = item
                                    localBanner = "Loaded from history — review before sending." to false
                                }
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.replace("\n", " ↵ "),
                                color = BeamColors.InkPrimary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Load", color = BeamColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // STICKY ACTION BAR PINNED ABOVE SOFT KEYBOARD
        Surface(
            color = BeamColors.Surface1,
            border = BorderStroke(1.dp, BeamColors.Surface3),
            modifier = Modifier.fillMaxWidth()
        ) {
            if (!isConnected) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Connect to a TV to send this text",
                        color = BeamColors.InkSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = onGoToConnect,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                    ) {
                        Text("Connect", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                }
            } else if (liveMode) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MiniLiveKey(Icons.AutoMirrored.Rounded.Backspace, "Delete", Modifier.weight(1f)) { client.sendKey("BACKSPACE") }
                    MiniLiveKey(Icons.Rounded.SpaceBar, "Space", Modifier.weight(1f)) { client.sendKey("SPACE") }
                    MiniLiveKey(Icons.AutoMirrored.Rounded.KeyboardReturn, "Enter", Modifier.weight(1.1f), accent = true) { client.sendKey("ENTER") }
                    MiniLiveKey(Icons.Rounded.Clear, "Clear", Modifier.weight(0.9f)) {
                        draftText = ""; lastLiveSent = ""; client.sendKey("CLEAR")
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { sendDraft(TextSendMode.TYPE_ONLY) },
                        enabled = draftText.isNotEmpty(),
                        modifier = Modifier.weight(1.25f).height(46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BeamColors.Accent,
                            contentColor = BeamColors.OnAccent,
                            disabledContainerColor = BeamColors.Surface2,
                            disabledContentColor = BeamColors.InkMuted
                        )
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Send to TV", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Button(
                        onClick = { sendDraft(TextSendMode.TYPE_AND_ENTER) },
                        enabled = draftText.isNotEmpty(),
                        modifier = Modifier.weight(1f).height(46.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BeamColors.Surface2,
                            contentColor = BeamColors.InkPrimary,
                            disabledContainerColor = BeamColors.Surface2,
                            disabledContentColor = BeamColors.InkMuted
                        )
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Search", fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Box {
                        IconButton(
                            onClick = { showOverflowMenu = true },
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(BeamColors.Surface2)
                        ) {
                            Icon(Icons.Rounded.MoreVert, contentDescription = "More text actions", tint = BeamColors.InkPrimary)
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false },
                            modifier = Modifier.background(BeamColors.Surface2)
                        ) {
                            DropdownMenuItem(
                                text = { Text("Copy to TV Clipboard Only", color = BeamColors.InkPrimary) },
                                onClick = {
                                    showOverflowMenu = false
                                    sendDraft(TextSendMode.CLIPBOARD_ONLY)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Pull TV Clipboard to Phone", color = BeamColors.InkPrimary) },
                                onClick = {
                                    showOverflowMenu = false
                                    client.pullTvClipboard()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Clear Text Box on TV", color = BeamColors.InkPrimary) },
                                onClick = {
                                    showOverflowMenu = false
                                    client.sendKey("CLEAR")
                                    localBanner = "Cleared active text box on TV." to false
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddSnippetDialog) {
        var snipLabel by remember { mutableStateOf("") }
        var snipBody by remember { mutableStateOf(draftText) }
        AlertDialog(
            onDismissRequest = { showAddSnippetDialog = false },
            containerColor = BeamColors.Surface1,
            title = { Text("Save Quick Text", color = BeamColors.InkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = snipLabel,
                        onValueChange = { snipLabel = it },
                        label = { Text("Short name (e.g. Home Wi-Fi)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = snipBody,
                        onValueChange = { snipBody = it },
                        label = { Text("Text to save") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (snipLabel.isNotBlank() && snipBody.isNotBlank()) {
                        val updated = snippets + TextSnippet(UUID.randomUUID().toString(), snipLabel.trim(), snipBody)
                        prefs.saveSnippets(updated)
                        snippets = updated
                        showAddSnippetDialog = false
                    }
                }) {
                    Text("Save", color = BeamColors.Accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddSnippetDialog = false }) {
                    Text("Cancel", color = BeamColors.InkSecondary)
                }
            }
        )
    }
}

@Composable
private fun KeyboardModeTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) BeamColors.Accent else BeamColors.Surface1)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            color = if (selected) BeamColors.OnAccent else BeamColors.InkSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SmallToolChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(BeamColors.Surface2)
            .border(1.dp, BeamColors.Surface3, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(icon, contentDescription = label, tint = BeamColors.Accent, modifier = Modifier.size(16.dp))
        Text(label, color = BeamColors.InkPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun MiniLiveKey(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (accent) BeamColors.Accent else BeamColors.Surface2)
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (accent) BeamColors.OnAccent else BeamColors.InkPrimary,
            modifier = Modifier.size(17.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            color = if (accent) BeamColors.OnAccent else BeamColors.InkPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
