package io.voxbunny.chatterbox.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class ReferenceVoiceClip(
    val displayName: String,
    val samples24kMono: FloatArray,
    val wavBytes: ByteArray,
    val durationSec: Float,
    val isDefaultFallback: Boolean = false,
)

class AudioInputManager(private val context: Context) {

    @Volatile
    private var recordingActive = false

    fun stopRecording() {
        recordingActive = false
    }

    @SuppressLint("MissingPermission")
    suspend fun recordMicrophone24k(
        maxDurationSeconds: Int = 15,
        onLevelUpdate: (Float) -> Unit,
    ): ReferenceVoiceClip = withContext(Dispatchers.IO) {
        val sampleRate = AudioDspProcessor.TARGET_SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        check(recorder.state == AudioRecord.STATE_INITIALIZED) {
            "AudioRecord failed to initialize at 24 kHz."
        }

        val maxSamples = sampleRate * maxDurationSeconds
        val captured = ArrayList<Short>(sampleRate * 5)
        val chunk = ShortArray(minBuf / 2)
        recordingActive = true

        try {
            recorder.startRecording()
            while (recordingActive && isActive && captured.size < maxSamples) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read > 0) {
                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = chunk[i]
                        captured.add(s)
                        val norm = s / 32768.0
                        sumSq += norm * norm
                    }
                    val rms = sqrt(sumSq / read).toFloat().coerceIn(0f, 1f)
                    onLevelUpdate(rms)
                }
            }
        } finally {
            recordingActive = false
            runCatching { recorder.stop() }
            recorder.release()
            onLevelUpdate(0f)
        }

        val floats = FloatArray(captured.size) { idx -> captured[idx] / 32768f }
        val wav = AudioDspProcessor.encodeWav24kMono16Bit(floats)
        ReferenceVoiceClip(
            displayName = "Mic Capture (24 kHz Mono)",
            samples24kMono = floats,
            wavBytes = wav,
            durationSec = floats.size.toFloat() / sampleRate.toFloat(),
            isDefaultFallback = false,
        )
    }

    suspend fun importAndResampleAudio(uri: Uri): ReferenceVoiceClip = withContext(Dispatchers.IO) {
        val name = resolveDisplayName(uri) ?: "reference_clip.wav"
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            require(audioTrackIndex >= 0 && inputFormat != null) {
                "Selected file does not contain a readable audio track."
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)!!
            var srcSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            val pcmOut = ByteArrayOutputStream()
            val bufferInfo = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            val maxBytesToDecode = 24_000 * 2 * 2 * 30 // Cap at ~30s stereo to protect RAM

            while (!outputEos && pcmOut.size() < maxBytesToDecode) {
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEos = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val chunk = ByteArray(bufferInfo.size)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        if (newFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (newFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }
            }

            val rawBytes = pcmOut.toByteArray()
            val shortCount = rawBytes.size / 2
            val bb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
            val interleaved = FloatArray(shortCount) { bb.short / 32768f }
            val resampled = AudioDspProcessor.resampleTo24kMono(interleaved, srcSampleRate, srcChannels)
            require(resampled.isNotEmpty()) { "Decoded audio clip was empty." }

            val wavBytes = AudioDspProcessor.encodeWav24kMono16Bit(resampled)
            ReferenceVoiceClip(
                displayName = name,
                samples24kMono = resampled,
                wavBytes = wavBytes,
                durationSec = resampled.size.toFloat() / AudioDspProcessor.TARGET_SAMPLE_RATE.toFloat(),
                isDefaultFallback = false,
            )
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    fun createDefaultReferenceClip(): ReferenceVoiceClip {
        val samples = AudioDspProcessor.generateStudioCalibrationRef(3.0f)
        val wav = AudioDspProcessor.encodeWav24kMono16Bit(samples)
        return ReferenceVoiceClip(
            displayName = "Default Studio Ref",
            samples24kMono = samples,
            wavBytes = wav,
            durationSec = 3.0f,
            isDefaultFallback = true,
        )
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }
}
