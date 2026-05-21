package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.RecordingService
import com.example.mp4.RollingBufferManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SavedClip(
    val file: File,
    val name: String,
    val formattedDate: String,
    val formattedSize: String
)

class RecordingViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "RecordingViewModel"
    private val context = application.applicationContext

    // Saved Clip list state
    private val _savedClips = MutableStateFlow<List<SavedClip>>(emptyList())
    val savedClips: StateFlow<List<SavedClip>> = _savedClips

    // System Settings checks
    private val _isBatteryOptimizationIgnored = MutableStateFlow(false)
    val isBatteryOptimizationIgnored: StateFlow<Boolean> = _isBatteryOptimizationIgnored

    private val _isOverlayGranted = MutableStateFlow(false)
    val isOverlayGranted: StateFlow<Boolean> = _isOverlayGranted

    // Configuration bindings
    private val _isLowPowerMode = MutableStateFlow(RecordingService.isLowPowerMode)
    val isLowPowerMode: StateFlow<Boolean> = _isLowPowerMode

    private val _isMicAudioEnabled = MutableStateFlow(RecordingService.isMicAudioEnabled)
    val isMicAudioEnabled: StateFlow<Boolean> = _isMicAudioEnabled

    // Derived live recording stats
    val isRecording: StateFlow<Boolean> = RecordingService.isRecordingFlow
    val currentDurationMs: StateFlow<Long> = RecordingService.recordingDurationMsFlow
    val currentBufferChunks: StateFlow<Int> = RecordingService.currentBufferCountFlow
    val latestSaveStatus: StateFlow<RecordingService.SaveStatus> = RecordingService.latestSaveStatusFlow

    init {
        refreshPermissionStates()
        loadSavedClips()
        
        // Auto-refresh lists occasionally to capture newly written or clipped media
        viewModelScope.launch {
            while (true) {
                loadSavedClips()
                refreshPermissionStates()
                delay(5000)
            }
        }
    }

    fun loadSavedClips() {
        viewModelScope.launch(Dispatchers.IO) {
            val dvrManager = RollingBufferManager(context)
            val files = dvrManager.savedClipsDir.listFiles()
                ?.filter { it.name.endsWith(".mp4") && it.length() > 0L }
                ?.sortedByDescending { it.lastModified() }
                ?: emptyList()

            val clips = files.map { file ->
                val dateStr = SimpleDateFormat("MMM d, yyyy HH:mm:ss", Locale.getDefault())
                    .format(Date(file.lastModified()))
                val sizeMB = String.format(Locale.getDefault(), "%.1f MB", file.length() / (1024.0 * 1024.0))
                SavedClip(file, file.name, dateStr, sizeMB)
            }
            _savedClips.value = clips
        }
    }

    fun refreshPermissionStates() {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        _isBatteryOptimizationIgnored.value = pm.isIgnoringBatteryOptimizations(context.packageName)
        _isOverlayGranted.value = Settings.canDrawOverlays(context)
    }

    fun toggleLowPowerMode(enabled: Boolean) {
        _isLowPowerMode.value = enabled
        RecordingService.isLowPowerMode = enabled
    }

    fun toggleMicAudio(enabled: Boolean) {
        _isMicAudioEnabled.value = enabled
        RecordingService.isMicAudioEnabled = enabled
    }

    fun saveImmediateSession(durationMs: Long, description: String) {
        // Enqueues immediate command via explicit Service ACTION
        val command = when (durationMs) {
            10000L -> RecordingService.ACTION_SAVE_10S
            30000L -> RecordingService.ACTION_SAVE_30S
            60000L -> RecordingService.ACTION_SAVE_1M
            300000L -> RecordingService.ACTION_SAVE_5M
            600000L -> RecordingService.ACTION_SAVE_10M
            else -> return
        }
        val intent = Intent(context, RecordingService::class.java).apply {
            action = command
        }
        context.startService(intent)
        
        // Reload clips lists shortly after action is dispatched
        viewModelScope.launch {
            delay(1500)
            loadSavedClips()
        }
    }

    fun stopRecording() {
        val intent = Intent(context, RecordingService::class.java).apply {
            action = RecordingService.ACTION_STOP
        }
        context.startService(intent)
    }

    fun playClip(clip: SavedClip) {
        try {
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, clip.file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "video/mp4")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed launching player intent", e)
        }
    }

    fun shareClip(clip: SavedClip) {
        try {
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, clip.file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(intent, "Share DVR Clip").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        } catch (e: Exception) {
            Log.e(TAG, "Failed launching share dialog", e)
        }
    }

    fun deleteClip(clip: SavedClip) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (clip.file.exists()) {
                    clip.file.delete()
                }
                loadSavedClips()
            } catch (e: Exception) {
                Log.e(TAG, "Failed deleting clip", e)
            }
        }
    }
}
