package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

object VideoProcessor {
    private const val TAG = "VideoProcessor"
    private const val TIMEOUT_US = 15000L

    class ProgressListener(val onProgress: (Float) -> Unit)

    /**
     * Reverses a video file:
     * 1. Extracts video frames at discrete timestamps to temp JPEG cache files.
     * 2. Encodes cached JPEG frames in reverse order into a new Mp4 video.
     * 3. Optionally extracts and reverses the audio, merging them.
     */
    suspend fun reverseVideo(
        context: Context,
        inputUri: Uri,
        outputMp4File: File,
        progressListener: ProgressListener? = null
    ) = withContext(Dispatchers.IO) {
        val cacheDir = File(context.cacheDir, "video_reverse_cache").apply { mkdirs() }
        cacheDir.deleteRecursively()
        cacheDir.mkdirs()

        Log.d(TAG, "Starting video reversal for Uri=$inputUri")

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, inputUri)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load video dataSource", e)
            throw e
        }

        val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
        val durationMs = durationStr?.toLong() ?: 5000L
        
        val widthStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val heightStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        
        // Target 720p or original bounds (clamped to fit performance)
        var targetWidth = widthStr?.toInt() ?: 1280
        var targetHeight = heightStr?.toInt() ?: 720

        // Ensure even dimensions (required by encoders)
        if (targetWidth % 2 != 0) targetWidth++
        if (targetHeight % 2 != 0) targetHeight++

        // Limit dimension for faster encoding and safety
        if (targetWidth > 1280 || targetHeight > 1280) {
            val ratio = targetWidth.toFloat() / targetHeight.toFloat()
            if (targetWidth > targetHeight) {
                targetWidth = 1280
                targetHeight = (1280 / ratio).toInt()
            } else {
                targetHeight = 1280
                targetWidth = (1280 * ratio).toInt()
            }
            if (targetWidth % 2 != 0) targetWidth++
            if (targetHeight % 2 != 0) targetHeight++
        }

        Log.d(TAG, "Video specs: source duration=$durationMs ms, targetResolution=${targetWidth}x${targetHeight}")

        // 1. EXTRACT FRAMES
        // Extraction interval. E.g., 20 FPS => every 50ms
        val frameIntervalMs = 50L
        val totalFrames = (durationMs / frameIntervalMs).toInt().coerceAtLeast(3)
        val frameCacheFiles = java.util.Collections.synchronizedList(ArrayList<File>())

        // Calculate available processors for controlled and optimal concurrency
        val concurrency = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val processedFrames = java.util.concurrent.atomic.AtomicInteger(0)

        // Release the initial retriever to free up resources early
        retriever.release()

        // Extract frames concurrently using a pool of MediaMetadataRetrievers
        coroutineScope {
            val jobs = (0 until concurrency).map { workerId ->
                async(Dispatchers.IO) {
                    val workerRetriever = MediaMetadataRetriever()
                    try {
                        workerRetriever.setDataSource(context, inputUri)
                        for (i in 0 until totalFrames) {
                            if (i % concurrency == workerId) {
                                val timeMs = i * frameIntervalMs
                                val timeUs = timeMs * 1000L
                                
                                val bitmap = if (android.os.Build.VERSION.SDK_INT >= 27) {
                                    workerRetriever.getScaledFrameAtTime(
                                        timeUs,
                                        MediaMetadataRetriever.OPTION_CLOSEST,
                                        targetWidth,
                                        targetHeight
                                    ) ?: workerRetriever.getScaledFrameAtTime(
                                        timeUs,
                                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                        targetWidth,
                                        targetHeight
                                    ) ?: workerRetriever.getFrameAtTime(timeUs)
                                } else {
                                    workerRetriever.getFrameAtTime(
                                        timeUs,
                                        MediaMetadataRetriever.OPTION_CLOSEST
                                    ) ?: workerRetriever.getFrameAtTime(timeUs)
                                }

                                if (bitmap != null) {
                                    val cacheFile = File(cacheDir, "frame_${String.format("%05d", i)}.jpg")
                                    java.io.BufferedOutputStream(FileOutputStream(cacheFile)).use { out ->
                                        bitmap.compress(Bitmap.CompressFormat.JPEG, 70, out) // quality 70 is faster and perfectly suitable for caching
                                    }
                                    frameCacheFiles.add(cacheFile)
                                    bitmap.recycle()
                                }

                                val doneCount = processedFrames.incrementAndGet()
                                val progress = (doneCount.toFloat() / totalFrames.toFloat()) * 0.4f
                                progressListener?.onProgress(progress)
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Parallel frame extractor worker $workerId encountered an exception", e)
                    } finally {
                        try {
                            workerRetriever.release()
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed releasing worker retriever $workerId", e)
                        }
                    }
                }
            }
            jobs.forEach { it.await() }
        }

        val extractedCount = frameCacheFiles.size
        Log.d(TAG, "Extracted $extractedCount frames out of $totalFrames theoretical frames")
        if (extractedCount == 0) {
            throw IllegalStateException("Failed to extract any frames from the source video.")
        }

        // 2. REVERSE AUDIO
        // Try reversing video's audio using our AudioProcessor
        val tempAudioWav = File(context.cacheDir, "temp_reversed_audio.wav")
        var hasAudio = false
        var audioMeta: AudioMetadata? = null

        try {
            audioMeta = AudioProcessor.reverseAudio(context, inputUri, tempAudioWav, null)
            hasAudio = true
            Log.d(TAG, "Audio successfully decoded and reversed in sync: duration=${audioMeta.durationMs}ms")
        } catch (e: Exception) {
            Log.w(TAG, "No audiotrack or audio reversal failed, encoding video-only", e)
        }

        val tempAudioM4a = File(context.cacheDir, "temp_reversed_audio.m4a")
        if (hasAudio && audioMeta != null) {
            try {
                AudioProcessor.encodeWavToM4a(tempAudioWav, tempAudioM4a, audioMeta, null)
            } catch (e: Exception) {
                Log.e(TAG, "Failed encoding reversed WAV to M4A", e)
                hasAudio = false
            }
        }

        // 3. ENCODE REVERSED VIDEO
        // Output frame rates
        val fps = 20
        val videoMime = MediaFormat.MIMETYPE_VIDEO_AVC // H.264
        val videoFormat = MediaFormat.createVideoFormat(videoMime, targetWidth, targetHeight).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 2500000) // 2.5 Mbps
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1) // I-frame every 1s
        }

        val encoder = MediaCodec.createEncoderByType(videoMime)
        encoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val inputSurface = encoder.createInputSurface()
        encoder.start()

        val tempVideoOutput = File(context.cacheDir, "temp_reversed_video.mp4")
        if (tempVideoOutput.exists()) tempVideoOutput.delete()

        val muxer = MediaMuxer(tempVideoOutput.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var videoTrackIndex = -1
        var muxerStarted = false

        val bufferInfo = MediaCodec.BufferInfo()
        var isEncoderDone = false

        // Sort by filename (ensuring index order is strictly correct) then reverse
        val reversedFrameFiles = frameCacheFiles.sortedBy { it.name }.reversed()
        var frameIndexToSend = 0
        var endOfStreamSignaled = false

        try {
            while (!isEncoderDone) {
                if (frameIndexToSend < reversedFrameFiles.size) {
                    val frameFile = reversedFrameFiles[frameIndexToSend]
                    val bitmap = BitmapFactory.decodeFile(frameFile.absolutePath)

                    if (bitmap != null) {
                        try {
                            val canvas = inputSurface.lockCanvas(null)
                            val srcRect = Rect(0, 0, bitmap.width, bitmap.height)
                            val destRect = Rect(0, 0, targetWidth, targetHeight)
                            canvas.drawBitmap(bitmap, srcRect, destRect, null)
                            inputSurface.unlockCanvasAndPost(canvas)

                            // Set timestamp explicitly
                            val ptsUs = (frameIndexToSend * 1000000L) / fps
                            val params = Bundle().apply {
                                putLong("presentation-timestamp", ptsUs)
                            }
                            encoder.setParameters(params)
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed drawing frame $frameIndexToSend to input surface", e)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    frameIndexToSend++

                    val progressEnc = 0.40f + ((frameIndexToSend.toFloat() / reversedFrameFiles.size) * 0.50f)
                    progressListener?.onProgress(progressEnc)
                } else if (!endOfStreamSignaled) {
                    // All frames sent, signal End-of-Stream once
                    try {
                        encoder.signalEndOfInputStream()
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to signal end of input stream", e)
                    }
                    endOfStreamSignaled = true
                }

                // Dequeue encoded packets
                val outputBufferIndex = encoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                if (outputBufferIndex >= 0) {
                    val encodedData = encoder.getOutputBuffer(outputBufferIndex) ?: continue

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        bufferInfo.size = 0
                    }

                    if (bufferInfo.size > 0) {
                        if (muxerStarted) {
                            encodedData.position(bufferInfo.offset)
                            encodedData.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(videoTrackIndex, encodedData, bufferInfo)
                        } else {
                            Log.w(TAG, "Muxer not started yet, dropping frame of size ${bufferInfo.size}")
                        }
                    }

                    encoder.releaseOutputBuffer(outputBufferIndex, false)

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        isEncoderDone = true
                    }
                } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val newFormat = encoder.outputFormat
                    videoTrackIndex = muxer.addTrack(newFormat)
                    muxer.start()
                    muxerStarted = true
                    Log.d(TAG, "Muxer started with video track index $videoTrackIndex")
                }
            }
        } finally {
            encoder.stop()
            encoder.release()
            inputSurface.release()
            try {
                if (muxerStarted) {
                    muxer.stop()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Muxer exception", e)
            }
            muxer.release()
        }

        // 4. FINAL MERGING & MULTIPLEXING
        // Combine the reversed video and reversed AAC audio tracks into outputMp4File
        if (outputMp4File.exists()) outputMp4File.delete()
        
        if (hasAudio && tempAudioM4a.exists()) {
            Log.d(TAG, "Merging reversed video and audio into final output container")
            val finalMuxer = MediaMuxer(outputMp4File.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            
            // Extract from video-only file
            val videoExtractor = MediaExtractor()
            videoExtractor.setDataSource(tempVideoOutput.absolutePath)
            videoExtractor.selectTrack(0)
            val videoFormatToMux = videoExtractor.getTrackFormat(0)
            val vTrack = finalMuxer.addTrack(videoFormatToMux)

            // Extract from reversed audio file
            val audioExtractor = MediaExtractor()
            audioExtractor.setDataSource(tempAudioM4a.absolutePath)
            audioExtractor.selectTrack(0)
            val audioFormatToMux = audioExtractor.getTrackFormat(0)
            val aTrack = finalMuxer.addTrack(audioFormatToMux)

            finalMuxer.start()

            // Transcribe tracks
            val videoBuf = ByteBuffer.allocate(512 * 1024)
            val audioBuf = ByteBuffer.allocate(256 * 1024)
            val info = MediaCodec.BufferInfo()

            // Video pass
            var videoDone = false
            while (!videoDone) {
                info.offset = 0
                val sampleSize = videoExtractor.readSampleData(videoBuf, 0)
                if (sampleSize < 0) {
                    videoDone = true
                } else {
                    info.size = sampleSize
                    info.presentationTimeUs = videoExtractor.sampleTime
                    info.flags = videoExtractor.sampleFlags
                    finalMuxer.writeSampleData(vTrack, videoBuf, info)
                    videoExtractor.advance()
                }
            }

            // Audio pass
            var audioDone = false
            while (!audioDone) {
                info.offset = 0
                val sampleSize = audioExtractor.readSampleData(audioBuf, 0)
                if (sampleSize < 0) {
                    audioDone = true
                } else {
                    info.size = sampleSize
                    info.presentationTimeUs = audioExtractor.sampleTime
                    info.flags = audioExtractor.sampleFlags
                    finalMuxer.writeSampleData(aTrack, audioBuf, info)
                    audioExtractor.advance()
                }
            }

            videoExtractor.release()
            audioExtractor.release()
            finalMuxer.stop()
            finalMuxer.release()

            // Cleanup
            tempVideoOutput.delete()
            tempAudioWav.delete()
            tempAudioM4a.delete()
        } else {
            // No audio or audio failed, rename temp video directly to output video
            tempVideoOutput.renameTo(outputMp4File)
            Log.d(TAG, "Audio omitted or failed. Created video-only output.")
        }

        // Cleanup cached JPEGs
        cacheDir.deleteRecursively()

        progressListener?.onProgress(1.0f)
        Log.d(TAG, "Reversed video saved successfully to ${outputMp4File.absolutePath}")
    }
}
