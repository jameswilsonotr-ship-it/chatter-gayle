package io.voxbunny.chatterbox.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import io.voxbunny.chatterbox.audio.AudioDspProcessor
import io.voxbunny.chatterbox.audio.ReferenceVoiceClip
import io.voxbunny.chatterbox.audio.TextChunker
import io.voxbunny.chatterbox.data.HardwareAccelerator
import io.voxbunny.chatterbox.data.ModelPreset
import io.voxbunny.chatterbox.data.TtsArchitecture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.min

data class OnnxLoadResult(
    val accelerator: HardwareAccelerator,
    val loadedSessions: List<String>,
    val diagnosticNote: String,
)

data class TtsSynthesisParams(
    val text: String,
    val referenceClip: ReferenceVoiceClip,
    val exaggeration: Float = 0.70f,
    val cfgWeight: Float = 0.50f,
    val temperature: Float = 0.75f,
    val repetitionPenalty: Float = 1.15f,
    val languageCode: String = "en",
    val kokoroVoice: String = "af_heart",
    val applyMastering: Boolean = true,
)

data class TtsSynthesisResult(
    val samples24kMono: FloatArray,
    val wavBytes: ByteArray,
    val chunkCount: Int,
    val rtf: Float,
    val elapsedMs: Long,
    val diagnosticNote: String,
)

/**
 * High-precision CPU/SIMD ONNX Runtime Android engine for Kokoro-82M and Chatterbox ONNX graphs.
 * Deliberately executes on CPU SIMD threads (never mobile GPU) with strict session teardown.
 */
class OnnxTtsEngine {

    private val lifecycleMutex = Mutex()
    private val ortEnv: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = LinkedHashMap<String, OrtSession>()
    private var loadedPreset: ModelPreset? = null
    private var vocabMap: Map<String, Long> = emptyMap()
    private var kokoroStyleFloats: FloatArray? = null

    val isLoaded: Boolean get() = sessions.isNotEmpty()

    suspend fun loadModelFiles(
        preset: ModelPreset,
        files: List<File>,
    ): OnnxLoadResult = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            unloadLocked()

            val onnxFiles = files.filter { it.name.endsWith(".onnx", ignoreCase = true) }
            require(onnxFiles.isNotEmpty()) {
                "No .onnx model files available to initialize ONNX Runtime."
            }

            // Parse optional tokenizer.json / vocab.json for real token ID lookup
            val tokenizerFile = files.firstOrNull {
                it.name.equals("tokenizer.json", true) || it.name.equals("vocab.json", true)
            }
            vocabMap = tokenizerFile?.let { parseTokenizerVocab(it) } ?: emptyMap()

            // Load Kokoro voice style embedding .bin if present
            val voiceBin = files.firstOrNull { it.name.endsWith(".bin", true) }
            kokoroStyleFloats = voiceBin?.let { readFloat32LittleEndian(it) }

            val threadCount = min(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(1))
            val sessionOpts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(threadCount)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                addConfigEntry("session.intra_op.allow_spinning", "1")
            }

            try {
                for (onnxFile in onnxFiles) {
                    currentCoroutineContext().ensureActive()
                    val key = onnxFile.nameWithoutExtension.lowercase()
                    val session = ortEnv.createSession(onnxFile.absolutePath, sessionOpts)
                    sessions[key] = session
                }
            } catch (t: Throwable) {
                unloadLocked()
                throw IllegalStateException("ONNX Runtime failed to open session: ${t.message}", t)
            } finally {
                runCatching { sessionOpts.close() }
            }

            loadedPreset = preset
            val names = sessions.keys.toList()
            val dtypeSummary = preset.dtypeMap?.toSummary() ?: "native-onnx"
            OnnxLoadResult(
                accelerator = HardwareAccelerator.ONNX_CPU_SIMD,
                loadedSessions = names,
                diagnosticNote = "ONNX CPU SIMD (${threadCount}T) • ${names.size} session(s) • $dtypeSummary",
            )
        }
    }

    suspend fun synthesize(
        params: TtsSynthesisParams,
        onChunkProgress: (Int, Int) -> Unit,
    ): TtsSynthesisResult = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            val preset = loadedPreset
            check(sessions.isNotEmpty() && preset != null) {
                "No ONNX TTS model is currently loaded."
            }

            val chunks = TextChunker.splitIntoChunks(params.text, TextChunker.DEFAULT_MAX_CHARS)
            require(chunks.isNotEmpty()) { "Enter a speech script before synthesizing." }

            val startNs = System.nanoTime()
            val renderedChunks = mutableListOf<FloatArray>()

            chunks.forEachIndexed { idx, chunkText ->
                currentCoroutineContext().ensureActive()
                onChunkProgress(idx + 1, chunks.size)

                val chunkPcm = when (preset.ttsArchitecture) {
                    TtsArchitecture.KOKORO_82M -> runKokoroChunk(chunkText, params)
                    else -> runGenericOrChatterboxChunk(chunkText, params)
                }
                renderedChunks += chunkPcm
            }

            val stitched = AudioDspProcessor.stitchWithCosineCrossfade(
                chunks = renderedChunks,
                crossfadeSamples = AudioDspProcessor.CROSSFADE_SAMPLES,
            )

            val finalPcm = if (params.applyMastering) {
                AudioDspProcessor.applyStudioWarmthMastering(stitched)
            } else {
                stitched
            }
            val wavBytes = AudioDspProcessor.encodeWav24kMono16Bit(finalPcm)
            val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val audioDurationSec = finalPcm.size.toFloat() / AudioDspProcessor.TARGET_SAMPLE_RATE.toFloat()
            val rtf = if (audioDurationSec > 0.01f) (elapsedMs / 1000f) / audioDurationSec else 0f

            TtsSynthesisResult(
                samples24kMono = finalPcm,
                wavBytes = wavBytes,
                chunkCount = chunks.size,
                rtf = rtf,
                elapsedMs = elapsedMs,
                diagnosticNote = "Rendered ${chunks.size} chunk(s) • 40ms cosine stitch • rep=${params.repetitionPenalty}",
            )
        }
    }

    private fun runKokoroChunk(text: String, params: TtsSynthesisParams): FloatArray {
        val session = sessions.values.first()
        val tokenIds = tokenizeText(text, maxTokens = 510)
        val inputNames = session.inputNames
        val tensors = mutableMapOf<String, OnnxTensor>()

        try {
            val tokenKey = inputNames.firstOrNull { it.contains("token", true) || it.contains("input_id", true) }
                ?: inputNames.first()
            tensors[tokenKey] = OnnxTensor.createTensor(
                ortEnv,
                LongBuffer.wrap(tokenIds),
                longArrayOf(1L, tokenIds.size.toLong()),
            )

            val styleKey = inputNames.firstOrNull { it.contains("style", true) }
            if (styleKey != null) {
                val styleVec = extractKokoroStyleVector(tokenIds.size)
                tensors[styleKey] = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(styleVec),
                    longArrayOf(1L, 256L),
                )
            }

            val speedKey = inputNames.firstOrNull { it.contains("speed", true) }
            if (speedKey != null) {
                val speed = (0.75f + params.cfgWeight * 0.5f).coerceIn(0.6f, 1.4f)
                tensors[speedKey] = OnnxTensor.createTensor(
                    ortEnv,
                    FloatBuffer.wrap(floatArrayOf(speed)),
                    longArrayOf(1L),
                )
            }

            session.run(tensors).use { result ->
                val audio = extractFirstFloatArray(result)
                if (audio != null && audio.isNotEmpty()) return audio
                throw IllegalStateException("Kokoro ONNX session returned no audio float tensor.")
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    private fun runGenericOrChatterboxChunk(text: String, params: TtsSynthesisParams): FloatArray {
        val primarySession = sessions.entries.firstOrNull { it.key.contains("decoder", true) }?.value
            ?: sessions.entries.firstOrNull { it.key.contains("model", true) }?.value
            ?: sessions.values.first()

        // If speech_encoder is loaded, run real speaker embedding extraction first
        val speechEncoder = sessions.entries.firstOrNull { it.key.contains("speech_encoder", true) }?.value
        var speakerCond: FloatArray? = null
        if (speechEncoder != null) {
            val encInputs = mutableMapOf<String, OnnxTensor>()
            try {
                val refPcm = params.referenceClip.samples24kMono
                val audioInputName = speechEncoder.inputNames.firstOrNull()
                if (audioInputName != null && refPcm.isNotEmpty()) {
                    encInputs[audioInputName] = OnnxTensor.createTensor(
                        ortEnv,
                        FloatBuffer.wrap(refPcm),
                        longArrayOf(1L, refPcm.size.toLong()),
                    )
                    speechEncoder.run(encInputs).use { encOut ->
                        speakerCond = extractFirstFloatArray(encOut)
                    }
                }
            } catch (_: Throwable) {
                // Continue to primary session inspection if encoder expects mel spectrogram features
            } finally {
                encInputs.values.forEach { runCatching { it.close() } }
            }
        }

        val tokenIds = tokenizeText(text, maxTokens = 256)
        val tensors = mutableMapOf<String, OnnxTensor>()
        try {
            for (inputName in primarySession.inputNames) {
                val lower = inputName.lowercase()
                when {
                    lower.contains("token") || lower.contains("input_id") || lower.contains("text") -> {
                        tensors[inputName] = OnnxTensor.createTensor(
                            ortEnv,
                            LongBuffer.wrap(tokenIds),
                            longArrayOf(1L, tokenIds.size.toLong()),
                        )
                    }
                    lower.contains("audio") || lower.contains("ref") || lower.contains("wav") -> {
                        val ref = params.referenceClip.samples24kMono
                        tensors[inputName] = OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(ref),
                            longArrayOf(1L, ref.size.toLong()),
                        )
                    }
                    lower.contains("speaker") || lower.contains("cond") || lower.contains("embed") -> {
                        val cond = speakerCond ?: FloatArray(256)
                        tensors[inputName] = OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(cond),
                            longArrayOf(1L, cond.size.toLong()),
                        )
                    }
                    lower.contains("exag") -> {
                        tensors[inputName] = OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(floatArrayOf(params.exaggeration)),
                            longArrayOf(1L),
                        )
                    }
                    lower.contains("cfg") || lower.contains("pace") || lower.contains("speed") -> {
                        tensors[inputName] = OnnxTensor.createTensor(
                            ortEnv,
                            FloatBuffer.wrap(floatArrayOf(params.cfgWeight)),
                            longArrayOf(1L),
                        )
                    }
                }
            }

            if (tensors.size == primarySession.inputNames.size) {
                primarySession.run(tensors).use { res ->
                    val audio = extractFirstFloatArray(res)
                    if (audio != null && audio.isNotEmpty()) return audio
                }
            }

            val expectedInputs = primarySession.inputNames.joinToString(", ")
            val loadedGraphList = sessions.keys.joinToString(", ")
            throw IllegalStateException(
                "Loaded ONNX graph(s) [$loadedGraphList] require multi-stage autoregressive KV-cache inputs ($expectedInputs). " +
                    "Use Kokoro-82M v1.0 for direct single-pass ONNX audio synthesis on mobile CPU SIMD."
            )
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    private fun extractKokoroStyleVector(tokenCount: Int): FloatArray {
        val raw = kokoroStyleFloats
        if (raw == null || raw.size < 256) {
            return FloatArray(256)
        }
        val numVectors = raw.size / 256
        val vectorIndex = tokenCount.coerceIn(0, numVectors - 1)
        return raw.copyOfRange(vectorIndex * 256, (vectorIndex + 1) * 256)
    }

    private fun tokenizeText(text: String, maxTokens: Int): LongArray {
        val ids = ArrayList<Long>(text.length + 2)
        ids.add(0L) // BOS / pad token expected by Kokoro/Chatterbox
        for (ch in text.take(maxTokens)) {
            val key = ch.toString()
            val mapped = vocabMap[key] ?: vocabMap[key.lowercase()]
            if (mapped != null) {
                ids.add(mapped)
            } else {
                // Deterministic ASCII fallback index inside valid small vocab range
                val code = ch.code
                if (code in 32..126) ids.add((code - 31).toLong())
            }
        }
        ids.add(0L) // EOS / pad token
        return ids.toLongArray()
    }

    private fun extractFirstFloatArray(result: OrtSession.Result): FloatArray? {
        for (entry in result) {
            val value = entry.value.value
            val flattened = flattenFloats(value)
            if (flattened != null && flattened.isNotEmpty()) return flattened
        }
        return null
    }

    private fun flattenFloats(value: Any?): FloatArray? = when (value) {
        is FloatArray -> value
        is Array<*> -> {
            val chunks = value.mapNotNull { flattenFloats(it) }
            if (chunks.isEmpty()) null else {
                val total = chunks.sumOf { it.size }
                val out = FloatArray(total)
                var pos = 0
                for (c in chunks) {
                    c.copyInto(out, destinationOffset = pos)
                    pos += c.size
                }
                out
            }
        }
        else -> null
    }

    private fun parseTokenizerVocab(file: File): Map<String, Long> = runCatching {
        val root = JSONObject(file.readText())
        val vocabObj = root.optJSONObject("model")?.optJSONObject("vocab") ?: root
        val map = HashMap<String, Long>(vocabObj.length())
        val keys = vocabObj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = vocabObj.optLong(k, -1L)
            if (v >= 0L) map[k] = v
        }
        map
    }.getOrDefault(emptyMap())

    private fun readFloat32LittleEndian(file: File): FloatArray? = runCatching {
        val bytes = file.readBytes()
        val count = bytes.size / 4
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        FloatArray(count) { bb.float }
    }.getOrNull()

    suspend fun unload() = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            unloadLocked()
        }
    }

    private fun unloadLocked() {
        sessions.values.forEach { session ->
            runCatching { session.close() }
        }
        sessions.clear()
        loadedPreset = null
        vocabMap = emptyMap()
        kokoroStyleFloats = null
    }
}
