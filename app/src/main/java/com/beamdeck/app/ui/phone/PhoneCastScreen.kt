package com.beamdeck.app.ui.phone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddToQueue
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.beamdeck.app.cast.GoogleDriveResolver
import com.beamdeck.app.cast.LocalMediaEntry
import com.beamdeck.app.cast.MirrorQuality
import com.beamdeck.app.cast.PhoneMediaHostService
import com.beamdeck.app.cast.PhoneMediaRepository
import com.beamdeck.app.cast.PhoneScreenMirrorService
import com.beamdeck.app.cast.ScreenMirrorBus
import com.beamdeck.app.net.CastMediaType
import com.beamdeck.app.net.ConnectionPhase
import com.beamdeck.app.net.PhoneClientState
import com.beamdeck.app.net.PhoneControlClient
import com.beamdeck.app.net.UrlOpenMode
import com.beamdeck.app.net.UrlSafety
import com.beamdeck.app.ui.theme.BeamColors
import com.beamdeck.app.ui.theme.HardwareCard
import com.beamdeck.app.ui.theme.StatusPill
import com.beamdeck.app.ui.theme.StatusTone
import com.beamdeck.app.vitron.VitronPermissionManager
import kotlinx.coroutines.launch

/**
 * High-Speed Zero-Lag 4K Local LAN Cast, Live Screen Mirroring & Google Drive HD Player (Phone Mode).
 * - Built-in Phone Screen Mirroring over Wi-Fi (540p / 720p / 1080p) with MediaProjection
 * - Google Drive Original-Quality Fullscreen Player (no browser compression or stuck bars)
 * - Smooth drag-buffered seek slider + Aspect Ratio / CC / Info toggles on Now Playing
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneCastScreen(
    clientState: PhoneClientState,
    client: PhoneControlClient,
    onGoToConnect: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isConnected = clientState.phase == ConnectionPhase.CONNECTED
    val mirrorState by ScreenMirrorBus.state.collectAsState()
    val driveAccount by com.beamdeck.app.cast.DriveOAuthManager.state.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedMirrorQuality by remember { mutableStateOf(mirrorState.quality) }
    var tvHadMirrorActive by remember { mutableStateOf(false) }
    var hasMediaPerm by remember { mutableStateOf(VitronPermissionManager.hasMediaStoragePermission(context)) }
    var videos by remember { mutableStateOf<List<LocalMediaEntry>>(emptyList()) }
    var photos by remember { mutableStateOf<List<LocalMediaEntry>>(emptyList()) }
    var audioList by remember { mutableStateOf<List<LocalMediaEntry>>(emptyList()) }
    var urlInput by remember { mutableStateOf("") }
    var showDriveAuthSheet by remember { mutableStateOf(false) }
    var statusNotice by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // message to isError

    LaunchedEffect(Unit) {
        com.beamdeck.app.cast.DriveOAuthManager.refreshState(context)
    }

    // Sync TV-side BACK stop back to phone mirroring service
    LaunchedEffect(clientState.tvMirrorActive, mirrorState.active) {
        if (clientState.tvMirrorActive) {
            tvHadMirrorActive = true
        } else if (tvHadMirrorActive && mirrorState.active) {
            tvHadMirrorActive = false
            PhoneScreenMirrorService.stop(context, notifyTv = false)
            statusNotice = "Screen mirroring stopped from TV." to false
        }
        if (!mirrorState.active) {
            tvHadMirrorActive = false
        }
    }

    LaunchedEffect(mirrorState.error) {
        val err = mirrorState.error
        if (!err.isNullOrBlank()) {
            statusNotice = err to true
        }
    }

    val mirrorConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val streamUrl = PhoneMediaHostService.ensureMirrorStreamUrl(
                context = context,
                preferredLocalIp = client.localIpForConnectedTv()
            )
            if (streamUrl == null) {
                statusNotice = "Connect your phone to Wi-Fi before starting screen mirroring." to true
                return@rememberLauncherForActivityResult
            }
            PhoneScreenMirrorService.start(
                context = context,
                resultCode = result.resultCode,
                resultData = data,
                quality = selectedMirrorQuality,
                streamUrl = streamUrl,
                onExternalStop = { client.sendMirrorStop() }
            )
            client.sendMirrorStart(
                url = streamUrl,
                deviceName = Build.MODEL.orEmpty().ifBlank { "Phone" },
                qualityLabel = selectedMirrorQuality.id
            )
            statusNotice = "Live screen mirroring started (${selectedMirrorQuality.label})." to false
        } else {
            statusNotice = "Screen mirroring canceled." to false
        }
    }

    fun launchMediaProjectionConsent() {
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr == null) {
            statusNotice = "Screen mirroring is not supported on this phone." to true
            return
        }
        runCatching {
            mirrorConsentLauncher.launch(mgr.createScreenCaptureIntent())
        }.onFailure {
            statusNotice = "Could not open Android screen capture prompt." to true
        }
    }

    val mirrorAudioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Proceed with mirroring regardless — if granted, internal phone audio streams live too!
        launchMediaProjectionConsent()
    }

    fun startScreenMirroring() {
        if (!isConnected) {
            onGoToConnect()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val hasAudio = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (!hasAudio) {
                mirrorAudioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                return
            }
        }
        launchMediaProjectionConsent()
    }

    fun stopScreenMirroring() {
        PhoneScreenMirrorService.stop(context, notifyTv = true)
        client.sendMirrorStop()
        statusNotice = "Screen mirroring stopped." to false
    }

    // Surface APK/file transfer results sent back from the TV
    LaunchedEffect(clientState.feedbackSeq) {
        val msg = clientState.lastFeedbackMessage
        if (clientState.feedbackSeq > 0 && !msg.isNullOrBlank()) {
            statusNotice = msg to clientState.lastFeedbackIsError
        }
    }

    fun reloadMedia() {
        scope.launch {
            videos = PhoneMediaRepository.loadVideos(context)
            photos = PhoneMediaRepository.loadPhotos(context)
            audioList = PhoneMediaRepository.loadAudio(context)
        }
    }

    LaunchedEffect(hasMediaPerm) {
        if (hasMediaPerm) reloadMedia()
    }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasMediaPerm = VitronPermissionManager.hasMediaStoragePermission(context)
        if (hasMediaPerm) reloadMedia()
    }

    fun requestMediaAccess() {
        val perms = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_AUDIO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
            )
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_AUDIO
            )
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        mediaPermLauncher.launch(perms)
    }

    fun castEntry(entry: LocalMediaEntry, enqueueOnly: Boolean = false) {
        if (!isConnected) {
            onGoToConnect()
            return
        }
        val hosted = PhoneMediaHostService.ensureHostingAndRegister(
            context = context,
            uri = entry.uri,
            title = entry.title,
            fileName = entry.fileName,
            mimeType = entry.mimeType,
            knownSize = entry.sizeBytes,
            preferredLocalIp = client.localIpForConnectedTv()
        )
        if (hosted == null) {
            statusNotice = "Make sure your phone is connected to Wi-Fi." to true
            return
        }
        val (item, url) = hosted
        client.sendCastStart(
            url = url,
            title = item.title,
            mediaType = entry.mediaType,
            mimeType = item.mimeType,
            fileName = item.fileName,
            fileSize = item.knownSize,
            enqueueOnly = enqueueOnly
        )
        statusNotice = when {
            entry.mediaType == CastMediaType.APK_FILE -> ("Sending '${entry.fileName}' to your TV…") to false
            enqueueOnly -> ("Added '${entry.title}' to TV play queue.") to false
            else -> ("Playing '${entry.title}' directly on TV (original quality).") to false
        }
    }

    fun startPhotoSlideshow() {
        if (!isConnected) {
            onGoToConnect()
            return
        }
        val batch = photos.take(25)
        if (batch.isEmpty()) return
        batch.forEachIndexed { idx, entry ->
            castEntry(entry, enqueueOnly = idx > 0)
        }
        client.sendCastControl("SLIDESHOW_ON")
        statusNotice = "Started photo slideshow (${batch.size} photos) on TV." to false
    }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val entry = PhoneMediaRepository.inspectPickedUri(context, uri)
            castEntry(entry, enqueueOnly = false)
        }
    }

    val driveDocPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        val uri = res.data?.data
        if (res.resultCode == Activity.RESULT_OK && uri != null) {
            val entry = PhoneMediaRepository.inspectPickedUri(context, uri)
            castEntry(entry, enqueueOnly = false)
        }
    }

    fun launchPrivateDrivePicker() {
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(android.content.Intent.CATEGORY_OPENABLE)
            type = "video/*"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(
                    android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                    android.net.Uri.parse("content://com.google.android.apps.docs.storage/document/acc%3D1")
                )
            }
        }
        val launched = runCatching {
            driveDocPicker.launch(intent)
            true
        }.getOrDefault(false)
        if (!launched) {
            filePicker.launch(arrayOf("video/*"))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BeamColors.Canvas)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isConnected && clientState.castState.active) {
            NowPlayingCard(clientState = clientState, client = client)
        }

        // Live Phone Screen Mirroring Deck Card (compact 1-row when idle; expands quality chips when live)
        HardwareCard(
            fill = if (mirrorState.active) BeamColors.Surface2 else BeamColors.Surface1,
            borderColor = if (mirrorState.active) BeamColors.Accent else BeamColors.Surface3
        ) {
            val liveFps = clientState.tvMirrorFps.takeIf { it > 0 } ?: mirrorState.captureFps
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (mirrorState.active) BeamColors.AccentSoft else BeamColors.Surface2),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.CastConnected,
                                contentDescription = null,
                                tint = if (mirrorState.active) BeamColors.Accent else BeamColors.InkSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Screen Mirror",
                                    color = BeamColors.InkPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (mirrorState.active) {
                                    StatusPill(text = "LIVE", tone = StatusTone.OK)
                                }
                            }
                            Text(
                                text = if (mirrorState.active) {
                                    val fpsStr = if (liveFps > 0) " · $liveFps fps" else ""
                                    val audioStr = if (mirrorState.audioActive) " · Sound" else ""
                                    "${selectedMirrorQuality.label}$fpsStr$audioStr → ${clientState.tvName.ifBlank { "TV" }}"
                                } else {
                                    val soundHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "Screen + sound" else "Live screen"
                                    "$soundHint to TV · ${selectedMirrorQuality.label}"
                                },
                                color = BeamColors.InkSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (mirrorState.active) stopScreenMirroring() else startScreenMirroring()
                        },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (mirrorState.active) BeamColors.StatusErr else BeamColors.Accent,
                            contentColor = BeamColors.OnAccent
                        ),
                        modifier = Modifier.height(40.dp)
                    ) {
                        Text(
                            text = if (mirrorState.active) "Stop" else "Mirror",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }

                // Quality chips expand when mirroring is active with comfortable 38dp touch targets (360dp-safe)
                if (mirrorState.active) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MirrorQuality.entries.forEach { q ->
                            val active = selectedMirrorQuality == q
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (active) BeamColors.AccentSoft else BeamColors.Surface1)
                                    .border(
                                        1.dp,
                                        if (active) BeamColors.Accent else BeamColors.Surface3,
                                        RoundedCornerShape(9.dp)
                                    )
                                    .clickable {
                                        selectedMirrorQuality = q
                                        PhoneScreenMirrorService.updateQuality(context, q)
                                        statusNotice = "Switched mirror quality to ${q.label}." to false
                                    }
                                    .padding(horizontal = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = q.label,
                                    color = if (active) BeamColors.Accent else BeamColors.InkSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Balanced 4 Sub-Tabs (gives "Web & Files" extra weight so nothing truncates on 360dp phones!)
        val tabs = listOf(
            "Videos" to 0.92f,
            "Photos" to 0.92f,
            "Music" to 0.88f,
            "Web & Files" to 1.28f
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(BeamColors.Surface1)
                .border(1.dp, BeamColors.Surface3, RoundedCornerShape(12.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            tabs.forEachIndexed { idx, (label, weight) ->
                Box(
                    modifier = Modifier
                        .weight(weight)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (selectedTab == idx) BeamColors.Accent else BeamColors.Surface1)
                        .clickable { selectedTab = idx }
                        .padding(vertical = 9.dp, horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        color = if (selectedTab == idx) BeamColors.OnAccent else BeamColors.InkSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        statusNotice?.let { (msg, isError) ->
            Text(
                text = msg,
                color = if (isError) BeamColors.StatusErr else BeamColors.StatusOk,
                fontSize = 13.sp
            )
        }

        if (selectedTab == 3) {
            val isDriveInput = GoogleDriveResolver.isGoogleDriveUrl(urlInput)
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 16.dp)
            ) {
                item {
                    HardwareCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Rounded.Language, contentDescription = null, tint = BeamColors.Accent)
                                    Text(
                                        "Google Drive & Links",
                                        color = BeamColors.InkPrimary,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (driveAccount.connected) BeamColors.StatusOkSoft else BeamColors.Surface2)
                                        .border(
                                            1.dp,
                                            if (driveAccount.connected) BeamColors.StatusOk.copy(alpha = 0.5f) else BeamColors.Surface3,
                                            RoundedCornerShape(999.dp)
                                        )
                                        .clickable { showDriveAuthSheet = true }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = if (driveAccount.connected) "Drive Linked" else "Connect Drive",
                                        color = if (driveAccount.connected) BeamColors.StatusOk else BeamColors.Accent,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                            Text(
                                text = if (driveAccount.connected) {
                                    "Signed in as ${driveAccount.email} · Private and shared Drive links play without making files public."
                                } else {
                                    "Pick a private video from your Google Drive app, connect your Google Account for private links, or paste any video URL."
                                },
                                color = BeamColors.InkSecondary,
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            )
                            OutlinedTextField(
                                value = urlInput,
                                onValueChange = { urlInput = it },
                                placeholder = { Text("https://drive.google.com/file/d/... or URL", color = BeamColors.InkMuted) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (isDriveInput) {
                                Text(
                                    text = if (driveAccount.connected) {
                                        "Drive video ready · streaming privately via your Google Account"
                                    } else {
                                        "Drive video ready · opens fullscreen with quality options"
                                    },
                                    color = BeamColors.StatusOk,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        val norm = UrlSafety.normalizeWebUrl(urlInput)
                                        if (norm == null) {
                                            statusNotice = "Enter a valid website or Google Drive link (http or https)." to true
                                        } else if (!isConnected) {
                                            onGoToConnect()
                                        } else if (GoogleDriveResolver.isGoogleDriveUrl(norm)) {
                                            val fileId = GoogleDriveResolver.extractFileId(norm)
                                            if (driveAccount.connected && fileId != null) {
                                                statusNotice = "Starting private Google Drive stream…" to false
                                                scope.launch {
                                                    val meta = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                        com.beamdeck.app.cast.DriveOAuthManager.fetchFileMetadata(context, fileId)
                                                    }
                                                    val title = meta?.first ?: "Google Drive Video"
                                                    val mime = meta?.second ?: "video/mp4"
                                                    val size = meta?.third ?: -1L
                                                    val proxyUrl = PhoneMediaHostService.ensureDriveProxyUrl(
                                                        context = context,
                                                        fileId = fileId,
                                                        title = title,
                                                        preferredLocalIp = client.localIpForConnectedTv()
                                                    )
                                                    if (proxyUrl != null) {
                                                        client.sendCastStart(
                                                            url = proxyUrl,
                                                            title = title,
                                                            mediaType = CastMediaType.VIDEO,
                                                            mimeType = mime,
                                                            fileName = "$title.mp4",
                                                            fileSize = size
                                                        )
                                                        statusNotice = "Playing '$title' privately on TV." to false
                                                    } else {
                                                        client.sendOpenUrl(norm, UrlOpenMode.VIDEO_PLAYER)
                                                        statusNotice = "Opening Google Drive video on TV…" to false
                                                    }
                                                }
                                            } else {
                                                client.sendOpenUrl(norm, UrlOpenMode.VIDEO_PLAYER)
                                                statusNotice = "Opening Google Drive video on TV…" to false
                                            }
                                        } else {
                                            client.sendOpenUrl(norm, UrlOpenMode.BROWSER)
                                            statusNotice = "Opened link on TV." to false
                                        }
                                    },
                                    modifier = Modifier.weight(if (isDriveInput) 1.4f else 1f).height(46.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                                ) {
                                    Text(
                                        if (isDriveInput) "Play Drive Video" else "Open on TV",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Button(
                                    onClick = {
                                        val norm = UrlSafety.normalizeWebUrl(urlInput)
                                        if (norm == null) {
                                            statusNotice = "Enter a valid stream or Google Drive link." to true
                                        } else if (!isConnected) {
                                            onGoToConnect()
                                        } else if (isDriveInput) {
                                            client.sendOpenUrl(norm, UrlOpenMode.CLIPBOARD)
                                            statusNotice = "Copied link to TV clipboard." to false
                                        } else {
                                            client.sendOpenUrl(norm, UrlOpenMode.VIDEO_PLAYER)
                                            statusNotice = "Playing stream on TV…" to false
                                        }
                                    },
                                    modifier = Modifier.weight(1f).height(46.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp),
                                    shape = RoundedCornerShape(11.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                                ) {
                                    Text(
                                        if (isDriveInput) "Copy Link" else "Play as Video",
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // Zero-setup private Google Drive picker using the signed-in Google Drive app on the phone
                            Button(
                                onClick = {
                                    if (!isConnected) onGoToConnect() else launchPrivateDrivePicker()
                                },
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                                shape = RoundedCornerShape(11.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                            ) {
                                Text(
                                    "Pick Private Video from My Drive",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                item {
                    HardwareCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = BeamColors.Accent)
                                Text("Send a File", color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                text = "Pick any video, photo, audio track, or APK from your phone.",
                                color = BeamColors.InkSecondary,
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            )
                            Button(
                                onClick = { filePicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = BeamColors.Accent,
                                    contentColor = BeamColors.OnAccent
                                )
                            ) {
                                Text("Browse Files", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        } else {
            val itemsList = when (selectedTab) {
                0 -> videos
                1 -> photos
                else -> audioList
            }

            if (!hasMediaPerm) {
                HardwareCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("Media Library Access", color = BeamColors.InkPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Allow media access to browse your videos, photos, and music here, or pick files one by one.",
                            color = BeamColors.InkSecondary,
                            fontSize = 14.sp,
                            lineHeight = 20.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = { requestMediaAccess() },
                                modifier = Modifier.weight(1f).height(46.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                            ) {
                                Text("Allow Access", fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                            Button(
                                onClick = { filePicker.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f).height(46.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                            ) {
                                Text("Browse Any File", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            } else if (itemsList.isEmpty()) {
                HardwareCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("No items found in this folder", color = BeamColors.InkPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "You can pick any movie or file directly from Downloads or USB using Browse Any File.",
                            color = BeamColors.InkSecondary,
                            fontSize = 14.sp
                        )
                        Button(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                        ) {
                            Text("Browse Any File")
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${itemsList.size} items · Original quality",
                                color = BeamColors.InkSecondary,
                                fontSize = 13.sp
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (selectedTab == 1 && photos.size > 1) {
                                    Text(
                                        text = "Start Slideshow",
                                        color = BeamColors.Accent,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.clickable { startPhotoSlideshow() }
                                    )
                                }
                                Text(
                                    text = "Browse Any File",
                                    color = BeamColors.Accent,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.clickable { filePicker.launch(arrayOf("*/*")) }
                                )
                            }
                        }
                    }

                    items(itemsList, key = { it.uri.toString() }) { entry ->
                        MediaItemRow(
                            entry = entry,
                            onPlayNow = { castEntry(entry, enqueueOnly = false) },
                            onQueue = { castEntry(entry, enqueueOnly = true) }
                        )
                    }
                }
            }
        }
    }

    if (showDriveAuthSheet) {
        var clientIdInput by remember(driveAccount.savedClientId) { mutableStateOf(driveAccount.savedClientId) }
        var clientSecretInput by remember { mutableStateOf("") }
        var showAdvancedOAuth by remember(driveAccount.signingIn, driveAccount.statusMessage) {
            mutableStateOf(
                clientIdInput.isNotBlank() || driveAccount.signingIn || driveAccount.statusMessage != null
            )
        }
        ModalBottomSheet(
            onDismissRequest = {
                com.beamdeck.app.cast.DriveOAuthManager.cancelSignIn()
                showDriveAuthSheet = false
            },
            containerColor = BeamColors.Surface1,
            contentColor = BeamColors.InkPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    .imePadding()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Private Google Drive",
                    color = BeamColors.InkPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold
                )
                if (driveAccount.connected) {
                    Text(
                        text = "Signed in as ${driveAccount.email}. Private Google Drive links play directly on your TV without making files public.",
                        color = BeamColors.InkSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                    Button(
                        onClick = {
                            com.beamdeck.app.cast.DriveOAuthManager.disconnect(context)
                            showDriveAuthSheet = false
                        },
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.StatusErrSoft, contentColor = BeamColors.StatusErr)
                    ) {
                        Text("Disconnect Google Account", fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    Text(
                        text = "Play your private videos straight from your signed-in Google Drive app — no public link sharing needed.",
                        color = BeamColors.InkSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                    Button(
                        onClick = {
                            showDriveAuthSheet = false
                            if (!isConnected) onGoToConnect() else launchPrivateDrivePicker()
                        },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Accent, contentColor = BeamColors.OnAccent)
                    ) {
                        Text("Pick Private Video from Drive App", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(BeamColors.Surface2)
                            .border(1.dp, BeamColors.Surface3, RoundedCornerShape(10.dp))
                            .clickable { showAdvancedOAuth = !showAdvancedOAuth }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Advanced: Link Account for Pasted Links",
                            color = BeamColors.InkPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (showAdvancedOAuth) "Hide" else "Setup",
                            color = BeamColors.Accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    if (showAdvancedOAuth) {
                        Text(
                            text = "Use your own Google Cloud Desktop OAuth Client ID (read-only) to stream pasted private Drive links.",
                            color = BeamColors.InkSecondary,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                        OutlinedTextField(
                            value = clientIdInput,
                            onValueChange = { clientIdInput = it },
                            label = { Text("Google OAuth Client ID") },
                            placeholder = { Text("xxxxx.apps.googleusercontent.com", color = BeamColors.InkMuted) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = clientSecretInput,
                            onValueChange = { clientSecretInput = it },
                            label = { Text("Client Secret (optional)") },
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        driveAccount.statusMessage?.let { msg ->
                            Text(
                                text = msg,
                                color = if (driveAccount.isError) BeamColors.StatusErr else BeamColors.StatusOk,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                        Button(
                            onClick = {
                                com.beamdeck.app.cast.DriveOAuthManager.startOAuthSignIn(
                                    context = context,
                                    rawClientId = clientIdInput,
                                    rawClientSecret = clientSecretInput
                                )
                            },
                            enabled = !driveAccount.signingIn,
                            modifier = Modifier.fillMaxWidth().height(46.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = BeamColors.Surface2, contentColor = BeamColors.InkPrimary)
                        ) {
                            Text(
                                if (driveAccount.signingIn) "Waiting for Browser Sign-In…" else "Sign in with Google",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun MediaItemRow(
    entry: LocalMediaEntry,
    onPlayNow: () -> Unit,
    onQueue: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(13.dp),
        color = BeamColors.Surface1,
        border = BorderStroke(1.dp, BeamColors.Surface3),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onPlayNow)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(BeamColors.Surface2),
                contentAlignment = Alignment.Center
            ) {
                val icon = when (entry.mediaType) {
                    CastMediaType.VIDEO -> Icons.Rounded.Movie
                    CastMediaType.PHOTO -> Icons.Rounded.Image
                    CastMediaType.AUDIO -> Icons.Rounded.Audiotrack
                    CastMediaType.APK_FILE -> Icons.Rounded.FolderOpen
                }
                Icon(icon, contentDescription = null, tint = BeamColors.Accent, modifier = Modifier.size(22.dp))
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = entry.title,
                    color = BeamColors.InkPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    entry.resolutionLabel?.let { res ->
                        StatusPill(
                            text = res,
                            tone = if (res == "4K") StatusTone.OK else StatusTone.NEUTRAL
                        )
                    }
                    if (entry.readableSize.isNotEmpty()) {
                        Text(entry.readableSize, color = BeamColors.InkSecondary, fontSize = 12.sp)
                    }
                }
            }

            IconButton(onClick = onQueue, modifier = Modifier.size(44.dp)) {
                Icon(Icons.Rounded.AddToQueue, contentDescription = "Add to TV Queue", tint = BeamColors.InkSecondary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NowPlayingCard(
    clientState: PhoneClientState,
    client: PhoneControlClient
) {
    val cs = clientState.castState
    var draggingFraction by remember { mutableStateOf<Float?>(null) }
    var showQualitySheet by remember { mutableStateOf(false) }

    HardwareCard(fill = BeamColors.Surface1) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cs.title.ifBlank { "Playing on TV" },
                        color = BeamColors.InkPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val qualitySuffix = if (cs.selectedQuality.isNotBlank() && cs.availableQualities.size > 1) {
                        " · ${cs.selectedQuality}"
                    } else ""
                    val queueSuffix = if (cs.queueSize > 1) " · ${cs.queueIndex + 1}/${cs.queueSize}" else ""
                    Text(
                        text = cs.qualityBadgePlain + qualitySuffix + queueSuffix,
                        color = BeamColors.StatusOk,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                IconButton(onClick = { client.sendCastControl("STOP") }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Rounded.Stop, contentDescription = "Stop Casting", tint = BeamColors.StatusErr)
                }
            }

            if (cs.mediaType == CastMediaType.VIDEO) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1.25f)
                            .height(36.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(BeamColors.AccentSoft)
                            .border(1.dp, BeamColors.Accent, RoundedCornerShape(8.dp))
                            .clickable { showQualitySheet = true }
                            .padding(horizontal = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            Icons.Rounded.HighQuality,
                            contentDescription = "Quality & Buffer",
                            tint = BeamColors.Accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = cs.selectedQuality.ifBlank { "Auto" },
                            color = BeamColors.Accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val controls = listOf(
                        Triple(Icons.Rounded.AspectRatio, "Aspect", "ASPECT_CYCLE") to 1.0f,
                        Triple(Icons.Rounded.Subtitles, "CC", "SUBTITLE_CYCLE") to 0.85f,
                        Triple(Icons.Rounded.Info, "Stats", "INFO_TOGGLE") to 0.9f
                    )
                    controls.forEach { (item, w) ->
                        val (icon, label, action) = item
                        Row(
                            modifier = Modifier
                                .weight(w)
                                .height(36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(BeamColors.Surface2)
                                .border(1.dp, BeamColors.Surface3, RoundedCornerShape(8.dp))
                                .clickable { client.sendCastControl(action) }
                                .padding(horizontal = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(icon, contentDescription = label, tint = BeamColors.InkSecondary, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = label,
                                color = BeamColors.InkSecondary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (cs.durationMs > 0L) {
                val liveFraction = (cs.positionMs.toFloat() / cs.durationMs.toFloat()).coerceIn(0f, 1f)
                val bufferedFraction = (cs.bufferedPositionMs.toFloat() / cs.durationMs.toFloat()).coerceIn(liveFraction, 1f)
                val activeFraction = draggingFraction ?: liveFraction
                val displayedPosMs = (activeFraction * cs.durationMs).toLong()
                val bufferedAheadSec = ((cs.bufferedPositionMs - cs.positionMs).coerceAtLeast(0L) / 1000L)
                val isDark = BeamColors.isDark
                val trackBaseColor = if (isDark) Color.White.copy(alpha = 0.20f) else BeamColors.Surface3
                val trackLoadedColor = if (isDark) Color.White.copy(alpha = 0.52f) else BeamColors.InkSecondary.copy(alpha = 0.45f)
                val trackPlayedColor = BeamColors.Accent

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Slider(
                        value = activeFraction,
                        onValueChange = { f -> draggingFraction = f },
                        onValueChangeFinished = {
                            val target = draggingFraction
                            draggingFraction = null
                            if (target != null) {
                                client.sendCastControl("SEEK", (target * cs.durationMs).toLong())
                            }
                        },
                        thumb = {
                            Box(
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(androidx.compose.foundation.shape.CircleShape)
                                    .background(trackPlayedColor)
                            )
                        },
                        track = { sliderState ->
                            val frac = sliderState.value.coerceIn(0f, 1f)
                            Canvas(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                            ) {
                                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                                drawRoundRect(
                                    color = trackBaseColor,
                                    topLeft = Offset.Zero,
                                    size = size,
                                    cornerRadius = radius
                                )
                                val bufW = size.width * bufferedFraction
                                if (bufW > 0f) {
                                    drawRoundRect(
                                        color = trackLoadedColor,
                                        topLeft = Offset.Zero,
                                        size = Size(bufW, size.height),
                                        cornerRadius = radius
                                    )
                                }
                                val playW = size.width * frac
                                if (playW > 0f) {
                                    drawRoundRect(
                                        color = trackPlayedColor,
                                        topLeft = Offset.Zero,
                                        size = Size(playW, size.height),
                                        cornerRadius = radius
                                    )
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(30.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = formatCastTime(displayedPosMs),
                            color = BeamColors.InkSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        if (bufferedAheadSec > 0L) {
                            Text(
                                text = "Loaded +${bufferedAheadSec}s",
                                color = BeamColors.InkMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Text(
                            text = formatCastTime(cs.durationMs),
                            color = BeamColors.InkSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (cs.queueSize > 1) {
                    IconButton(onClick = { client.sendCastControl("PREV") }) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = BeamColors.InkPrimary)
                    }
                }
                if (cs.mediaType != CastMediaType.PHOTO) {
                    IconButton(onClick = { client.sendCastControl("SEEK_REL", -10_000L) }) {
                        Icon(Icons.Rounded.Replay10, contentDescription = "Back 10s", tint = BeamColors.InkPrimary)
                    }
                    IconButton(
                        onClick = { client.sendCastControl("TOGGLE_PLAY") },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(BeamColors.Accent)
                    ) {
                        Icon(
                            if (cs.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = BeamColors.OnAccent
                        )
                    }
                    IconButton(onClick = { client.sendCastControl("SEEK_REL", 10_000L) }) {
                        Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10s", tint = BeamColors.InkPrimary)
                    }
                } else {
                    IconButton(onClick = { client.sendCastControl("SLIDESHOW_TOGGLE") }) {
                        Icon(
                            Icons.Rounded.Slideshow,
                            contentDescription = "Slideshow",
                            tint = if (cs.slideshowActive) BeamColors.Accent else BeamColors.InkPrimary
                        )
                    }
                }
                if (cs.queueSize > 1) {
                    IconButton(onClick = { client.sendCastControl("NEXT") }) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = BeamColors.InkPrimary)
                    }
                }
            }
        }
    }

    if (showQualitySheet) {
        val qualitiesList = cs.availableQualities.ifEmpty { listOf(cs.selectedQuality.ifBlank { "Original" }) }
        val bufferOptions = listOf(
            Triple("STANDARD", "Standard (Smooth)", "Pre-loads 25–90s + disk cache"),
            Triple("ANTI_BUFFER", "Max Anti-Buffer", "Pre-loads 45–120s for slow Wi-Fi"),
            Triple("FAST_START", "Fast Start", "Starts faster on strong Wi-Fi")
        )
        ModalBottomSheet(
            onDismissRequest = { showQualitySheet = false },
            containerColor = BeamColors.Surface1,
            contentColor = BeamColors.InkPrimary
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Quality & Buffering",
                    color = BeamColors.InkPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (qualitiesList.size > 1) {
                        "Pick Auto to adapt automatically, or choose a fixed resolution."
                    } else {
                        "This video source provides one resolution. Use Buffering Mode below to eliminate stutter."
                    },
                    color = BeamColors.InkSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )
                qualitiesList.forEach { q ->
                    val selected = q.equals(cs.selectedQuality, ignoreCase = true) || qualitiesList.size == 1
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (selected) BeamColors.AccentSoft else BeamColors.Surface2)
                            .border(
                                1.dp,
                                if (selected) BeamColors.Accent else BeamColors.Surface3,
                                RoundedCornerShape(11.dp)
                            )
                            .clickable {
                                if (qualitiesList.size > 1) {
                                    client.sendCastQuality(q)
                                }
                                showQualitySheet = false
                            }
                            .padding(horizontal = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (q.equals("Original", ignoreCase = true) && cs.height > 0) "Original (${cs.height}p)" else q,
                            color = if (selected) BeamColors.Accent else BeamColors.InkPrimary,
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                        )
                        Text(
                            text = when {
                                selected -> "Active"
                                q.equals("Auto", ignoreCase = true) -> "Recommended"
                                q.equals("Original", ignoreCase = true) -> "Full source"
                                else -> "Switch"
                            },
                            color = if (selected) BeamColors.Accent else BeamColors.InkMuted,
                            fontSize = 12.sp
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Buffering Mode (Disk Cache Always On)",
                    color = BeamColors.InkPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                bufferOptions.forEach { (id, label, desc) ->
                    val active = cs.bufferMode.equals(id, ignoreCase = true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (active) BeamColors.AccentSoft else BeamColors.Surface2)
                            .border(
                                1.dp,
                                if (active) BeamColors.Accent else BeamColors.Surface3,
                                RoundedCornerShape(11.dp)
                            )
                            .clickable {
                                client.sendCastBufferMode(id)
                                showQualitySheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = label,
                                color = if (active) BeamColors.Accent else BeamColors.InkPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                            )
                            Text(
                                text = desc,
                                color = BeamColors.InkSecondary,
                                fontSize = 12.sp
                            )
                        }
                        if (active) {
                            Spacer(Modifier.width(8.dp))
                            Text("Active", color = BeamColors.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

private fun formatCastTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val h = totalSec / 3600L
    val m = (totalSec % 3600L) / 60L
    val s = totalSec % 60L
    return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}
