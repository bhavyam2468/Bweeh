package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.example.mp4.RollingBufferManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

class RecordingService : Service() {
    private val TAG = "RecordingService"

    private lateinit var rollingBufferManager: RollingBufferManager
    private var mediaProjectionManager: MediaProjectionManager? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null

    private var currentRecorder: MediaRecorder? = null
    private var recordingJob: Job? = null
    private var durationJob: Job? = null

    // Layout configuration computed dynamically
    private var recordWidth = 720
    private var recordHeight = 1280
    private var screenDensity = 320
    
    private var recordFrameRate = 30
    private var recordBitRate = 3000000 // 3 Mbps default

    private val mainScope = CoroutineScope(Dispatchers.Main + Job())

    companion object {
        const val NOTIFICATION_ID = 48512
        const val CHANNEL_ID = "screen_dvr_channel"

        // Actions
        const val ACTION_START_RECORDING = "com.example.action.START"
        const val ACTION_STOP = "com.example.action.STOP"
        const val ACTION_SAVE_10S = "com.example.action.SAVE_10S"
        const val ACTION_SAVE_30S = "com.example.action.SAVE_30S"
        const val ACTION_SAVE_1M = "com.example.action.SAVE_1M"
        const val ACTION_SAVE_5M = "com.example.action.SAVE_5M"
        const val ACTION_SAVE_10M = "com.example.action.SAVE_10M"

        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        // Reactive States for Dashboard
        val isRecordingFlow = MutableStateFlow(false)
        val recordingDurationMsFlow = MutableStateFlow<Long>(0L)
        
        // Live feedback of buffer capacity
        val currentBufferCountFlow = MutableStateFlow(0)
        
        // Saved status feedback
        val latestSaveStatusFlow = MutableStateFlow<SaveStatus>(SaveStatus.Idle)

        // Configuration
        var isLowPowerMode = false
        var isMicAudioEnabled = false
    }

    sealed class SaveStatus {
        object Idle : SaveStatus()
        object Saving : SaveStatus()
        data class Success(val fileName: String) : SaveStatus()
        data class Error(val message: String) : SaveStatus()
    }

    override fun onCreate() {
        super.onCreate()
        rollingBufferManager = RollingBufferManager(this)
        mediaProjectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: return START_NOT_STICKY
        Log.d(TAG, "onStartCommand action: $action")

        when (action) {
            ACTION_START_RECORDING -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
                val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                if (resultCode != -1 && resultData != null) {
                    startRecordingService(resultCode, resultData)
                } else {
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                stopRecordingService()
            }
            ACTION_SAVE_10S -> savePastSession(10000L, "10 seconds")
            ACTION_SAVE_30S -> savePastSession(30000L, "30 seconds")
            ACTION_SAVE_1M -> savePastSession(60000L, "1 minute")
            ACTION_SAVE_5M -> savePastSession(300000L, "5 minutes")
            ACTION_SAVE_10M -> savePastSession(600000L, "10 minutes")
        }

        return START_NOT_STICKY
    }

    private fun startRecordingService(resultCode: Int, data: Intent) {
        if (isRecordingFlow.value) return

        // 1. Setup notification for Foregrounds
        val notification = buildRecordingNotification("Initializing Screen DVR...")
        startForegroundServiceCompat(notification)

        // 2. Compute dynamic screen size class 
        val metrics = resources.displayMetrics
        val rawWidth = metrics.widthPixels
        val rawHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        // Default or Low Power constraints
        if (isLowPowerMode) {
            // Half scale or max out at 480p equivalent
            recordWidth = ((rawWidth * 0.5f).toInt() / 2) * 2
            recordHeight = ((rawHeight * 0.5f).toInt() / 2) * 2
            recordFrameRate = 15
            recordBitRate = 1000000 // 1 Mbps
        } else {
            // Fully polished 720p scaled aspect ratio
            val maxDim = 1280
            var w = rawWidth
            var h = rawHeight
            if (w > maxDim || h > maxDim) {
                val ratio = w.toFloat() / h.toFloat()
                if (w > h) {
                    w = maxDim
                    h = (maxDim / ratio).toInt()
                } else {
                    h = maxDim
                    w = (maxDim * ratio).toInt()
                }
            }
            recordWidth = (w / 2) * 2
            recordHeight = (h / 2) * 2
            recordFrameRate = 30
            recordBitRate = 3500000 // 3.5 Mbps
        }

        Log.d(TAG, "Recording configured dimensions: ${recordWidth}x${recordHeight} @ ${recordFrameRate}fps / ${recordBitRate / 1000}kbps")

        // 3. Acquire MediaProjection token
        try {
            mediaProjection = mediaProjectionManager?.getMediaProjection(resultCode, data)
            if (mediaProjection == null) {
                showToast("Failed to acquire Screen projection.")
                stopRecordingService()
                return
            }

            isRecordingFlow.value = true
            latestSaveStatusFlow.value = SaveStatus.Idle
            rollingBufferManager.clearAllChunks()

            // 4. Start rolling buffer chunking loops
            startLoopTimer()

        } catch (e: Exception) {
            Log.e(TAG, "Exception starting projection loop", e)
            showToast("Failed to configure Screen DVR: ${e.message}")
            stopRecordingService()
        }
    }

    private fun startForegroundServiceCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startLoopTimer() {
        // Track overall duration
        val startTime = System.currentTimeMillis()
        recordingDurationMsFlow.value = 0L
        durationJob = mainScope.launch {
            while (isActive) {
                recordingDurationMsFlow.value = System.currentTimeMillis() - startTime
                delay(1000)
            }
        }

        // Rolling recorder tick loop
        recordingJob = mainScope.launch {
            while (isActive) {
                try {
                    swapToNextRecorderChunk()
                } catch (e: Exception) {
                    Log.e(TAG, "Failed swapping recorder chunk", e)
                }
                delay(RollingBufferManager.CHUNK_DURATION_MS)
            }
        }
    }

    @Synchronized
    private fun swapToNextRecorderChunk() {
        val timestamp = System.currentTimeMillis()
        val chunkFile = rollingBufferManager.createNewChunkFile(timestamp)

        val newRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

        newRecorder.apply {
            if (isMicAudioEnabled) {
                setAudioSource(MediaRecorder.AudioSource.MIC)
            }
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(chunkFile.absolutePath)
            setVideoSize(recordWidth, recordHeight)
            setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            if (isMicAudioEnabled) {
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(128000)
            }
            setVideoFrameRate(recordFrameRate)
            setVideoEncodingBitRate(recordBitRate)
            prepare()
        }

        newRecorder.start()

        val oldRecorder = currentRecorder
        currentRecorder = newRecorder

        val projection = mediaProjection
        if (projection != null) {
            if (virtualDisplay == null) {
                virtualDisplay = projection.createVirtualDisplay(
                    "ScreenDVRProjection",
                    recordWidth, recordHeight, screenDensity,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    newRecorder.surface,
                    null, null
                )
                Log.d(TAG, "Created dynamic VirtualDisplay.")
            } else {
                virtualDisplay?.surface = newRecorder.surface
                Log.d(TAG, "Set alternative surface on existing VirtualDisplay.")
            }
        }

        // Asynchronously stop previous recorder to keep surface loop 100% fluent
        if (oldRecorder != null) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    oldRecorder.stop()
                    oldRecorder.release()
                    Log.d(TAG, "Successfully stopped and released previous chunk.")
                } catch (e: Exception) {
                    Log.w(TAG, "Warning: Non-fatal error stopping previous chunk recorder", e)
                }
            }
        }

        currentBufferCountFlow.value = rollingBufferManager.getActiveChunksCount()
        updateNotification("Active Buffer Size: ${currentBufferCountFlow.value * 30}s / 10m")
    }

    private fun savePastSession(durationMs: Long, description: String) {
        latestSaveStatusFlow.value = SaveStatus.Saving
        showToast("DVR: Saving past $description...")

        CoroutineScope(Dispatchers.IO).launch {
            val savedFile = rollingBufferManager.saveLastDuration(durationMs)
            mainScope.launch {
                if (savedFile != null && savedFile.exists()) {
                    latestSaveStatusFlow.value = SaveStatus.Success(savedFile.name)
                    showToast("DVR Saved successfully: ${savedFile.name}")
                } else {
                    latestSaveStatusFlow.value = SaveStatus.Error("Failed to save recording buffer.")
                    showToast("DVR Save failed: No historical buffer records.")
                }
            }
        }
    }

    private fun stopRecordingService() {
        Log.d(TAG, "Stopping screen recording DVR service.")
        recordingJob?.cancel()
        recordingJob = null
        durationJob?.cancel()
        durationJob = null

        isRecordingFlow.value = false
        recordingDurationMsFlow.value = 0L

        CoroutineScope(Dispatchers.IO).launch {
            currentRecorder?.let {
                try {
                    it.stop()
                    it.release()
                } catch (e: Exception) {
                    Log.w(TAG, "Error cleaning recorder", e)
                }
            }
            currentRecorder = null

            virtualDisplay?.release()
            virtualDisplay = null

            mediaProjection?.stop()
            mediaProjection = null

            rollingBufferManager.clearAllChunks()
        }

        stopForeground(true)
        stopSelf()
    }

    private fun showToast(text: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildRecordingNotification(contentText))
    }

    private fun buildRecordingNotification(contentText: String): Notification {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val mainPendingIntent = PendingIntent.getActivity(
            this, 0, mainIntent, PendingIntent.FLAG_IMMUTABLE
        )

        // Actions mapping
        val stopPendingIntent = createActionPendingIntent(ACTION_STOP, 101)
        val save30sPendingIntent = createActionPendingIntent(ACTION_SAVE_30S, 102)
        val save1mPendingIntent = createActionPendingIntent(ACTION_SAVE_1M, 103)
        val save5mPendingIntent = createActionPendingIntent(ACTION_SAVE_5M, 104)
        val save10mPendingIntent = createActionPendingIntent(ACTION_SAVE_10M, 105)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.presence_video_online) // temporary icon fallback while custom generates
            .setContentTitle("Screen DVR Running")
            .setContentText(contentText)
            .setOnlyAlertOnce(true)
            .setContentIntent(mainPendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .addAction(android.R.drawable.ic_menu_save, "Save 30s", save30sPendingIntent)
            .addAction(android.R.drawable.ic_menu_save, "Save 1m", save1mPendingIntent)
            .addAction(android.R.drawable.ic_menu_save, "Save 5m", save5mPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPendingIntent)
            .build()
    }

    private fun createActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, RecordingService::class.java).apply { this.action = action }
        return PendingIntent.getService(this, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Screen DVR Monitor Channel",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Shows rolling DVR state and moment extraction controls."
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopRecordingService()
        super.onDestroy()
    }
}
