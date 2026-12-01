package io.voxbunny.chatterbox.audio

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PlaybackState(
    val isPlaying: Boolean = false,
    val progress: Float = 0f,
    val durationSec: Float = 0f,
)

class AudioPlayerAndExporter(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private var currentPcm: FloatArray = FloatArray(0)
    private var audioTrack: AudioTrack? = null
    private var playbackJob: Job? = null

    fun loadAudio(samples24k: FloatArray) {
        stop()
        currentPcm = samples24k.copyOf()
        val duration = samples24k.size.toFloat() / AudioDspProcessor.TARGET_SAMPLE_RATE.toFloat()
        _playbackState.value = PlaybackState(isPlaying = false, progress = 0f, durationSec = duration)
    }

    fun togglePlayPause() {
        if (_playbackState.value.isPlaying) {
            stop()
        } else {
            playFrom(_playbackState.value.progress)
        }
    }

    fun seekTo(fraction: Float) {
        val clamped = fraction.coerceIn(0f, 1f)
        val wasPlaying = _playbackState.value.isPlaying
        stop()
        _playbackState.value = _playbackState.value.copy(progress = clamped)
        if (wasPlaying) playFrom(clamped)
    }

    fun playFrom(startFraction: Float = 0f) {
        if (currentPcm.isEmpty()) return
        stop()

        val startIdx = (currentPcm.size * startFraction.coerceIn(0f, 0.99f)).toInt()
        val slice = currentPcm.copyOfRange(startIdx, currentPcm.size)
        if (slice.isEmpty()) return

        val shortPcm = ShortArray(slice.size) { i ->
            (slice[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }

        val minBufBytes = AudioTrack.getMinBufferSize(
            AudioDspProcessor.TARGET_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(AudioDspProcessor.TARGET_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBufBytes * 2)
            .build()

        audioTrack = track
        val totalFrames = currentPcm.size.coerceAtLeast(1)
        val duration = totalFrames.toFloat() / AudioDspProcessor.TARGET_SAMPLE_RATE.toFloat()
        _playbackState.value = PlaybackState(isPlaying = true, progress = startFraction, durationSec = duration)

        playbackJob = scope.launch(Dispatchers.IO) {
            try {
                track.play()
                val chunkSize = 2048
                var offset = 0
                while (isActive && offset < shortPcm.size) {
                    val count = minOf(chunkSize, shortPcm.size - offset)
                    val written = track.write(shortPcm, offset, count)
                    if (written <= 0) break
                    offset += written
                    val pos = (startIdx + offset).toFloat() / totalFrames.toFloat()
                    _playbackState.value = PlaybackState(
                        isPlaying = true,
                        progress = pos.coerceIn(0f, 1f),
                        durationSec = duration,
                    )
                }
                delay(120)
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
                if (audioTrack === track) audioTrack = null
                _playbackState.value = PlaybackState(isPlaying = false, progress = 0f, durationSec = duration)
            }
        }
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        val t = audioTrack
        audioTrack = null
        runCatching { t?.stop() }
        runCatching { t?.release() }
        _playbackState.value = _playbackState.value.copy(isPlaying = false)
    }

    fun release() {
        stop()
        currentPcm = FloatArray(0)
        _playbackState.value = PlaybackState()
    }

    suspend fun exportWavToDownloads(wavBytes: ByteArray): String = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val filename = "VoxStudio_$stamp.wav"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/VoxStudio")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create MediaStore download entry.")
            resolver.openOutputStream(uri)?.use { it.write(wavBytes) }
                ?: throw IllegalStateException("Unable to open output stream for WAV export.")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Downloads/VoxStudio/$filename"
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
                "VoxStudio",
            ).apply { mkdirs() }
            val outFile = File(dir, filename)
            outFile.writeBytes(wavBytes)
            outFile.absolutePath
        }
    }

    suspend fun createShareIntent(wavBytes: ByteArray): Intent = withContext(Dispatchers.IO) {
        val exportDir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(exportDir, "VoxStudio_$stamp.wav")
        file.writeBytes(wavBytes)

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file,
        )
        Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
