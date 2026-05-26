package com.example.media

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioProcessor {
    private const val TAG = "AudioProcessor"
    private const val TIMEOUT_US = 10000L

    class ProgressListener(val onProgress: (Float) -> Unit)

    /**
     * Decodes an input audio URI into standard 16-bit PCM WAV,
     * reverses the PCM data frames, and writes the output WAV file.
     */
    suspend fun reverseAudio(
        context: Context,
        inputUri: Uri,
        outputWavFile: File,
        progressListener: ProgressListener? = null
    ): AudioMetadata = withContext(Dispatchers.IO) {
        val cacheDir = context.cacheDir
        val tempRawPcmFile = File(cacheDir, "temp_decoded_audio.raw")
        if (tempRawPcmFile.exists()) tempRawPcmFile.delete()

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, inputUri, null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set data source", e)
            throw e
        }

        var audioTrackIndex = -1
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrackIndex = i
                break
            }
        }

        if (audioTrackIndex == -1) {
            extractor.release()
            throw IllegalArgumentException("No audio track found in file")
        }

        extractor.selectTrack(audioTrackIndex)
        val inputFormat = extractor.getTrackFormat(audioTrackIndex)
        val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: ""
        
        val sampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        } else {
            44100
        }
        val channelCount = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        } else {
            2
        }

        Log.d(TAG, "Decoding audio mime=$mime, sampleRate=$sampleRate, channels=$channelCount")

        val decoder = MediaCodec.createDecoderByType(mime)
        decoder.configure(inputFormat, null, null, 0)
        decoder.start()

        val pcmOutputStream = java.io.BufferedOutputStream(FileOutputStream(tempRawPcmFile))
        val bufferInfo = MediaCodec.BufferInfo()
        var isExtractorDone = false
        var isDecoderDone = false

        // Approximate duration for progress calculations
        val totalDurationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
            inputFormat.getLong(MediaFormat.KEY_DURATION)
        } else {
            10000000L // 10s fallback
        }

        var decodedBytesCount = 0L

        try {
            while (!isDecoderDone) {
                if (!isExtractorDone) {
                    val inputBufferIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputBufferIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputBufferIndex) ?: continue
                        val sampleSize = extractor.readSampleData(inputBuffer, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(
                                inputBufferIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            isExtractorDone = true
                        } else {
                            val presentationTimeUs = extractor.sampleTime
                            decoder.queueInputBuffer(
                                inputBufferIndex,
                                0,
                                sampleSize,
                                presentationTimeUs,
                                0
                            )
                            extractor.advance()

                            val progress = (presentationTimeUs.toFloat() / totalDurationUs.toFloat()).coerceIn(0f, 0.9f)
                            progressListener?.onProgress(progress * 0.5f) // Decoding is first 50%
                        }
                    }
                }

                val outputBufferIndex = decoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                if (outputBufferIndex >= 0) {
                    val outputBuffer = decoder.getOutputBuffer(outputBufferIndex) ?: continue
                    val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                    if (!isConfig && bufferInfo.size > 0) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)

                        val chunk = ByteArray(bufferInfo.size)
                        outputBuffer.get(chunk)
                        pcmOutputStream.write(chunk)
                        decodedBytesCount += bufferInfo.size
                    }

                    decoder.releaseOutputBuffer(outputBufferIndex, false)

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        isDecoderDone = true
                    }
                }
            }
        } finally {
            pcmOutputStream.flush()
            pcmOutputStream.close()
            decoder.stop()
            decoder.release()
            extractor.release()
        }

        // Processing the reversing portion (second 50% of work)
        progressListener?.onProgress(0.5f)

        // Reverse the Raw PCM data
        val bytesPerFrame = channelCount * 2 // 16-bit audio has 2 bytes per sample per channel
        val revertedRawFile = File(cacheDir, "reversed_decoded_audio.raw")
        if (revertedRawFile.exists()) revertedRawFile.delete()

        if (decodedBytesCount > 0) {
            val rawAccess = RandomAccessFile(tempRawPcmFile, "r")
            val outputAccess = RandomAccessFile(revertedRawFile, "rw")

            val bufferSize = 4096 * bytesPerFrame // Process in chunks of frames
            val readBuffer = ByteArray(bufferSize)

            var remainingFrames = decodedBytesCount / bytesPerFrame
            val totalFrames = remainingFrames

            while (remainingFrames > 0) {
                val framesToRead = if (remainingFrames < 4096) remainingFrames.toInt() else 4096
                val bytesToRead = framesToRead * bytesPerFrame
                val pos = (remainingFrames - framesToRead) * bytesPerFrame
                rawAccess.seek(pos)
                rawAccess.readFully(readBuffer, 0, bytesToRead)

                // Reverse the frames inside the chunk
                // Each frame has size 'bytesPerFrame'
                val chunkReversed = ByteArray(bytesToRead)
                for (f in 0 until framesToRead) {
                    val srcFrameIndex = (framesToRead - 1 - f) * bytesPerFrame
                    val destFrameIndex = f * bytesPerFrame
                    System.arraycopy(readBuffer, srcFrameIndex, chunkReversed, destFrameIndex, bytesPerFrame)
                }

                outputAccess.write(chunkReversed)
                remainingFrames -= framesToRead

                val revProgress = 0.5f + (0.4f * (1f - (remainingFrames.toFloat() / totalFrames.toFloat())))
                progressListener?.onProgress(revProgress)
            }

            rawAccess.close()
            outputAccess.close()
        } else {
            throw IllegalStateException("Decoded PCM data size is 0 bytes")
        }

        // Construct standard WAVE file header (44 bytes)
        val wavHeader = createWavHeader(revertedRawFile.length(), sampleRate, channelCount)
        
        // Write WAVE header + PCM Audio
        FileOutputStream(outputWavFile).use { fos ->
            fos.write(wavHeader)
            FileInputStream(revertedRawFile).use { fis ->
                val buffer = ByteArray(8192)
                var read = fis.read(buffer)
                while (read != -1) {
                    fos.write(buffer, 0, read)
                    read = fis.read(buffer)
                }
            }
        }

        // Cleanup temporary raw files
        tempRawPcmFile.delete()
        revertedRawFile.delete()

        progressListener?.onProgress(1.0f)

        Log.d(TAG, "Audio reversed saved successfully to ${outputWavFile.absolutePath}")
        return@withContext AudioMetadata(
            sampleRate = sampleRate,
            channelCount = channelCount,
            durationMs = totalDurationUs / 1000,
            originalSize = decodedBytesCount
        )
    }

    /**
     * Encodes a WAV file to high-quality compressed AAC (M4A) format using MediaCodec & MediaMuxer.
     */
    suspend fun encodeWavToM4a(
        inputWavFile: File,
        outputM4aFile: File,
        meta: AudioMetadata,
        progressListener: ProgressListener? = null
    ) = withContext(Dispatchers.IO) {
        if (!inputWavFile.exists()) throw IllegalArgumentException("Input WAV file does not exist")
        if (outputM4aFile.exists()) outputM4aFile.delete()

        Log.d(TAG, "Encoding WAV to M4A: sampleRate=${meta.sampleRate}, channels=${meta.channelCount}")

        val mediaFormat = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            meta.sampleRate,
            meta.channelCount
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192000) // 192 kbps high-fidelity AAC
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * 102)
        }

        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        encoder.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()

        val muxer = MediaMuxer(outputM4aFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var audioTrackIndex = -1
        var muxerStarted = false

        val wavInputStream = java.io.BufferedInputStream(FileInputStream(inputWavFile))
        // Skip WAV Header (44 bytes)
        wavInputStream.skip(44)

        val bufferInfo = MediaCodec.BufferInfo()
        var isInputStreamDone = false
        var isEncoderDone = false

        val rawDataLength = inputWavFile.length() - 44
        var totalBytesRead = 0L

        val chunk = ByteArray(8192)
        val inputBuffers = encoder.inputBuffers
        val outputBuffers = encoder.outputBuffers

        try {
            while (!isEncoderDone) {
                if (!isInputStreamDone) {
                    val inputBufferIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputBufferIndex >= 0) {
                        val inputBuffer = encoder.getInputBuffer(inputBufferIndex) ?: continue
                        inputBuffer.clear()

                        val bytesToRead = inputBuffer.remaining().coerceAtMost(chunk.size)
                        val read = wavInputStream.read(chunk, 0, bytesToRead)

                        if (read < 0) {
                            encoder.queueInputBuffer(
                                inputBufferIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            isInputStreamDone = true
                        } else {
                            inputBuffer.put(chunk, 0, read)
                            totalBytesRead += read

                            // Calculate PTS based on sample format
                            // Total frames = bytesRead / (channels * 2)
                            val byteRate = meta.sampleRate * meta.channelCount * 2
                            val ptsUs = (totalBytesRead * 1000000L) / byteRate

                            encoder.queueInputBuffer(
                                inputBufferIndex,
                                0,
                                read,
                                ptsUs,
                                0
                            )

                            val progress = (totalBytesRead.toFloat() / rawDataLength.toFloat()).coerceIn(0f, 1f)
                            progressListener?.onProgress(progress)
                        }
                    }
                }

                val outputBufferIndex = encoder.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                if (outputBufferIndex >= 0) {
                    val outputBuffer = encoder.getOutputBuffer(outputBufferIndex) ?: continue

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        bufferInfo.size = 0
                    }

                    if (bufferInfo.size > 0) {
                        if (!muxerStarted) {
                            throw RuntimeException("Muxer not started. Check encoder sequence!")
                        }
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        muxer.writeSampleData(audioTrackIndex, outputBuffer, bufferInfo)
                    }

                    encoder.releaseOutputBuffer(outputBufferIndex, false)

                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        isEncoderDone = true
                    }
                } else if (outputBufferIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val newFormat = encoder.outputFormat
                    audioTrackIndex = muxer.addTrack(newFormat)
                    muxer.start()
                    muxerStarted = true
                    Log.d(TAG, "Muxer started with configured track index $audioTrackIndex")
                }
            }
        } finally {
            wavInputStream.close()
            try {
                encoder.stop()
            } catch (e: Exception) {
                Log.e(TAG, "Codec stop exception", e)
            }
            encoder.release()
            try {
                if (muxerStarted) {
                    muxer.stop()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Muxer stop exception", e)
            }
            muxer.release()
        }

        Log.d(TAG, "M4A file written successfully: ${outputM4aFile.absolutePath}")
    }

    private fun createWavHeader(pcmDataSize: Long, sampleRate: Int, channels: Int): ByteArray {
        val totalDataLen = pcmDataSize + 36
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2

        val header = ByteArray(44)
        header[0] = 'R'.code.toByte()     // RIFF chunk descriptor
        header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte()
        header[3] = 'F'.code.toByte()
        
        // ChunkSize: 4 + (8 + SubChunk1Size) + (8 + SubChunk2Size) = 36 + pcmDataSize
        header[4] = (totalDataLen and 0xff).toByte()
        header[5] = ((totalDataLen shr 8) and 0xff).toByte()
        header[6] = ((totalDataLen shr 16) and 0xff).toByte()
        header[7] = ((totalDataLen shr 24) and 0xff).toByte()

        header[8] = 'W'.code.toByte()     // Format
        header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte()
        header[11] = 'E'.code.toByte()

        header[12] = 'f'.code.toByte()    // Format Subchunk
        header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte()
        header[15] = ' '.code.toByte()

        header[16] = 16                   // SubChunk1Size = 16 for PCM
        header[17] = 0
        header[18] = 0
        header[19] = 0

        header[20] = 1                    // AudioFormat = 1 for linear PCM
        header[21] = 0

        header[22] = channels.toByte()    // NumChannels
        header[23] = 0

        header[24] = (sampleRate and 0xff).toByte()  // SampleRate
        header[25] = ((sampleRate shr 8) and 0xff).toByte()
        header[26] = ((sampleRate shr 16) and 0xff).toByte()
        header[27] = ((sampleRate shr 24) and 0xff).toByte()

        header[28] = (byteRate and 0xff).toByte()   // ByteRate
        header[29] = ((byteRate shr 8) and 0xff).toByte()
        header[30] = ((byteRate shr 16) and 0xff).toByte()
        header[31] = ((byteRate shr 24) and 0xff).toByte()

        header[32] = blockAlign.toByte()  // BlockAlign
        header[33] = 0

        header[34] = 16                   // BitsPerSample (16 bits)
        header[35] = 0

        header[36] = 'd'.code.toByte()    // SubChunk2ID
        header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte()
        header[39] = 'a'.code.toByte()

        header[40] = (pcmDataSize and 0xff).toByte() // SubChunk2Size
        header[41] = ((pcmDataSize shr 8) and 0xff).toByte()
        header[42] = ((pcmDataSize shr 16) and 0xff).toByte()
        header[43] = ((pcmDataSize shr 24) and 0xff).toByte()

        return header
    }
}

data class AudioMetadata(
    val sampleRate: Int,
    val channelCount: Int,
    val durationMs: Long,
    val originalSize: Long
)

object MediaCodecInfo {
    const val CodecProfileLevel_AACObjectLC = 2
}
