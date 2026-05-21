package com.example.mp4

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class RollingBufferManager(private val context: Context) {
    private val TAG = "RollingBufferManager"

    // Directory for active temporary chunks
    val chunksDir: File = File(context.cacheDir, "recording_chunks").apply {
        if (!exists()) mkdirs()
    }

    // Directory for permanently saved recordings
    val savedClipsDir: File = File(context.filesDir, "saved_clips").apply {
        if (!exists()) mkdirs()
    }

    companion object {
        const val CHUNK_DURATION_MS = 30000L // 30 seconds per chunk
        const val MAX_HISTORY_MS = 600000L // 10 minutes max buffer
        const val MAX_CHUNKS = (MAX_HISTORY_MS / CHUNK_DURATION_MS).toInt() // 20 chunks
    }

    // List of active chunks: pair of chunk file and start timestamp
    private val activeChunks = ArrayList<Chunk>()

    data class Chunk(val file: File, val startTimeMs: Long)

    @Synchronized
    fun clearAllChunks() {
        Log.d(TAG, "Clearing all buffer chunks")
        // Delete all chunk files
        chunksDir.listFiles()?.forEach { file ->
            try { file.delete() } catch (e: Exception) {}
        }
        activeChunks.clear()
    }

    @Synchronized
    fun getActiveChunksCount(): Int = activeChunks.size

    @Synchronized
    fun createNewChunkFile(timestamp: Long): File {
        pruneOldChunks()
        val file = File(chunksDir, "chunk_$timestamp.mp4")
        activeChunks.add(Chunk(file, timestamp))
        Log.d(TAG, "Created chunk file: ${file.name}. Total active: ${activeChunks.size}")
        return file
    }

    @Synchronized
    private fun pruneOldChunks() {
        if (activeChunks.size >= MAX_CHUNKS) {
            val countToRemove = activeChunks.size - MAX_CHUNKS + 1
            for (i in 0 until countToRemove) {
                if (activeChunks.isNotEmpty()) {
                    val oldest = activeChunks.removeAt(0)
                    if (oldest.file.exists()) {
                        try {
                            val deleted = oldest.file.delete()
                            Log.d(TAG, "Pruned oldest chunk: ${oldest.file.name}, success: $deleted")
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to delete old chunk file", e)
                        }
                    }
                }
            }
        }
    }

    /**
     * Reconstructs and saves the last X seconds/minutes into a permanent clip.
     * @param durationMs The backward duration to save in milliseconds.
     * @return File containing the saved and stitched video, or null.
     */
    @Synchronized
    fun saveLastDuration(durationMs: Long): File? {
        val now = System.currentTimeMillis()
        if (activeChunks.isEmpty()) {
            Log.e(TAG, "No recording chunks available to save.")
            return null
        }

        // Determine critical chunks to merge
        // We want chunks that contain data within [now - durationMs, now]
        val targetStartTime = now - durationMs
        val matchingChunks = activeChunks.filter { chunk ->
            // Chunk is relevant if its start is after targetStartTime, 
            // or if it ends after targetStartTime. 
            // In our simple rule, chunk ends roughly around targetStartTime + CHUNK_DURATION_MS
            chunk.startTimeMs + CHUNK_DURATION_MS >= targetStartTime
        }

        if (matchingChunks.isEmpty()) {
            Log.w(TAG, "No matching chunks in the requested time frame.")
            return null
        }

        Log.d(TAG, "Stitching ${matchingChunks.size} chunks for duration ${durationMs / 1000}s")

        // Prepare permanent file
        val outputFileName = "moment_${System.currentTimeMillis()}.mp4"
        val permanentFile = File(savedClipsDir, outputFileName)

        val filesToStitch = matchingChunks.map { it.file }
        val success = Mp4Stitcher.concatenateFiles(filesToStitch, permanentFile)

        if (success && permanentFile.exists() && permanentFile.length() > 0L) {
            Log.d(TAG, "Successfully saved stitched video: ${permanentFile.absolutePath}, size: ${permanentFile.length()}")
            // Register file with MediaStore so it is indexed in the gallery immediately
            registerWithMediaStore(permanentFile)
            return permanentFile
        } else {
            Log.e(TAG, "Concatenation failed for requested duration.")
            if (permanentFile.exists()) permanentFile.delete()
            return null
        }
    }

    /**
     * Registers a saved MP4 file with MediaStore so it appears instantly in the system Gallery.
     */
    private fun registerWithMediaStore(file: File) {
        try {
            val contentValues = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.DATE_ADDED, System.currentTimeMillis() / 1000)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ScreenDVR")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }

            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }

            val resolver = context.contentResolver
            val uri: Uri? = resolver.insert(collection, contentValues)

            if (uri != null) {
                resolver.openOutputStream(uri)?.use { outputStream ->
                    FileInputStream(file).use { inputStream ->
                        inputStream.copyTo(outputStream)
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentValues.clear()
                    contentValues.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, contentValues, null, null)
                }
                Log.d(TAG, "Successfully registered stitched video in MediaStore: $uri")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed registering stitched video with MediaStore", e)
        }
    }
}
