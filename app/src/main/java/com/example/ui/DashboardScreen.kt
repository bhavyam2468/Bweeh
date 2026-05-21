package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.RecordingService
import com.example.mp4.RollingBufferManager
import com.example.viewmodel.RecordingViewModel
import com.example.viewmodel.SavedClip
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(viewModel: RecordingViewModel) {
    val context = LocalContext.current
    val isRecording by viewModel.isRecording.collectAsState()
    val durationMs by viewModel.currentDurationMs.collectAsState()
    val activeChunks by viewModel.currentBufferChunks.collectAsState()
    val latestSaveStatus by viewModel.latestSaveStatus.collectAsState()
    
    val savedClips by viewModel.savedClips.collectAsState()
    val isBatteryOptimizedIgnored by viewModel.isBatteryOptimizationIgnored.collectAsState()
    val isOverlayGranted by viewModel.isOverlayGranted.collectAsState()
    
    val isLowPowerMode by viewModel.isLowPowerMode.collectAsState()
    val isMicAudioEnabled by viewModel.isMicAudioEnabled.collectAsState()

    // Query file sizes dynamically
    val totalSavedSizeMB = remember(savedClips) {
        val bytes = savedClips.sumOf { it.file.length() }
        val tempDir = File(context.cacheDir, "recording_chunks")
        val tempBytes = tempDir.listFiles()?.sumOf { it.length() } ?: 0L
        String.format("%.1f", (bytes + tempBytes) / (1024.0 * 1024.0))
    }

    // Request permissions launcher
    var hasNotificationPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    val requestNotificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasNotificationPermission = isGranted
    }

    // MediaProjection permission launcher
    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(context, RecordingService::class.java).apply {
                action = RecordingService.ACTION_START_RECORDING
                putExtra(RecordingService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(RecordingService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(context, serviceIntent)
            Toast.makeText(context, "DVR Rolling Buffer Started!", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "Media projection authorization is required.", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Pulsing red live status circle
                        val infiniteTransition = rememberInfiniteTransition(label = "pulse_header")
                        val headerDotAlpha by infiniteTransition.animateFloat(
                            initialValue = 0.4f,
                            targetValue = 1.0f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(1200),
                                repeatMode = RepeatMode.Reverse
                            ),
                            label = "alpha_header"
                        )
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (isRecording) Color(0xFFEF4444) else Color(0xFF919194))
                                .alpha(if (isRecording) headerDotAlpha else 1.0f)
                                .border(
                                    1.dp,
                                    if (isRecording) Color(0xFFEF4444).copy(alpha = 0.6f) else Color.Transparent,
                                    CircleShape
                                )
                        )
                        Text(
                            text = "OmniRecorder",
                            fontWeight = FontWeight.Medium,
                            fontSize = 20.sp,
                            color = Color.White
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            viewModel.refreshPermissionStates()
                            viewModel.loadSavedClips()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh Data",
                            tint = Color(0xFFE2E2E6)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color(0xFF1A1C1E)
                )
            )
        },
        containerColor = Color(0xFF1A1C1E) // Immersive UI primary dark
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(bottom = 32.dp, top = 16.dp, start = 16.dp, end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Segment 1: Compact Notification Card mimicking system UI (Always displayed for high fidelity)
            item {
                SystemNotificationCard(
                    isRecording = isRecording,
                    activeChunks = activeChunks,
                    latestSaveStatus = latestSaveStatus,
                    onSaveOption = { duration, label ->
                        if (isRecording) {
                            viewModel.saveImmediateSession(duration, label)
                        } else {
                            Toast.makeText(context, "Start the Rolling DVR to capture past moments!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onStop = { viewModel.stopRecording() }
                )
            }

            // Segment 2: Circular Dynamic Immersive Trigger Button (Large elegant controller)
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    ImmersiveCircularTrigger(
                        isRecording = isRecording,
                        durationMs = durationMs,
                        isNotificationGranted = hasNotificationPermission,
                        onRequestNotificationPermission = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                requestNotificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        },
                        onStartDVR = {
                            val projectionManager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                            projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
                        },
                        onStopDVR = { viewModel.stopRecording() }
                    )
                }
            }

            // Segment 3: Storage & Health Metrics (2-column layout requested by design)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Left Column Card: Storage Usage
                    Card(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF2E3032))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "STORAGE USAGE",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFD0BCFF),
                                letterSpacing = 1.sp
                            )
                            Text(
                                text = "$totalSavedSizeMB MB",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            // Small custom progress meter
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1A1C1E))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(0.33f) // stylized percentage
                                        .height(4.dp)
                                        .background(Color(0xFFD0BCFF))
                                )
                            }
                        }
                    }

                    // Right Column Card: Device Health Metrics
                    Card(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF2E3032))
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "DVR HEALTH",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFD0BCFF),
                                letterSpacing = 1.sp
                            )
                            Text(
                                text = if (isRecording) "Good" else "Standing By",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White
                            )
                            Text(
                                text = if (isLowPowerMode) "15 FPS • Battery Saved" else "30 FPS • Ultra Capture",
                                fontSize = 10.sp,
                                color = Color(0xFF919194)
                            )
                        }
                    }
                }
            }

            // Segment 4: Service Hardware Requirements (Permissions Card)
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0x1AD0BCFF)),
                    border = BorderStroke(1.dp, Color(0x33D0BCFF))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "SERVICE REQUIREMENTS",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFD0BCFF),
                            letterSpacing = 1.sp
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Condition 1: Battery Optimizations Block
                            RequirementRow(
                                label = "Battery Optimizations Disabled",
                                isGranted = isBatteryOptimizedIgnored,
                                onConfigure = {
                                    try {
                                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        }
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        try {
                                            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                            }
                                            context.startActivity(intent)
                                        } catch (ex: Exception) {
                                            Toast.makeText(context, "Could not open battery settings.", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            )

                            // Condition 2: Screen Overlays Permission
                            RequirementRow(
                                label = "System Overlay Permission",
                                isGranted = isOverlayGranted,
                                onConfigure = {
                                    try {
                                        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                                            data = Uri.parse("package:${context.packageName}")
                                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                        }
                                        context.startActivity(intent)
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Could not launch overlay manager.", Toast.LENGTH_LONG).show()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            // Segment 5: Audio & Power Configuration switches
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF2E3032)),
                    border = BorderStroke(1.dp, Color(0xFF454749))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "DVR VIDEO CONTROLS",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFD0BCFF),
                            letterSpacing = 1.sp
                        )

                        // Low power switch
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Low Power Mode", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.White)
                                Text("Lowers framerate limit and scales dimensions to conserve runtime battery.", fontSize = 11.sp, color = Color(0xFF919194))
                            }
                            Switch(
                                checked = isLowPowerMode,
                                onCheckedChange = { viewModel.toggleLowPowerMode(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color(0xFFD0BCFF),
                                    checkedTrackColor = Color(0xFF4F378B)
                                )
                            )
                        }

                        HorizontalDivider(color = Color(0xFF454749))

                        // Mic voice switch
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Capture Audio Stream", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color.White)
                                Text("Includes surrounding microphone vocals into the rolling clip buffer files.", fontSize = 11.sp, color = Color(0xFF919194))
                            }
                            Switch(
                                checked = isMicAudioEnabled,
                                onCheckedChange = { viewModel.toggleMicAudio(it) },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Color(0xFFD0BCFF),
                                    checkedTrackColor = Color(0xFF4F378B)
                                )
                            )
                        }
                    }
                }
            }

            // Segment 6: Saved Clips Gallery Heading
            item {
                Text(
                    text = "VAULT SAVED RECORDINGS",
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = Color(0xFFD0BCFF),
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            // Segment 7: Lists or Empty Placeholders styled premium
            if (savedClips.isEmpty()) {
                item {
                    EmptyGalleryPlaceholder()
                }
            } else {
                items(savedClips, key = { it.file.absolutePath }) { clip ->
                    SavedClipItem(
                        clip = clip,
                        onPlay = { viewModel.playClip(clip) },
                        onShare = { viewModel.shareClip(clip) },
                        onDelete = { viewModel.deleteClip(clip) }
                    )
                }
            }
        }
    }
}

@Composable
fun SystemNotificationCard(
    isRecording: Boolean,
    activeChunks: Int,
    latestSaveStatus: RecordingService.SaveStatus,
    onSaveOption: (Long, String) -> Unit,
    onStop: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2E3032)),
        border = BorderStroke(1.dp, Color(0xFF454749))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Card notification title bar mimicking Android drawer panel
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "SYSTEM NOTIFICATION",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFD0BCFF),
                        letterSpacing = 1.sp
                    )
                }
                Text(
                    text = "Active",
                    fontSize = 10.sp,
                    color = Color(0xFF919194)
                )
            }

            // Notification body inside the mock container
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                // Video project mini avatar background
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFFD0BCFF)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = Color(0xFF381E72),
                        modifier = Modifier.size(24.dp)
                    )
                }

                // Core notification headers text
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isRecording) "DVR Running • 10m Buffer" else "DVR Offline • Tap to Start",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        color = Color.White
                    )
                    Text(
                        text = if (isRecording) "Rolling capture buffer is running cleanly..." else "DVR services are standing by beautifully...",
                        fontSize = 12.sp,
                        color = Color(0xFF919194),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Extract actions row panel of notification
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    Pair(10000L, "SAVE 10S"),
                    Pair(30000L, "SAVE 30S"),
                    Pair(60000L, "SAVE 1M"),
                    Pair(300000L, "SAVE 5M")
                ).forEach { opt ->
                    Button(
                        onClick = { onSaveOption(opt.first, opt.second.substringAfter(" ")) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .height(32.dp)
                            .weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF454749),
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            text = opt.second,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Clip
                        )
                    }
                }

                if (isRecording) {
                    Button(
                        onClick = onStop,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFEF4444).copy(alpha = 0.2f),
                            contentColor = Color(0xFFEF4444)
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text(
                            text = "STOP",
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Extract status progress reporter
            AnimatedVisibility(visible = latestSaveStatus != RecordingService.SaveStatus.Idle) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    when (latestSaveStatus) {
                        is RecordingService.SaveStatus.Saving -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = Color(0xFFD0BCFF)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Assembling rolling frame sequence...", fontSize = 11.sp, color = Color(0xFF919194))
                        }
                        is RecordingService.SaveStatus.Success -> {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Saved to vault gallery!", fontSize = 11.sp, color = Color(0xFF10B981))
                        }
                        is RecordingService.SaveStatus.Error -> {
                            Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFEF4444), modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(latestSaveStatus.message, fontSize = 11.sp, color = Color(0xFFEF4444))
                        }
                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
fun ImmersiveCircularTrigger(
    isRecording: Boolean,
    durationMs: Long,
    isNotificationGranted: Boolean,
    onRequestNotificationPermission: () -> Unit,
    onStartDVR: () -> Unit,
    onStopDVR: () -> Unit
) {
    val context = LocalContext.current
    
    // Ambient glowing halo effect when recording
    val infiniteTransition = rememberInfiniteTransition(label = "pulse_halo")
    val haloScale by infiniteTransition.animateFloat(
        initialValue = 1.0f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scale_halo"
    )
    val haloAlpha by infiniteTransition.animateFloat(
        initialValue = 0.05f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha_halo"
    )

    val seconds = (durationMs / 1000) % 60
    val minutes = (durationMs / (1000 * 60)) % 60
    val hours = (durationMs / (1000 * 60 * 60))
    val timeStamp = String.format("%02d:%02d:%02d", hours, minutes, seconds)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(240.dp)
    ) {
        // Glowing aura backdrop visible when recording
        if (isRecording) {
            Box(
                modifier = Modifier
                    .size(180.dp)
                    .scale(haloScale)
                    .clip(CircleShape)
                    .background(Color(0xFFEF4444).copy(alpha = haloAlpha))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(180.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFD0BCFF).copy(alpha = 0.03f))
            )
        }

        // Main action trigger circle
        Box(
            modifier = Modifier
                .size(190.dp)
                .clip(CircleShape)
                .background(Color(0xFF1A1C1E))
                .border(
                    width = 4.dp,
                    color = if (isRecording) Color(0xFFEF4444) else Color(0xFFD0BCFF),
                    shape = CircleShape
                )
                .clickable {
                    if (!isNotificationGranted) {
                        onRequestNotificationPermission()
                        Toast.makeText(context, "Notification access required to preserve background recordings safely.", Toast.LENGTH_LONG).show()
                        return@clickable
                    }
                    if (isRecording) {
                        onStopDVR()
                    } else {
                        onStartDVR()
                    }
                }
                .testTag("action_dvr_trigger"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(16.dp)
            ) {
                // Internal stop icon layout or start record dot
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(if (isRecording) RoundedCornerShape(6.dp) else CircleShape)
                        .background(if (isRecording) Color(0xFFEF4444) else Color(0xFFD0BCFF).copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (!isRecording) {
                        // Small glowing start dot inside
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEF4444))
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = if (isRecording) "STOP DVR" else "START DVR",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color.White,
                    letterSpacing = 1.5.sp
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = if (isRecording) timeStamp else "READY TO CAPTURE",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = if (isRecording) Color(0xFFEF4444) else Color(0xFF919194)
                )
            }
        }
    }
}

@Composable
fun RequirementRow(
    label: String,
    isGranted: Boolean,
    onConfigure: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f)
        ) {
            // Icon status button
            Icon(
                imageVector = if (isGranted) Icons.Default.CheckCircle else Icons.Default.Info,
                contentDescription = null,
                tint = if (isGranted) Color(0xFF10B981) else Color(0xFFEF4444),
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (isGranted) Color.White else Color.White.copy(alpha = 0.8f)
            )
        }

        if (!isGranted) {
            Text(
                text = "Grant",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFD0BCFF),
                modifier = Modifier
                    .clickable { onConfigure() }
                    .border(1.dp, Color(0xFFD0BCFF).copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        } else {
            Text(
                text = "Bypassed",
                fontSize = 10.sp,
                color = Color(0xFF10B981),
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun EmptyGalleryPlaceholder() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2E3032))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.15f),
                modifier = Modifier.size(40.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Captures of Google Meet, web streams, or active feeds will be registered here permanently.",
                fontSize = 11.sp,
                color = Color(0xFF919194),
                textAlign = TextAlign.Center,
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
fun SavedClipItem(
    clip: SavedClip,
    onPlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF2E3032)),
        border = BorderStroke(1.dp, Color(0xFF454749))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = clip.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    color = Color.White,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = clip.formattedDate,
                        fontSize = 11.sp,
                        color = Color(0xFF919194)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = clip.formattedSize,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFD0BCFF)
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // Play button
                IconButton(onClick = onPlay) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Play Video",
                        tint = Color(0xFFD0BCFF)
                    )
                }
                // Share button
                IconButton(onClick = onShare) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = "Share Video",
                        tint = Color(0xFF10B981)
                    )
                }
                // Delete button
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete Video",
                        tint = Color(0xFFEF4444)
                    )
                }
            }
        }
    }
}

private val Int.bufferDurationSecsText: String
    get() {
        val totalSec = this * 30
        val m = totalSec / 60
        val s = totalSec % 60
        return String.format("%02d:%02d", m, s)
    }
