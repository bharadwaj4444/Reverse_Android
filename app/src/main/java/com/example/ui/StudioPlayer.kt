package com.example.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.example.ExportFormat
import com.example.MainViewModel
import com.example.MediaType
import com.example.PlayerState
import com.example.ProcessState
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudioPlayerScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val scrollState = rememberScrollState()

    var showExportDialog by remember { mutableStateOf(false) }
    var showHeaderMenu by remember { mutableStateOf(false) }

    // Media3 ExoPlayer instance setup
    val exoPlayer = remember {
        ExoPlayer.Builder(context).build().apply {
            repeatMode = Player.REPEAT_MODE_ONE
        }
    }

    // Dynamic Pitch & Speed playback parameter modifier
    LaunchedEffect(uiState.speed, uiState.pitch) {
        val params = PlaybackParameters(uiState.speed, uiState.pitch)
        exoPlayer.playbackParameters = params
    }

    // Playback state synchronization: Uri change or reverse status toggle
    LaunchedEffect(uiState.mediaUri, uiState.isPlayingReversed, uiState.reversedFileUri) {
        val activeUri = if (uiState.isPlayingReversed) uiState.reversedFileUri else uiState.mediaUri
        if (activeUri != null) {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            val mediaItem = MediaItem.fromUri(activeUri)
            exoPlayer.setMediaItem(mediaItem)
            exoPlayer.prepare()
            exoPlayer.play()
        } else {
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            exoPlayer.release()
        }
    }

    // Media Selection Launchers
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            val mimeType = context.contentResolver.getType(uri)
            viewModel.selectMedia(uri, mimeType)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFFEF7FF))
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .verticalScroll(scrollState),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // Upper Title Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Reverse Editor",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1D1B20),
                        letterSpacing = (-0.5).sp
                    )
                    Text(
                        text = "Real-time audio & video processing deck",
                        fontSize = 12.sp,
                        color = Color(0xFF49454F),
                        fontWeight = FontWeight.Medium
                    )
                }
                Box {
                    IconButton(
                        onClick = { showHeaderMenu = true },
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFFEADDFF))
                            .testTag("reload_file_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = "Load File",
                            tint = Color(0xFF21005D)
                        )
                    }

                    DropdownMenu(
                        expanded = showHeaderMenu,
                        onDismissRequest = { showHeaderMenu = false },
                        modifier = Modifier.background(Color.White)
                    ) {
                        DropdownMenuItem(
                            text = { Text("Choose Audio File") },
                            leadingIcon = { Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color(0xFF6750A4)) },
                            onClick = {
                                showHeaderMenu = false
                                filePickerLauncher.launch("audio/*")
                            },
                            modifier = Modifier.testTag("menu_choose_audio")
                        )
                        DropdownMenuItem(
                            text = { Text("Choose Video File") },
                            leadingIcon = { Icon(Icons.Default.Videocam, contentDescription = null, tint = Color(0xFF6750A4)) },
                            onClick = {
                                showHeaderMenu = false
                                filePickerLauncher.launch("video/*")
                            },
                            modifier = Modifier.testTag("menu_choose_video")
                        )
                        DropdownMenuItem(
                            text = { Text("Choose Any Media") },
                            leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, tint = Color(0xFF6750A4)) },
                            onClick = {
                                showHeaderMenu = false
                                filePickerLauncher.launch("*/*")
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // MAIN INTERFACE
            if (uiState.mediaType == MediaType.NONE) {
                // Empty landing spot
                LandingStage(
                    onSelectAudio = { filePickerLauncher.launch("audio/*") },
                    onSelectVideo = { filePickerLauncher.launch("video/*") }
                )
            } else {
                // Deck active layout
                ActivePlayerDeck(
                    uiState = uiState,
                    exoPlayer = exoPlayer,
                    viewModel = viewModel,
                    onOpenExport = { showExportDialog = true },
                    onLoadNew = { mime -> filePickerLauncher.launch(mime) }
                )
            }

            Spacer(modifier = Modifier.height(32.dp))
        }

        // Floating Processing Loading Overlay
        if (uiState.processState == ProcessState.PROCESSING) {
            Card(
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 32.dp)
                    .shadow(8.dp, RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0xFF6750A4).copy(alpha = 0.2f), RoundedCornerShape(16.dp)),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFF3EDF7)),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier.padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        color = Color(0xFF6750A4),
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column {
                        Text(
                            text = "Processing stream...",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1D1B20)
                        )
                        Text(
                            text = uiState.processMessage,
                            fontSize = 12.sp,
                            color = Color(0xFF49454F)
                        )
                    }
                }
            }
        }

        // Export Selector Dialog
        if (showExportDialog) {
            ExportModal(
                uiState = uiState,
                onDismiss = { showExportDialog = false },
                onExport = { format ->
                    showExportDialog = false
                    viewModel.exportEditedMedia(format) { destUri ->
                        if (destUri != null) {
                            shareMediaFile(context, destUri, if (uiState.mediaType == MediaType.AUDIO) "audio/*" else "video/*")
                        }
                    }
                }
            )
        }
    }
}

@Composable
fun LandingStage(
    onSelectAudio: () -> Unit,
    onSelectVideo: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
            .shadow(4.dp, RoundedCornerShape(24.dp))
            .border(1.dp, Color(0xFFE7E0EC), RoundedCornerShape(24.dp)),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFF3EDF7)),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFEADDFF)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.MusicVideo,
                    contentDescription = "File placeholder icon",
                    tint = Color(0xFF21005D),
                    modifier = Modifier.size(32.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Reverse Editor",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF1D1B20),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Import an audio track or a video clip to play in reverse, customize parameters in real-time, and export instantly.",
                fontSize = 13.sp,
                color = Color(0xFF49454F),
                textAlign = TextAlign.Center,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 12.dp)
            )

            Spacer(modifier = Modifier.height(24.dp))

            Text(
                text = "CHOOSE MEDIA TYPE",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF49454F),
                letterSpacing = 1.sp,
                modifier = Modifier.padding(bottom = 12.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Card(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelectAudio() }
                        .border(1.dp, Color(0xFFE7E0EC), RoundedCornerShape(16.dp))
                        .testTag("select_audio_option"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = "Audio track option",
                            tint = Color(0xFF6750A4),
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Audio File",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1D1B20),
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "MP3, WAV, M4A",
                            fontSize = 11.sp,
                            color = Color(0xFF49454F),
                            textAlign = TextAlign.Center
                        )
                    }
                }

                Card(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { onSelectVideo() }
                        .border(1.dp, Color(0xFFE7E0EC), RoundedCornerShape(16.dp))
                        .testTag("select_video_option"),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Default.Videocam,
                            contentDescription = "Video clip option",
                            tint = Color(0xFF6750A4),
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Video File",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1D1B20),
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "MP4, MKV, MOV",
                            fontSize = 11.sp,
                            color = Color(0xFF49454F),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ActivePlayerDeck(
    uiState: PlayerState,
    exoPlayer: ExoPlayer,
    viewModel: MainViewModel,
    onOpenExport: () -> Unit,
    onLoadNew: (String) -> Unit
) {
    Column {
        // PLAYBACK RENDER CARD
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(12.dp, RoundedCornerShape(24.dp))
                .border(2.dp, Color(0xFFEADDFF), RoundedCornerShape(24.dp)),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1D1B20)), // Slate dark interior for theatre view
            shape = RoundedCornerShape(24.dp)
        ) {
            if (uiState.mediaType == MediaType.VIDEO) {
                // Video Screen
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .background(Color.Black)
                ) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                player = exoPlayer
                                useController = true
                            }
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("video_player_rendering")
                    )

                    // Reversed status badge
                    Box(
                        modifier = Modifier
                            .padding(12.dp)
                            .align(Alignment.TopEnd)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                if (uiState.isPlayingReversed) Color(0xFFBA1A1A) else Color(0xFF6750A4)
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (uiState.isPlayingReversed) "REVERSED" else "ORIGINAL",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        )
                    }
                }
            } else {
                // Audio Canvas Visualizer
                AudioDiscVisualizer(
                    isPlaying = exoPlayer.isPlaying,
                    isPlayingReversed = uiState.isPlayingReversed,
                    speed = uiState.speed
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // FILE SPECS INFO BAR
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFFF3EDF7))
                .border(1.dp, Color(0xFFE7E0EC), RoundedCornerShape(12.dp))
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (uiState.mediaType == MediaType.AUDIO) Icons.Default.MusicNote else Icons.Default.Videocam,
                    contentDescription = "Format icon",
                    tint = Color(0xFF6750A4)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = if (uiState.mediaType == MediaType.AUDIO) "Audio Track Loaded" else "Video Clip Loaded",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1D1B20)
                    )
                    Text(
                        text = if (uiState.isPlayingReversed) "Reversing channel engine active." else "Streaming primary master output.",
                        fontSize = 11.sp,
                        color = Color(0xFF49454F)
                    )
                }
            }
            var showChangeMenu by remember { mutableStateOf(false) }
            Box {
                TextButton(
                    onClick = { showChangeMenu = true },
                    modifier = Modifier.testTag("change_file_button")
                ) {
                    Text("Change File", color = Color(0xFF6750A4), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                DropdownMenu(
                    expanded = showChangeMenu,
                    onDismissRequest = { showChangeMenu = false },
                    modifier = Modifier.background(Color.White)
                ) {
                    DropdownMenuItem(
                        text = { Text("Choose Audio File") },
                        leadingIcon = { Icon(Icons.Default.MusicNote, contentDescription = null, tint = Color(0xFF6750A4)) },
                        onClick = {
                            showChangeMenu = false
                            onLoadNew("audio/*")
                        },
                        modifier = Modifier.testTag("change_menu_audio")
                    )
                    DropdownMenuItem(
                        text = { Text("Choose Video File") },
                        leadingIcon = { Icon(Icons.Default.Videocam, contentDescription = null, tint = Color(0xFF6750A4)) },
                        onClick = {
                            showChangeMenu = false
                            onLoadNew("video/*")
                        },
                        modifier = Modifier.testTag("change_menu_video")
                    )
                    DropdownMenuItem(
                        text = { Text("Choose Any Media") },
                        leadingIcon = { Icon(Icons.Default.Folder, contentDescription = null, tint = Color(0xFF6750A4)) },
                        onClick = {
                            showChangeMenu = false
                            onLoadNew("*/*")
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // DECK CONTROLS (PITCH & SPEED TUNERS)
        Text(
            text = "PARAMETER CONTROLS",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF49454F),
            letterSpacing = 1.sp,
            modifier = Modifier.padding(bottom = 8.dp)
        )

        // 1. PITCH CONTROL
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFF3EDF7)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Pitch tune icon",
                            tint = Color(0xFF6750A4),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Real-time Pitch Adjustment",
                            color = Color(0xFF1D1B20),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = String.format("%.2fx factor", uiState.pitch),
                        color = Color(0xFF6750A4),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Slider(
                    value = uiState.pitch,
                    onValueChange = { viewModel.setPitch(it) },
                    valueRange = 0.5f..2.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF6750A4),
                        activeTrackColor = Color(0xFF6750A4),
                        inactiveTrackColor = Color(0xFFE7E0EC)
                    ),
                    modifier = Modifier.testTag("pitch_adjustment_slider")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Deep Bass (0.5x)", fontSize = 10.sp, color = Color(0xFF49454F))
                    Text(text = "Normal", fontSize = 10.sp, color = Color(0xFF49454F))
                    Text(text = "High Vocal (2.0x)", fontSize = 10.sp, color = Color(0xFF49454F))
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 2. SPEED TUNER (SLOW MOTION)
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFF3EDF7)),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.SlowMotionVideo,
                            contentDescription = "Slow Motion icon",
                            tint = Color(0xFF6750A4),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Slow-Motion & Speed Speed",
                            color = Color(0xFF1D1B20),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = String.format("%.2fx speed", uiState.speed),
                        color = Color(0xFF6750A4),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Slider(
                    value = uiState.speed,
                    onValueChange = { viewModel.setSpeed(it) },
                    valueRange = 0.25f..2.0f,
                    colors = SliderDefaults.colors(
                        thumbColor = Color(0xFF6750A4),
                        activeTrackColor = Color(0xFF6750A4),
                        inactiveTrackColor = Color(0xFFE7E0EC)
                    ),
                    modifier = Modifier.testTag("speed_playback_slider")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Extreme Slow-Mo (0.25x)", fontSize = 10.sp, color = Color(0xFF49454F))
                    Text(text = "Normal", fontSize = 10.sp, color = Color(0xFF49454F))
                    Text(text = "Fast Forward (2.0x)", fontSize = 10.sp, color = Color(0xFF49454F))
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // ENGINE SELECTION (PLAY REVERSED ACCENT)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFFF3EDF7))
                .border(2.dp, Color(0xFFD0BCFF), RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFEADDFF)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SwapHorizontalCircle,
                        contentDescription = "Reverse option",
                        tint = Color(0xFF6750A4)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Reverse Playback Engine",
                        color = Color(0xFF1D1B20),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Inverts frame & sample chronology",
                        color = Color(0xFF49454F),
                        fontSize = 11.sp
                    )
                }
            }

            Switch(
                checked = uiState.isPlayingReversed,
                onCheckedChange = { viewModel.toggleReversedPlayback(it) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color(0xFF6750A4),
                    checkedTrackColor = Color(0xFFD0BCFF),
                    uncheckedThumbColor = Color(0xFF49454F),
                    uncheckedTrackColor = Color(0xFFE7E0EC)
                ),
                modifier = Modifier.testTag("reverse_playback_switch")
            )
        }

        // Subtitle Alert for slow conversions on Video Files
        if (uiState.mediaType == MediaType.VIDEO && uiState.reversedFileUri == null) {
            AnimatedVisibility(visible = !uiState.isPlayingReversed) {
                Text(
                    text = "* Toggling Reverse for Video will automatically trigger a frame-by-frame background transcoder. Requires a few seconds.",
                    fontSize = 10.sp,
                    color = Color(0xFF49454F),
                    modifier = Modifier.padding(top = 8.dp, start = 4.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(30.dp))

        // INTEGRATED STATE / EXPORT ACTIONS
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                onClick = onOpenExport,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF6750A4),
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("export_trigger_button")
            ) {
                Icon(
                    imageVector = Icons.Default.IosShare,
                    contentDescription = "Export design",
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Export and Share",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp
                )
            }
        }

        // Status / Error Banner
        if (uiState.processState == ProcessState.ERROR) {
            Spacer(modifier = Modifier.height(16.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFDAD9)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Error,
                        contentDescription = "Error notification",
                        tint = Color(0xFFBA1A1A)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = uiState.processMessage,
                        color = Color(0xFFBA1A1A),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
fun AudioDiscVisualizer(isPlaying: Boolean, isPlayingReversed: Boolean, speed: Float) {
    val infiniteTransition = rememberInfiniteTransition(label = "DiscRotation")
    
    // Smooth infinite rotation
    val angle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = if (isPlayingReversed) -360f else 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = (4000 / speed).toInt().coerceAtLeast(500), easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "angleRotation"
    )

    // Glowing particle animations
    val pulsation by infiniteTransition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "visualRadius"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(200.dp),
            contentAlignment = Alignment.Center
        ) {
            // Soft lavender glow backdrop
            Box(
                modifier = Modifier
                    .size(175.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color(0xFFEADDFF).copy(alpha = 0.3f),
                                Color.Transparent
                            )
                        )
                    )
            )

            // Dynamic orbit tracks
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2, size.height / 2)
                val baseRadius = 90.dp.toPx()
                val pulseRadius = baseRadius * (if (isPlaying) pulsation else 1.0f)

                // Outer professional circle brush
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color(0xFFD0BCFF).copy(alpha = 0.6f),
                            Color(0xFF6750A4).copy(alpha = 0.6f),
                            Color(0xFFD0BCFF).copy(alpha = 0.6f)
                        )
                    ),
                    radius = pulseRadius,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )

                // Fine inner tick lines
                val numTicks = 30
                for (t in 0 until numTicks) {
                    val theta = (t * 2 * Math.PI / numTicks).toFloat()
                    val cosT = kotlin.math.cos(theta)
                    val sinT = sin(theta)
                    val tickLen = 8.dp.toPx()
                    val start = Offset(
                        center.x + (pulseRadius - tickLen) * cosT,
                        center.y + (pulseRadius - tickLen) * sinT
                    )
                    val end = Offset(
                        center.x + pulseRadius * cosT,
                        center.y + pulseRadius * sinT
                    )
                    drawLine(
                        color = Color(0xFF6750A4).copy(alpha = 0.4f),
                        start = start,
                        end = end,
                        strokeWidth = 1.dp.toPx()
                    )
                }
            }

            // Spinning core Vinyl Disk in Obsidian Slate Mode
            Box(
                modifier = Modifier
                    .size(130.dp)
                    .rotate(if (isPlaying) angle else 0f)
                    .clip(CircleShape)
                    .background(Color(0xFF1D1B20))
                    .border(2.dp, Color(0xFF49454F).copy(alpha = 0.3f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                // Vinyl grooves
                Box(
                    modifier = Modifier
                        .size(100.dp)
                        .border(1.dp, Color(0xFF49454F).copy(alpha = 0.15f), CircleShape)
                ) {
                    Box(
                        modifier = Modifier
                            .size(70.dp)
                            .align(Alignment.Center)
                            .border(1.dp, Color(0xFF49454F).copy(alpha = 0.15f), CircleShape)
                    )
                }

                // Center Label
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color(0xFFD0BCFF), Color(0xFF6750A4))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlayingReversed) Icons.Default.SkipPrevious else Icons.Default.PlayArrow,
                        contentDescription = "Playing direction status",
                        tint = Color.White,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        Text(
            text = if (isPlaying) "PLAYING MASTER STREAM" else "DECK SUSPENDED",
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = if (isPlaying) Color(0xFF6750A4) else Color(0xFF49454F),
            fontFamily = FontFamily.Monospace,
            letterSpacing = 2.sp
        )
    }
}

@Composable
fun ExportModal(
    uiState: PlayerState,
    onDismiss: () -> Unit,
    onExport: (ExportFormat) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "EXPORT FORMAT OPTIONS",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF6750A4),
                fontFamily = FontFamily.Monospace,
                letterSpacing = 1.sp
            )
        },
        text = {
            Column {
                Text(
                    text = "Select one of high-quality target master containers to build and share.",
                    fontSize = 13.sp,
                    color = Color(0xFF49454F),
                    modifier = Modifier.padding(bottom = 16.dp)
                )

                if (uiState.mediaType == MediaType.AUDIO) {
                    // Audio exports
                    ExportOptionCard(
                        format = ExportFormat.WAV,
                        desc = "Lossless 16-bit Master waveform format. Perfect details.",
                        onClick = { onExport(ExportFormat.WAV) }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    ExportOptionCard(
                        format = ExportFormat.M4A,
                        desc = "AAC compressed high-fidelity track. Extremely efficient.",
                        onClick = { onExport(ExportFormat.M4A) }
                    )
                } else {
                    // Video exports
                    ExportOptionCard(
                        format = ExportFormat.MP4_720P,
                        desc = "HD Ready 720p output. Fast processing.",
                        onClick = { onExport(ExportFormat.MP4_720P) }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    ExportOptionCard(
                        format = ExportFormat.MP4_1080P,
                        desc = "Full HD 1080p output. Peak mobile resolution.",
                        onClick = { onExport(ExportFormat.MP4_1080P) }
                    )
                }
            }
        },
        shape = RoundedCornerShape(20.dp),
        containerColor = Color(0xFFFEF7FF),
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = Color(0xFF6750A4), fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun ExportOptionCard(
    format: ExportFormat,
    desc: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .border(1.dp, Color(0xFFE7E0EC), RoundedCornerShape(12.dp))
            .testTag("export_option_${format.name.lowercase()}"),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFF3EDF7))
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.SaveAlt,
                contentDescription = "Export click option",
                tint = Color(0xFF6750A4),
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column {
                Text(
                    text = format.displayName,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1D1B20)
                )
                Text(
                    text = desc,
                    fontSize = 11.sp,
                    color = Color(0xFF49454F),
                    lineHeight = 15.sp
                )
            }
        }
    }
}

private fun shareMediaFile(context: Context, fileUri: Uri, mimeType: String) {
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, fileUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(shareIntent, "Share Edited File"))
}
