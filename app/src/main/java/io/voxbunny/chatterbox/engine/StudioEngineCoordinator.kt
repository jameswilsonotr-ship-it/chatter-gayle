package io.voxbunny.chatterbox.engine

import io.voxbunny.chatterbox.data.DownloadProgress
import io.voxbunny.chatterbox.data.EngineMode
import io.voxbunny.chatterbox.data.HardwareAccelerator
import io.voxbunny.chatterbox.data.HuggingFaceRepository
import io.voxbunny.chatterbox.data.ModelPreset
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class LoadedModelHandle(
    val presetId: String,
    val resolvedRepoId: String,
    val effectiveMode: EngineMode,
    val accelerator: HardwareAccelerator,
    val diagnosticNote: String,
)

/**
 * Enforces strict One-Model-At-A-Time RAM & NPU SRAM lifecycle across both engines.
 * Deterministically releases all active ONNX sessions and LiteRT-LM Engine/Conversation
 * instances before probing, downloading, or loading the next preset.
 */
class StudioEngineCoordinator(
    private val hfRepository: HuggingFaceRepository,
    val onnxTtsEngine: OnnxTtsEngine,
    val tensorNpuEngine: TensorNpuEngine,
) {
    private val coordinatorMutex = Mutex()

    @Volatile
    var activeHandle: LoadedModelHandle? = null
        private set

    suspend fun unloadAll(): String = coordinatorMutex.withLock {
        unloadAllLocked()
        "All ONNX sessions & LiteRT-LM NPU/CPU buffers purged."
    }

    private suspend fun unloadAllLocked() {
        onnxTtsEngine.unload()
        tensorNpuEngine.unloadModel()
        activeHandle = null
        System.gc()
    }

    suspend fun loadPreset(
        preset: ModelPreset,
        customRepoId: String,
        selectedVoice: String,
        hfToken: String,
        onStageUpdate: (String, Float) -> Unit,
        onDownloadProgress: (DownloadProgress) -> Unit,
    ): LoadedModelHandle = coordinatorMutex.withLock {
        // 1. Strict One-Model-At-A-Time deterministic teardown first
        onStageUpdate("Purging previous RAM / NPU buffers...", 0.04f)
        unloadAllLocked()

        // 2. Self-healing Hugging Face sibling probe
        val targetRepoLabel = if (preset.isCustom) customRepoId.trim() else preset.repoId
        onStageUpdate("Probing HF API: $targetRepoLabel...", 0.12f)
        val plan = hfRepository.probeRepo(
            preset = preset,
            customRepoId = customRepoId,
            selectedVoice = selectedVoice,
            hfToken = hfToken,
        )

        // 3. Resumable streaming download (zero auth headers for ungated public repos)
        onStageUpdate("Syncing ${plan.filesToDownload.size} artifact(s) from ${plan.resolvedRepoId}...", 0.20f)
        val localFiles = hfRepository.downloadFiles(
            repoId = plan.resolvedRepoId,
            files = plan.filesToDownload,
            hfToken = hfToken,
            onProgress = onDownloadProgress,
        )

        // 4. Initialize exact native silicon engine (ZERO mobile GPU delegation)
        onStageUpdate("Initializing ${if (plan.detectedMode == EngineMode.NPU_LITERT_LM) "LiteRT-LM Silicon" else "ONNX CPU SIMD"}...", 0.90f)
        val handle = if (plan.detectedMode == EngineMode.NPU_LITERT_LM) {
            val litertFile = localFiles.firstOrNull {
                it.name.endsWith(".litertlm", true) || it.name.endsWith(".task", true)
            } ?: throw IllegalStateException("Downloaded bundle did not contain a .litertlm file.")
            val res = tensorNpuEngine.loadModel(
                modelPath = litertFile.absolutePath,
                preferNpu = preset.preferNpu,
            )
            LoadedModelHandle(
                presetId = preset.id,
                resolvedRepoId = plan.resolvedRepoId,
                effectiveMode = EngineMode.NPU_LITERT_LM,
                accelerator = res.accelerator,
                diagnosticNote = "${plan.diagnosticNote} | ${res.diagnosticNote}",
            )
        } else {
            val res = onnxTtsEngine.loadModelFiles(preset = preset, files = localFiles)
            LoadedModelHandle(
                presetId = preset.id,
                resolvedRepoId = plan.resolvedRepoId,
                effectiveMode = EngineMode.TTS_ONNX,
                accelerator = res.accelerator,
                diagnosticNote = "${plan.diagnosticNote} | ${res.diagnosticNote}",
            )
        }

        activeHandle = handle
        onStageUpdate("Ready on ${handle.accelerator.badge}", 1.0f)
        handle
    }
}
