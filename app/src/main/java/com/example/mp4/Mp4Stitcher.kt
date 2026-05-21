package com.example.mp4

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

object Mp4Stitcher {
    private const val TAG = "Mp4Stitcher"

    /**
     * Concatenates multiple MP4 files into a single MP4 file.
     * Keeps video and optional audio synchronized by shifting timestamps.
     */
    fun concatenateFiles(sourceFiles: List<File>, outputFile: File): Boolean {
        if (sourceFiles.isEmpty()) return false
        if (sourceFiles.size == 1) {
            try {
                sourceFiles.first().copyTo(outputFile, overwrite = true)
                return true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to copy single file", e)
                return false
            }
        }

        var muxer: MediaMuxer? = null
        val extractors = ArrayList<MediaExtractor>()
        
        try {
            // First pass: inspect the first file to determine track layouts and create muxer
            val firstFile = sourceFiles.first()
            val masterExtractor = MediaExtractor().apply { setDataSource(firstFile.absolutePath) }
            
            var videoTrackIndexInMuxer = -1
            var audioTrackIndexInMuxer = -1
            var videoSourceFormat: MediaFormat? = null
            var audioSourceFormat: MediaFormat? = null
            
            var sourceVideoTrackIndex = -1
            var sourceAudioTrackIndex = -1

            val trackCount = masterExtractor.trackCount
            for (i in 0 until trackCount) {
                val format = masterExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("video/")) {
                    sourceVideoTrackIndex = i
                    videoSourceFormat = format
                } else if (mime.startsWith("audio/")) {
                    sourceAudioTrackIndex = i
                    audioSourceFormat = format
                }
            }

            masterExtractor.release()

            if (videoSourceFormat == null) {
                Log.e(TAG, "No video track found in source files.")
                return false
            }

            // Set up Muxer
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrackIndexInMuxer = muxer.addTrack(videoSourceFormat)
            if (audioSourceFormat != null) {
                audioTrackIndexInMuxer = muxer.addTrack(audioSourceFormat)
            }

            muxer.start()

            // State variables for stitched streams
            var lastVideoPtsUs = 0L
            var lastAudioPtsUs = 0L
            var currentVideoOffsetUs = 0L
            var currentAudioOffsetUs = 0L

            val buffer = ByteBuffer.allocate(2 * 1024 * 1024) // 2MB buffer for video frames
            val bufferInfo = MediaCodec.BufferInfo()

            for ((fileIndex, file) in sourceFiles.withIndex()) {
                if (!file.exists() || file.length() == 0L) {
                    Log.w(TAG, "Skipping empty or missing file: ${file.name}")
                    continue
                }

                val extractor = MediaExtractor().apply { setDataSource(file.absolutePath) }
                extractors.add(extractor)

                var fileVideoTrackIdx = -1
                var fileAudioTrackIdx = -1
                
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("video/")) fileVideoTrackIdx = i
                    else if (mime.startsWith("audio/")) fileAudioTrackIdx = i
                }

                if (fileVideoTrackIdx == -1) {
                    Log.w(TAG, "File ${file.name} lacks video track, skipping.")
                    extractor.release()
                    extractors.remove(extractor)
                    continue
                }

                // Process tracks
                var maxVideoPtsInFile = 0L
                var maxAudioPtsInFile = 0L

                // Video reading loop for current file
                extractor.selectTrack(fileVideoTrackIdx)
                while (true) {
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    
                    val trackIdxInFile = extractor.sampleTrackIndex
                    if (trackIdxInFile == fileVideoTrackIdx) {
                        bufferInfo.size = sampleSize
                        bufferInfo.offset = 0
                        bufferInfo.flags = extractor.sampleFlags
                        
                        val filePts = extractor.sampleTime
                        val dynamicPts = filePts + currentVideoOffsetUs
                        bufferInfo.presentationTimeUs = dynamicPts
                        
                        if (filePts > maxVideoPtsInFile) {
                            maxVideoPtsInFile = filePts
                        }
                        if (dynamicPts > lastVideoPtsUs) {
                            lastVideoPtsUs = dynamicPts
                        }

                        muxer.writeSampleData(videoTrackIndexInMuxer, buffer, bufferInfo)
                    }
                    extractor.advance()
                }
                extractor.unselectTrack(fileVideoTrackIdx)

                // Optional Audio reading loop for current file
                if (audioTrackIndexInMuxer != -1 && fileAudioTrackIdx != -1) {
                    extractor.selectTrack(fileAudioTrackIdx)
                    while (true) {
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break
                        
                        val trackIdxInFile = extractor.sampleTrackIndex
                        if (trackIdxInFile == fileAudioTrackIdx) {
                            bufferInfo.size = sampleSize
                            bufferInfo.offset = 0
                            bufferInfo.flags = extractor.sampleFlags
                            
                            val filePts = extractor.sampleTime
                            val dynamicPts = filePts + currentAudioOffsetUs
                            bufferInfo.presentationTimeUs = dynamicPts
                            
                            if (filePts > maxAudioPtsInFile) {
                                maxAudioPtsInFile = filePts
                            }
                            if (dynamicPts > lastAudioPtsUs) {
                                lastAudioPtsUs = dynamicPts
                            }

                            muxer.writeSampleData(audioTrackIndexInMuxer, buffer, bufferInfo)
                        }
                        extractor.advance()
                    }
                    extractor.unselectTrack(fileAudioTrackIdx)
                }

                // Increment offsets for the next file
                // Use the max of video and audio so both timelines align perfectly in next file
                val fileMaxPts = maxOf(maxVideoPtsInFile, maxAudioPtsInFile)
                val safetyBufferUs = 33000L // 33ms buffer
                currentVideoOffsetUs += fileMaxPts + safetyBufferUs
                currentAudioOffsetUs += fileMaxPts + safetyBufferUs
            }

            Log.d(TAG, "Completed stitching ${sourceFiles.size} files into ${outputFile.name}")
            return true
        } catch (e: Exception) {
            Log.e(TAG, "Error matching/stitching MP4 files", e)
            return false
        } finally {
            for (extractor in extractors) {
                try { extractor.release() } catch (e: Exception) {}
            }
            try {
                muxer?.stop()
                muxer?.release()
            } catch (e: Exception) {
                Log.e(TAG, "Muxer termination failed", e)
            }
        }
    }
}
