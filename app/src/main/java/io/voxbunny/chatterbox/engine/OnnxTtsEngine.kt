package io.voxbunny.chatterbox.engine

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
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
 * High-precision CPU/SIMD ONNX Runtime Android engine for Kokoro-82M and Chatterbox 4-session
 * autoregressive ONNX graphs (Standard Llama 30-layer, Multilingual, and Turbo 350M GPT-2 24-layer).
 * Deliberately executes on CPU SIMD threads (never mobile GPU) with strict session teardown.
 */
class OnnxTtsEngine {

    private val lifecycleMutex = Mutex()
    private val ortEnv: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = LinkedHashMap<String, OrtSession>()
    private var loadedPreset: ModelPreset? = null
    private var tokenizer: ChatterboxTokenizer? = null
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

            tokenizer = ChatterboxTokenizer.fromModelFiles(files)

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

                val chunkPcm = when {
                    preset.ttsArchitecture == TtsArchitecture.KOKORO_82M ->
                        runKokoroChunk(chunkText, params)
                    hasFourSessionChatterboxGraph() ->
                        runChatterboxFourSessionChunk(chunkText, preset, params)
                    else ->
                        runGenericSingleSessionChunk(chunkText, params)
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

    private fun hasFourSessionChatterboxGraph(): Boolean {
        val keys = sessions.keys
        return keys.any { it.contains("speech_encoder") } &&
            keys.any { it.contains("embed_tokens") } &&
            keys.any { it.contains("language_model") } &&
            keys.any { it.contains("conditional_decoder") }
    }

    private fun runKokoroChunk(text: String, params: TtsSynthesisParams): FloatArray {
        val session = sessions.values.first()
        val tok = tokenizer
        val tokenIds = tok?.encodeKokoro(text, maxInnerTokens = 510)
            ?: longArrayOf(0L, 16L, 0L)
        val inputNames = session.inputNames
        val tensors = mutableMapOf<String, OnnxTensor>()

        try {
            val tokenKey = inputNames.firstOrNull { it.contains("token", true) || it.contains("input_id", true) }
                ?: inputNames.first()
            tensors[tokenKey] = createLongTensor(tokenIds, longArrayOf(1L, tokenIds.size.toLong()))

            val styleKey = inputNames.firstOrNull { it.contains("style", true) }
            if (styleKey != null) {
                val innerLen = (tokenIds.size - 2).coerceAtLeast(1)
                val styleVec = extractKokoroStyleVector(innerLen)
                tensors[styleKey] = createFloatTensor(styleVec, longArrayOf(1L, 256L))
            }

            val speedKey = inputNames.firstOrNull { it.contains("speed", true) }
            if (speedKey != null) {
                val speed = (0.75f + params.cfgWeight * 0.5f).coerceIn(0.6f, 1.4f)
                tensors[speedKey] = createFloatTensor(floatArrayOf(speed), longArrayOf(1L))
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

    private suspend fun runChatterboxFourSessionChunk(
        chunkText: String,
        preset: ModelPreset,
        params: TtsSynthesisParams,
    ): FloatArray {
        val speechEncoder = findSession("speech_encoder")
        val embedTokens = findSession("embed_tokens")
        val languageModel = findSession("language_model")
        val condDecoder = findSession("conditional_decoder")

        val activeTok = tokenizer ?: ChatterboxTokenizer.fromJsonStrings(null)
        val preparedText = if (preset.supportsLanguages) {
            activeTok.prepareMultilingualText(chunkText, params.languageCode)
        } else {
            chunkText
        }
        val textTokenIds = activeTok.encode(preparedText, addSpecialTokens = true)
        val isTurboStyle = !embedTokens.inputNames.any { it.contains("exag", ignoreCase = true) }
        val repPenalty = params.repetitionPenalty.takeIf { it > 0f }
            ?: activeTok.defaultRepetitionPenalty
            ?: 1.2f

        val refPcm = params.referenceClip.samples24kMono
        require(refPcm.isNotEmpty()) { "Reference voice clip is empty." }

        val encInputs = LinkedHashMap<String, OnnxTensor>(1)
        var encResult: OrtSession.Result? = null
        var prevLmResult: OrtSession.Result? = null
        val initialPastTensors = ArrayList<OnnxTensor>()

        try {
            val audioInputName = speechEncoder.inputNames.firstOrNull() ?: "audio_values"
            encInputs[audioInputName] = createFloatTensor(refPcm, longArrayOf(1L, refPcm.size.toLong()))
            encResult = speechEncoder.run(encInputs)
            encInputs.values.forEach { runCatching { it.close() } }
            encInputs.clear()

            val condEmbTensor = encResult[0] as OnnxTensor
            val promptTokenTensor = encResult[1] as OnnxTensor
            val speakerEmbTensor = encResult[2] as OnnxTensor
            val speakerFeatTensor = encResult[3] as OnnxTensor

            val promptTokens = extractLongArray(promptTokenTensor)
            val lmInputInfo = languageModel.inputInfo
            val lmInputNames = languageModel.inputNames
            val lmNeedsPositionIds = lmInputNames.contains("position_ids")

            val pastEntries = lmInputNames.filter { it.startsWith("past_key_values.") }
            val currentPastMap = LinkedHashMap<String, OnnxTensor>(pastEntries.size)
            for (pastName in pastEntries) {
                val info = lmInputInfo[pastName]?.info as? TensorInfo
                val rawShape = info?.shape
                val numHeads = rawShape?.getOrNull(1)?.takeIf { it > 0L } ?: 16L
                val headDim = rawShape?.getOrNull(3)?.takeIf { it > 0L } ?: 64L
                val javaType = info?.type ?: OnnxJavaType.FLOAT
                val emptyKv = createEmptyKvTensor(longArrayOf(1L, numHeads, 0L, headDim), javaType)
                initialPastTensors.add(emptyKv)
                currentPastMap[pastName] = emptyKv
            }

            val generatedSpeechTokens = ArrayList<Long>(MAX_SPEECH_TOKENS + 1)
            generatedSpeechTokens.add(START_SPEECH_TOKEN)

            var activeInputIds = textTokenIds
            var seqLenTotal = 0L
            var turboLastPos = 0L
            val embedNeedsExag = embedTokens.inputNames.any { it.contains("exag", true) }
            val embedNeedsPos = embedTokens.inputNames.any { it.contains("position_ids", true) }

            for (step in 0 until MAX_SPEECH_TOKENS) {
                currentCoroutineContext().ensureActive()

                val embedInputs = LinkedHashMap<String, OnnxTensor>(3)
                var embedResult: OrtSession.Result? = null
                var combinedEmbedTensor: OnnxTensor? = null
                var attnMaskTensor: OnnxTensor? = null
                var lmPosIdsTensor: OnnxTensor? = null

                try {
                    val idsName = embedTokens.inputNames.firstOrNull { it.contains("input_id", true) } ?: "input_ids"
                    embedInputs[idsName] = createLongTensor(activeInputIds, longArrayOf(1L, activeInputIds.size.toLong()))

                    if (embedNeedsPos) {
                        val posArr = if (step == 0) {
                            LongArray(activeInputIds.size) { idx ->
                                if (activeInputIds[idx] >= START_SPEECH_TOKEN) 0L else idx.toLong() - 1L
                            }
                        } else {
                            longArrayOf((step + 1).toLong())
                        }
                        embedInputs["position_ids"] = createLongTensor(posArr, longArrayOf(1L, posArr.size.toLong()))
                    }

                    if (embedNeedsExag) {
                        embedInputs["exaggeration"] = createFloatTensor(floatArrayOf(params.exaggeration), longArrayOf(1L))
                    }

                    embedResult = embedTokens.run(embedInputs)
                    val textEmbedTensor = embedResult[0] as OnnxTensor

                    val lmEmbedTensor: OnnxTensor = if (step == 0) {
                        combinedEmbedTensor = concatEmbeddingsAxis1(condEmbTensor, textEmbedTensor)
                        combinedEmbedTensor
                    } else {
                        textEmbedTensor
                    }

                    val embedShape = (lmEmbedTensor.info as TensorInfo).shape
                    val stepSeqLen = embedShape.getOrNull(1) ?: 1L
                    seqLenTotal += stepSeqLen

                    val maskArray = LongArray(seqLenTotal.toInt()) { 1L }
                    attnMaskTensor = createLongTensor(maskArray, longArrayOf(1L, seqLenTotal))

                    val lmInputs = LinkedHashMap<String, OnnxTensor>(currentPastMap.size + 4)
                    lmInputs["inputs_embeds"] = lmEmbedTensor
                    lmInputs["attention_mask"] = attnMaskTensor

                    if (lmNeedsPositionIds) {
                        val posArr = if (step == 0) {
                            turboLastPos = seqLenTotal - 1L
                            LongArray(seqLenTotal.toInt()) { it.toLong() }
                        } else {
                            turboLastPos += 1L
                            longArrayOf(turboLastPos)
                        }
                        lmPosIdsTensor = createLongTensor(posArr, longArrayOf(1L, posArr.size.toLong()))
                        lmInputs["position_ids"] = lmPosIdsTensor
                    }

                    lmInputs.putAll(currentPastMap)

                    val nextLmResult = languageModel.run(lmInputs)

                    prevLmResult?.close()
                    prevLmResult = nextLmResult

                    val logitsTensor = nextLmResult[0] as OnnxTensor
                    val lastLogits = extractLastTokenLogits(logitsTensor)
                    val nextToken = selectNextTokenWithRepetitionPenalty(
                        logits = lastLogits,
                        generatedTokens = generatedSpeechTokens,
                        penalty = repPenalty,
                    )
                    generatedSpeechTokens.add(nextToken)

                    if (nextToken == STOP_SPEECH_TOKEN ||
                        (nextToken != START_SPEECH_TOKEN && nextToken in activeTok.eosTokenIds && step > 4)
                    ) {
                        break
                    }

                    activeInputIds = longArrayOf(nextToken)

                    val resultSize = nextLmResult.size()
                    for ((idx, pastKey) in pastEntries.withIndex()) {
                        val outIdx = idx + 1
                        if (outIdx < resultSize) {
                            currentPastMap[pastKey] = nextLmResult[outIdx] as OnnxTensor
                        }
                    }
                } finally {
                    embedInputs.values.forEach { runCatching { it.close() } }
                    runCatching { combinedEmbedTensor?.close() }
                    runCatching { embedResult?.close() }
                    runCatching { attnMaskTensor?.close() }
                    runCatching { lmPosIdsTensor?.close() }
                }
            }

            runCatching { prevLmResult?.close() }
            prevLmResult = null
            initialPastTensors.forEach { runCatching { it.close() } }
            initialPastTensors.clear()

            val bodyEnd = if (generatedSpeechTokens.size > 1 && generatedSpeechTokens.last() == STOP_SPEECH_TOKEN) {
                generatedSpeechTokens.size - 1
            } else {
                generatedSpeechTokens.size
            }
            val generatedBody = if (bodyEnd > 1) {
                generatedSpeechTokens.subList(1, bodyEnd)
            } else {
                emptyList()
            }

            val extraSilence = if (isTurboStyle) 3 else 0
            val fullSpeechTokens = LongArray(promptTokens.size + generatedBody.size + extraSilence)
            var cursor = 0
            for (t in promptTokens) fullSpeechTokens[cursor++] = t
            for (t in generatedBody) fullSpeechTokens[cursor++] = t
            for (s in 0 until extraSilence) fullSpeechTokens[cursor++] = SILENCE_TOKEN

            val decInputs = LinkedHashMap<String, OnnxTensor>(3)
            var speechTokensTensor: OnnxTensor? = null
            try {
                speechTokensTensor = createLongTensor(fullSpeechTokens, longArrayOf(1L, fullSpeechTokens.size.toLong()))
                val decNames = condDecoder.inputNames.toList()
                for ((idx, name) in decNames.withIndex()) {
                    val lower = name.lowercase()
                    when {
                        lower.contains("speech_token") || lower.contains("token") || idx == 0 ->
                            decInputs[name] = speechTokensTensor
                        lower.contains("embed") || idx == 1 ->
                            decInputs[name] = speakerEmbTensor
                        else ->
                            decInputs[name] = speakerFeatTensor
                    }
                }
                condDecoder.run(decInputs).use { decOut ->
                    val audio = extractFirstFloatArray(decOut)
                    if (audio != null && audio.isNotEmpty()) return audio
                    throw IllegalStateException("Chatterbox conditional_decoder returned no audio tensor.")
                }
            } finally {
                runCatching { speechTokensTensor?.close() }
            }
        } finally {
            encInputs.values.forEach { runCatching { it.close() } }
            runCatching { prevLmResult?.close() }
            initialPastTensors.forEach { runCatching { it.close() } }
            runCatching { encResult?.close() }
        }
    }

    private fun runGenericSingleSessionChunk(text: String, params: TtsSynthesisParams): FloatArray {
        val primarySession = sessions.entries.firstOrNull { it.key.contains("decoder", true) }?.value
            ?: sessions.entries.firstOrNull { it.key.contains("model", true) }?.value
            ?: sessions.values.first()

        val activeTok = tokenizer ?: ChatterboxTokenizer.fromJsonStrings(null)
        val tokenIds = activeTok.encode(text, addSpecialTokens = true)
        val tensors = mutableMapOf<String, OnnxTensor>()
        try {
            for (inputName in primarySession.inputNames) {
                val lower = inputName.lowercase()
                when {
                    lower.contains("token") || lower.contains("input_id") || lower.contains("text") ->
                        tensors[inputName] = createLongTensor(tokenIds, longArrayOf(1L, tokenIds.size.toLong()))
                    lower.contains("audio") || lower.contains("ref") || lower.contains("wav") -> {
                        val ref = params.referenceClip.samples24kMono
                        tensors[inputName] = createFloatTensor(ref, longArrayOf(1L, ref.size.toLong()))
                    }
                    lower.contains("exag") ->
                        tensors[inputName] = createFloatTensor(floatArrayOf(params.exaggeration), longArrayOf(1L))
                    lower.contains("cfg") || lower.contains("pace") || lower.contains("speed") ->
                        tensors[inputName] = createFloatTensor(floatArrayOf(params.cfgWeight), longArrayOf(1L))
                }
            }
            if (tensors.size == primarySession.inputNames.size) {
                primarySession.run(tensors).use { res ->
                    val audio = extractFirstFloatArray(res)
                    if (audio != null && audio.isNotEmpty()) return audio
                }
            }
            val expected = primarySession.inputNames.joinToString(", ")
            throw IllegalStateException("Generic ONNX model requires inputs [$expected] that could not be matched.")
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    private fun findSession(keyword: String): OrtSession =
        sessions.entries.firstOrNull { it.key.contains(keyword, ignoreCase = true) }?.value
            ?: throw IllegalStateException("Missing required ONNX component session: $keyword")

    private fun createLongTensor(values: LongArray, shape: LongArray): OnnxTensor {
        val bb = ByteBuffer.allocateDirect(values.size * 8).order(ByteOrder.nativeOrder())
        val lb = bb.asLongBuffer()
        lb.put(values)
        lb.rewind()
        return OnnxTensor.createTensor(ortEnv, lb, shape)
    }

    private fun createFloatTensor(values: FloatArray, shape: LongArray): OnnxTensor {
        val bb = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder())
        val fb = bb.asFloatBuffer()
        fb.put(values)
        fb.rewind()
        return OnnxTensor.createTensor(ortEnv, fb, shape)
    }

    private fun createEmptyKvTensor(shape: LongArray, javaType: OnnxJavaType): OnnxTensor {
        return if (javaType == OnnxJavaType.FLOAT16) {
            val bb = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
            OnnxTensor.createTensor(ortEnv, bb, shape, OnnxJavaType.FLOAT16)
        } else {
            val fb = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder()).asFloatBuffer()
            OnnxTensor.createTensor(ortEnv, fb, shape)
        }
    }

    private fun concatEmbeddingsAxis1(condEmb: OnnxTensor, textEmb: OnnxTensor): OnnxTensor {
        val condInfo = condEmb.info as TensorInfo
        val textInfo = textEmb.info as TensorInfo
        val condSeq = (condInfo.shape.getOrNull(1) ?: 0L).toInt()
        val textSeq = (textInfo.shape.getOrNull(1) ?: 0L).toInt()
        val hidden = (condInfo.shape.getOrNull(2) ?: textInfo.shape.getOrNull(2) ?: 1024L).toInt()
        val outShape = longArrayOf(1L, (condSeq + textSeq).toLong(), hidden.toLong())

        return if (condInfo.type == OnnxJavaType.FLOAT16 || textInfo.type == OnnxJavaType.FLOAT16) {
            val elemBytes = 2
            val totalBytes = (condSeq + textSeq) * hidden * elemBytes
            val outBuf = ByteBuffer.allocateDirect(totalBytes).order(ByteOrder.nativeOrder())
            appendTensorBytesAsFp16(condEmb, outBuf)
            appendTensorBytesAsFp16(textEmb, outBuf)
            outBuf.rewind()
            OnnxTensor.createTensor(ortEnv, outBuf, outShape, OnnxJavaType.FLOAT16)
        } else {
            val totalFloats = (condSeq + textSeq) * hidden
            val outBuf = ByteBuffer.allocateDirect(totalFloats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            outBuf.put(extractFloatBuffer(condEmb))
            outBuf.put(extractFloatBuffer(textEmb))
            outBuf.rewind()
            OnnxTensor.createTensor(ortEnv, outBuf, outShape)
        }
    }

    private fun appendTensorBytesAsFp16(tensor: OnnxTensor, dst: ByteBuffer) {
        val info = tensor.info as TensorInfo
        if (info.type == OnnxJavaType.FLOAT16) {
            val src = tensor.byteBuffer.duplicate()
            src.rewind()
            dst.put(src)
        } else {
            val floats = extractFloatBuffer(tensor)
            while (floats.hasRemaining()) {
                dst.putShort(floatToHalf(floats.get()))
            }
        }
    }

    private fun extractFloatBuffer(tensor: OnnxTensor): FloatBuffer {
        val info = tensor.info as TensorInfo
        return if (info.type == OnnxJavaType.FLOAT) {
            tensor.floatBuffer.duplicate().apply { rewind() }
        } else {
            val flat = flattenFloats(tensor.value) ?: FloatArray(0)
            FloatBuffer.wrap(flat)
        }
    }

    private fun extractLastTokenLogits(logitsTensor: OnnxTensor): FloatArray {
        val info = logitsTensor.info as TensorInfo
        val shape = info.shape
        val seqLen = (shape.getOrNull(1) ?: 1L).toInt().coerceAtLeast(1)
        val vocabSize = (shape.lastOrNull() ?: 0L).toInt().coerceAtLeast(1)

        return if (info.type == OnnxJavaType.FLOAT16) {
            val bb = logitsTensor.byteBuffer.duplicate().order(ByteOrder.nativeOrder())
            val startElem = (seqLen - 1) * vocabSize
            bb.position(startElem * 2)
            FloatArray(vocabSize) { halfToFloat(bb.short) }
        } else {
            val fb = logitsTensor.floatBuffer.duplicate()
            val startElem = (seqLen - 1) * vocabSize
            fb.position(startElem)
            val arr = FloatArray(vocabSize)
            fb.get(arr)
            arr
        }
    }

    private fun selectNextTokenWithRepetitionPenalty(
        logits: FloatArray,
        generatedTokens: List<Long>,
        penalty: Float,
    ): Long {
        val seen = HashSet<Int>(generatedTokens.size)
        for (tok in generatedTokens) {
            if (tok in 0 until logits.size) seen.add(tok.toInt())
        }
        var bestIdx = 0
        var bestScore = Float.NEGATIVE_INFINITY
        for (i in logits.indices) {
            var score = logits[i]
            if (i in seen && penalty > 0f && penalty != 1.0f) {
                score = if (score < 0f) score * penalty else score / penalty
            }
            if (score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        return bestIdx.toLong()
    }

    private fun extractLongArray(tensor: OnnxTensor): LongArray {
        val info = tensor.info as TensorInfo
        return if (info.type == OnnxJavaType.INT64) {
            val lb = tensor.longBuffer.duplicate()
            lb.rewind()
            LongArray(lb.remaining()) { lb.get() }
        } else {
            LongArray(0)
        }
    }

    private fun extractKokoroStyleVector(tokenCount: Int): FloatArray {
        val raw = kokoroStyleFloats
        if (raw == null || raw.size < 256) return FloatArray(256)
        val numVectors = raw.size / 256
        val vectorIndex = tokenCount.coerceIn(0, numVectors - 1)
        return raw.copyOfRange(vectorIndex * 256, (vectorIndex + 1) * 256)
    }

    private fun extractFirstFloatArray(result: OrtSession.Result): FloatArray? {
        for (entry in result) {
            val flattened = flattenFloats(entry.value.value)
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
        sessions.values.forEach { session -> runCatching { session.close() } }
        sessions.clear()
        loadedPreset = null
        tokenizer = null
        kokoroStyleFloats = null
    }

    companion object {
        private const val START_SPEECH_TOKEN = 6561L
        private const val STOP_SPEECH_TOKEN = 6562L
        private const val SILENCE_TOKEN = 4299L
        private const val MAX_SPEECH_TOKENS = 256

        private fun halfToFloat(hbits: Short): Float {
            val bits = hbits.toInt() and 0xFFFF
            var mant = bits and 0x03FF
            var exp = bits and 0x7C00
            if (exp == 0x7C00) {
                exp = 0x3FC00
            } else if (exp != 0) {
                exp += 0x1C000
                if (mant == 0 && exp > 0x1C400) {
                    return java.lang.Float.intBitsToFloat(((bits and 0x8000) shl 16) or (exp shl 13) or 0x3FF)
                }
            } else if (mant != 0) {
                exp = 0x1C400
                do {
                    mant = mant shl 1
                    exp -= 0x400
                } while ((mant and 0x400) == 0)
                mant = mant and 0x3FF
            }
            return java.lang.Float.intBitsToFloat(((bits and 0x8000) shl 16) or ((exp or mant) shl 13))
        }

        private fun floatToHalf(value: Float): Short {
            val fbits = java.lang.Float.floatToIntBits(value)
            val sign = (fbits ushr 16) and 0x8000
            var valExp = (fbits and 0x7FFFFFFF) + 0x1000
            if (valExp >= 0x47800000) {
                return if ((fbits and 0x7FFFFFFF) >= 0x47800000) {
                    if (valExp < 0x7F800000) (sign or 0x7C00).toShort()
                    else (sign or 0x7C00 or ((fbits and 0x007FFFFF) ushr 13)).toShort()
                } else {
                    (sign or 0x7BFF).toShort()
                }
            }
            if (valExp >= 0x38800000) {
                return (sign or ((valExp - 0x38000000) ushr 13)).toShort()
            }
            if (valExp < 0x33000000) return sign.toShort()
            valExp = (fbits and 0x7FFFFFFF) ushr 23
            return (sign or (((fbits and 0x7FFFFF) or 0x800000) + (0x800000 ushr (valExp - 102)) ushr (126 - valExp))).toShort()
        }
    }
}
