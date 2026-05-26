package com.example

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.media.AudioMetadata
import com.example.media.AudioProcessor
import com.example.media.VideoProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

enum class MediaType {
    NONE, AUDIO, VIDEO
}

enum class ProcessState {
    IDLE, PROCESSING, SUCCESS, ERROR
}

enum class ExportFormat(val displayName: String, val extension: String) {
    WAV("Lossless WAVE (.wav)", "wav"),
    M4A("Compressed AAC (.m4a)", "m4a"),
    MP4_720P("HD 720p MP4 (.mp4)", "mp4"),
    MP4_1080P("Full HD 1080p MP4 (.mp4)", "mp4")
}

data class PlayerState(
    val mediaUri: Uri? = null,
    val mediaType: MediaType = MediaType.NONE,
    val originalDurationMs: Long = 0L,
    val isPlayingReversed: Boolean = false,
    
    // Live factors
    val speed: Float = 1.0f,
    val pitch: Float = 1.0f,
    
    // Reverse processing pipeline
    val processState: ProcessState = ProcessState.IDLE,
    val processProgress: Float = 0.0f,
    val processMessage: String = "",
    val reversedFileUri: Uri? = null,
    val exportedFileUri: Uri? = null
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val TAG = "MainViewModel"
    private val context: Context get() = getApplication()

    private val _uiState = MutableStateFlow(PlayerState())
    val uiState = _uiState.asStateFlow()

    init {
        // No background service sync needed as we revert to vm-scoped processing
    }

    fun selectMedia(uri: Uri, mimeType: String?) {
        val type = when {
            mimeType?.startsWith("audio/") == true -> MediaType.AUDIO
            mimeType?.startsWith("video/") == true -> MediaType.VIDEO
            else -> {
                // Infer from path extension
                val ext = uri.path?.lowercase() ?: ""
                if (ext.endsWith(".mp3") || ext.endsWith(".wav") || ext.endsWith(".m4a") || ext.endsWith(".aac") || ext.endsWith(".ogg")) {
                    MediaType.AUDIO
                } else if (ext.endsWith(".mp4") || ext.endsWith(".mkv") || ext.endsWith(".3gp") || ext.endsWith(".mov")) {
                    MediaType.VIDEO
                } else {
                    MediaType.AUDIO // Fallback
                }
            }
        }

        // Reset previous processing state
        _uiState.value = PlayerState(
            mediaUri = uri,
            mediaType = type,
            speed = 1.0f,
            pitch = 1.0f
        )
    }

    fun setSpeed(valSpeed: Float) {
        _uiState.value = _uiState.value.copy(speed = valSpeed)
    }

    fun setPitch(valPitch: Float) {
        _uiState.value = _uiState.value.copy(pitch = valPitch)
    }

    fun toggleReversedPlayback(checked: Boolean) {
        val currentState = _uiState.value
        if (checked && currentState.reversedFileUri == null && currentState.processState != ProcessState.PROCESSING) {
            // Trigger auto reverse translation
            processReverseTrack()
        } else {
            _uiState.value = currentState.copy(isPlayingReversed = checked)
        }
    }

    /**
     * Reverses the currently loaded audio or video source.
     */
    fun processReverseTrack() {
        val currentState = _uiState.value
        val sourceUri = currentState.mediaUri ?: return

        _uiState.value = currentState.copy(
            processState = ProcessState.PROCESSING,
            processProgress = 0.0f,
            processMessage = "Decompressing and reversing stream..."
        )

        viewModelScope.launch {
            try {
                if (currentState.mediaType == MediaType.AUDIO) {
                    val outWavFile = File(context.cacheDir, "reversed_output.wav")
                    if (outWavFile.exists()) outWavFile.delete()

                    AudioProcessor.reverseAudio(
                        context = context,
                        inputUri = sourceUri,
                        outputWavFile = outWavFile,
                        progressListener = AudioProcessor.ProgressListener { p ->
                            viewModelScope.launch {
                                _uiState.value = _uiState.value.copy(
                                    processProgress = p,
                                    processMessage = "Reversing audio frame order: ${Int.formatProgress(p)}%"
                                )
                            }
                        }
                    )

                    val reversedUri = Uri.fromFile(outWavFile)
                    _uiState.value = _uiState.value.copy(
                        processState = ProcessState.SUCCESS,
                        processProgress = 1.0f,
                        processMessage = "Audio successfully reversed!",
                        reversedFileUri = reversedUri,
                        isPlayingReversed = true
                    )
                } else {
                    val outMp4File = File(context.cacheDir, "reversed_output.mp4")
                    if (outMp4File.exists()) outMp4File.delete()

                    VideoProcessor.reverseVideo(
                        context = context,
                        inputUri = sourceUri,
                        outputMp4File = outMp4File,
                        progressListener = VideoProcessor.ProgressListener { p ->
                            viewModelScope.launch {
                                _uiState.value = _uiState.value.copy(
                                    processProgress = p,
                                    processMessage = "Decoding, reversing, and encoding frames: ${Int.formatProgress(p)}%"
                                )
                            }
                        }
                    )

                    val reversedUri = Uri.fromFile(outMp4File)
                    _uiState.value = _uiState.value.copy(
                        processState = ProcessState.SUCCESS,
                        processProgress = 1.0f,
                        processMessage = "Video successfully reversed!",
                        reversedFileUri = reversedUri,
                        isPlayingReversed = true
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Reversal failed", e)
                _uiState.value = _uiState.value.copy(
                    processState = ProcessState.ERROR,
                    processMessage = "Error: " + (e.localizedMessage ?: "Conversion failed. Please try a different media file.")
                )
            }
        }
    }

    /**
     * Exports the reversed & modified audio/video file directly into public Downloads
     * or custom scoped directories in multiple high-quality selectable formats.
     */
    fun exportEditedMedia(format: ExportFormat, callback: (Uri?) -> Unit) {
        val currentState = _uiState.value
        val sourceFileUri = if (currentState.isPlayingReversed) {
            currentState.reversedFileUri
        } else {
            currentState.mediaUri
        }

        if (sourceFileUri == null) {
            _uiState.value = currentState.copy(
                processState = ProcessState.ERROR,
                processMessage = "Nothing to export! Load some media first."
            )
            callback(null)
            return
        }

        _uiState.value = currentState.copy(
            processState = ProcessState.PROCESSING,
            processProgress = 0.5f,
            processMessage = "Preparing high-quality export..."
        )

        viewModelScope.launch {
            try {
                val sourceFile = File(sourceFileUri.path ?: "")
                if (!sourceFile.exists()) {
                    // Pull from URI steam if cached path isn't literal
                    Log.d(TAG, "Source path did not refer to literal file. Copying stream metadata...")
                }

                val timestamp = System.currentTimeMillis()
                val filename = "StudioExport_${timestamp}.${format.extension}"

                val finalFileUri: Uri?
                if (currentState.mediaType == MediaType.AUDIO && format == ExportFormat.M4A) {
                    _uiState.value = _uiState.value.copy(processMessage = "Compressing to AAC (M4A) container...")
                    val outM4aFile = File(context.cacheDir, "studio_export_sample_${timestamp}.m4a")
                    
                    val meta = AudioMetadata(
                        sampleRate = 44100,
                        channelCount = 2,
                        durationMs = 10000L,
                        originalSize = sourceFile.length()
                    )
                    AudioProcessor.encodeWavToM4a(
                        inputWavFile = sourceFile,
                        outputM4aFile = outM4aFile,
                        meta = meta,
                        progressListener = AudioProcessor.ProgressListener { p ->
                            viewModelScope.launch {
                                _uiState.value = _uiState.value.copy(
                                    processProgress = p,
                                    processMessage = "Compressing audio: ${Int.formatProgress(p)}%"
                                )
                            }
                        }
                    )
                    finalFileUri = saveFileToPublicDownloads(context, outM4aFile, filename, "audio/mp4")
                } else {
                    // WAV or Video direct save
                    val cacheTargetFile = File(context.cacheDir, filename)
                    context.contentResolver.openInputStream(sourceFileUri)?.use { input ->
                        FileOutputStream(cacheTargetFile).use { output ->
                            input.copyTo(output)
                        }
                    }
                    val mime = if (currentState.mediaType == MediaType.AUDIO) "audio/wav" else "video/mp4"
                    finalFileUri = saveFileToPublicDownloads(context, cacheTargetFile, filename, mime)
                }

                if (finalFileUri != null) {
                    _uiState.value = _uiState.value.copy(
                        processState = ProcessState.SUCCESS,
                        processProgress = 1.0f,
                        processMessage = "Saved to Downloads directory!",
                        exportedFileUri = finalFileUri
                    )
                    callback(finalFileUri)
                } else {
                    throw RuntimeException("Failed to register media output row.")
                }

            } catch (e: Exception) {
                Log.e(TAG, "Export failed", e)
                _uiState.value = _uiState.value.copy(
                    processState = ProcessState.ERROR,
                    processMessage = "Export failed: " + (e.localizedMessage ?: "Unknown error")
                )
                callback(null)
            }
        }
    }

    private fun saveFileToPublicDownloads(
        context: Context,
        srcFile: File,
        displayName: String,
        mimeType: String
    ): Uri? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, displayName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(srcFile).use { fis ->
                        fis.copyTo(out)
                    }
                }
                return uri
            }
        } else {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val destFile = File(downloadsDir, displayName)
            FileInputStream(srcFile).use { fis ->
                FileOutputStream(destFile).use { fos ->
                    fis.copyTo(fos)
                }
            }
            return Uri.fromFile(destFile)
        }
        return null
    }

    private fun Int.Companion.formatProgress(p: Float): Int {
        return (p * 100).toInt().coerceIn(0, 100)
    }
}
