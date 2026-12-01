package io.voxbunny.chatterbox.engine

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.SamplerConfig
import io.voxbunny.chatterbox.data.HardwareAccelerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class NpuLoadResult(
    val accelerator: HardwareAccelerator,
    val diagnosticNote: String,
    val modelPath: String,
)

data class NpuStreamMetrics(
    val tokenChunks: Int,
    val tokensPerSec: Float,
    val ttftMs: Long,
    val elapsedMs: Long,
)

/**
 * Native Android Google AI Edge LiteRT-LM engine targeting Google Tensor G6 NPU
 * with deterministic self-healing fallback to XNNPACK CPU.
 * Mobile GPU delegation (Backend.GPU) is deliberately never configured or invoked.
 */
class TensorNpuEngine(private val context: Context) {

    private val lifecycleMutex = Mutex()
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var activeAccelerator: HardwareAccelerator = HardwareAccelerator.IDLE
    private var loadedPath: String? = null

    val isLoaded: Boolean get() = engine != null
    val currentAccelerator: HardwareAccelerator get() = activeAccelerator

    suspend fun loadModel(
        modelPath: String,
        preferNpu: Boolean = true,
    ): NpuLoadResult = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            unloadLocked()
            runCatching { Engine.setNativeMinLogSeverity(LogSeverity.ERROR) }

            val cacheDir = context.cacheDir.absolutePath
            val nativeLibDir = context.applicationInfo.nativeLibraryDir

            if (preferNpu) {
                val npuAttempt = runCatching {
                    val npuConfig = EngineConfig(
                        modelPath = modelPath,
                        backend = Backend.NPU(nativeLibraryDir = nativeLibDir),
                        cacheDir = cacheDir,
                    )
                    val npuEngine = Engine(npuConfig)
                    try {
                        npuEngine.initialize()
                        npuEngine
                    } catch (t: Throwable) {
                        runCatching { npuEngine.close() }
                        throw t
                    }
                }

                if (npuAttempt.isSuccess) {
                    engine = npuAttempt.getOrThrow()
                    activeAccelerator = HardwareAccelerator.TENSOR_G6_NPU
                    loadedPath = modelPath
                    return@withLock NpuLoadResult(
                        accelerator = HardwareAccelerator.TENSOR_G6_NPU,
                        diagnosticNote = "Tensor G6 NPU dispatch active ($nativeLibDir) • GPU disabled",
                        modelPath = modelPath,
                    )
                }

                // Deterministic self-healing fallback to XNNPACK CPU (never GPU)
                val npuReason = npuAttempt.exceptionOrNull()?.message?.take(90) ?: "NPU AOT unavailable"
                val cpuConfig = EngineConfig(
                    modelPath = modelPath,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir,
                )
                val cpuEngine = Engine(cpuConfig)
                try {
                    cpuEngine.initialize()
                } catch (t: Throwable) {
                    runCatching { cpuEngine.close() }
                    throw IllegalStateException("LiteRT-LM init failed on both NPU ($npuReason) and CPU XNNPACK: ${t.message}", t)
                }
                engine = cpuEngine
                activeAccelerator = HardwareAccelerator.CPU_XNNPACK
                loadedPath = modelPath
                return@withLock NpuLoadResult(
                    accelerator = HardwareAccelerator.CPU_XNNPACK,
                    diagnosticNote = "Auto-healed to CPU XNNPACK (NPU fallback: $npuReason) • GPU disabled",
                    modelPath = modelPath,
                )
            } else {
                val cpuConfig = EngineConfig(
                    modelPath = modelPath,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir,
                )
                val cpuEngine = Engine(cpuConfig)
                try {
                    cpuEngine.initialize()
                } catch (t: Throwable) {
                    runCatching { cpuEngine.close() }
                    throw t
                }
                engine = cpuEngine
                activeAccelerator = HardwareAccelerator.CPU_XNNPACK
                loadedPath = modelPath
                return@withLock NpuLoadResult(
                    accelerator = HardwareAccelerator.CPU_XNNPACK,
                    diagnosticNote = "CPU XNNPACK active • GPU disabled",
                    modelPath = modelPath,
                )
            }
        }
    }

    suspend fun generateStream(
        prompt: String,
        temperature: Float = 0.70f,
        maxTokens: Int = 512,
        onToken: (String) -> Unit,
        onMetrics: (NpuStreamMetrics) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val activeEngine = lifecycleMutex.withLock { engine }
            ?: throw IllegalStateException("No LiteRT-LM model is currently loaded.")

        val convConfig = ConversationConfig(
            systemInstruction = Contents.of(
                "You are Vox Studio Silicon, a concise on-device pro-audio and technical assistant."
            ),
            samplerConfig = SamplerConfig(
                topK = 40,
                topP = 0.95,
                temperature = temperature.toDouble().coerceIn(0.05, 1.5),
            ),
        )

        val conv = lifecycleMutex.withLock {
            runCatching { conversation?.close() }
            activeEngine.createConversation(convConfig).also { conversation = it }
        }

        val startNs = System.nanoTime()
        var firstTokenNs = 0L
        var chunkCount = 0

        try {
            conv.sendMessageAsync(prompt).collect { messageChunk ->
                currentCoroutineContext().ensureActive()
                val text = messageChunk.toString()
                if (text.isNotEmpty()) {
                    val nowNs = System.nanoTime()
                    if (firstTokenNs == 0L) firstTokenNs = nowNs
                    chunkCount++
                    onToken(text)

                    val elapsedMs = ((nowNs - startNs) / 1_000_000L).coerceAtLeast(1L)
                    val decodeSec = if (firstTokenNs > 0L && nowNs > firstTokenNs) {
                        (nowNs - firstTokenNs) / 1_000_000_000f
                    } else {
                        elapsedMs / 1000f
                    }
                    val tokPerSec = if (decodeSec > 0.005f) chunkCount / decodeSec else 0f
                    val ttftMs = ((firstTokenNs - startNs) / 1_000_000L).coerceAtLeast(0L)
                    onMetrics(
                        NpuStreamMetrics(
                            tokenChunks = chunkCount,
                            tokensPerSec = tokPerSec,
                            ttftMs = ttftMs,
                            elapsedMs = elapsedMs,
                        )
                    )
                    if (chunkCount >= maxTokens) {
                        throw MaxTokensReachedSignal()
                    }
                }
            }
        } catch (_: MaxTokensReachedSignal) {
            // Reached user-configured maxTokens ceiling cleanly
        }
    }

    suspend fun unloadModel() = withContext(Dispatchers.IO) {
        lifecycleMutex.withLock {
            unloadLocked()
        }
    }

    private fun unloadLocked() {
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
        activeAccelerator = HardwareAccelerator.IDLE
        loadedPath = null
    }

    private class MaxTokensReachedSignal : RuntimeException()
}
