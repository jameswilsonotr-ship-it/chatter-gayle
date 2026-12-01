package io.voxbunny.chatterbox.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.voxbunny.chatterbox.audio.AudioDspProcessor
import io.voxbunny.chatterbox.audio.AudioInputManager
import io.voxbunny.chatterbox.audio.AudioPlayerAndExporter
import io.voxbunny.chatterbox.audio.PlaybackState
import io.voxbunny.chatterbox.audio.ReferenceVoiceClip
import io.voxbunny.chatterbox.audio.TextChunker
import io.voxbunny.chatterbox.data.DownloadProgress
import io.voxbunny.chatterbox.data.EngineMode
import io.voxbunny.chatterbox.data.HardwareAccelerator
import io.voxbunny.chatterbox.data.HuggingFaceRepository
import io.voxbunny.chatterbox.data.ModelPreset
import io.voxbunny.chatterbox.data.ModelPresetRegistry
import io.voxbunny.chatterbox.data.PreferencesRepository
import io.voxbunny.chatterbox.engine.HardwareTelemetryCollector
import io.voxbunny.chatterbox.engine.HardwareTelemetrySnapshot
import io.voxbunny.chatterbox.engine.LoadedModelHandle
import io.voxbunny.chatterbox.engine.OnnxTtsEngine
import io.voxbunny.chatterbox.engine.StudioEngineCoordinator
import io.voxbunny.chatterbox.engine.TensorNpuEngine
import io.voxbunny.chatterbox.engine.TtsSynthesisParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed interface StudioExecutionState {
    data object Idle : StudioExecutionState
    data class LoadingModel(val stage: String, val progress: Float, val download: DownloadProgress? = null) : StudioExecutionState
    data class RunningTts(val currentChunk: Int, val totalChunks: Int) : StudioExecutionState
    data class StreamingNpu(val tokensPerSec: Float, val ttftMs: Long, val chunksReceived: Int) : StudioExecutionState
    data class Error(val message: String) : StudioExecutionState
}

data class VoxStudioUiState(
    val selectedPreset: ModelPreset = ModelPresetRegistry.presets.first(),
    val customRepoId: String = "",
    val hfToken: String = "",
    val showHfTokenBar: Boolean = false,
    val selectedLanguage: String = "en",
    val selectedKokoroVoice: String = "af_heart",
    val promptText: String = "Welcome to Vox Studio. High-precision offline neural audio and Tensor NPU silicon running locally with zero GPU throttling.",
    val exaggeration: Float = 0.70f,
    val cfgWeight: Float = 0.50f,
    val npuTemperature: Float = 0.70f,
    val npuMaxTokens: Int = 512,
    val studioMasteringEnabled: Boolean = true,
    val referenceClip: ReferenceVoiceClip? = null,
    val isRecordingMic: Boolean = false,
    val micRmsLevel: Float = 0f,
    val loadedHandle: LoadedModelHandle? = null,
    val executionState: StudioExecutionState = StudioExecutionState.Idle,
    val telemetry: HardwareTelemetrySnapshot? = null,
    val statusLog: String = "STANDBY • Select a preset or tap Load to initialize silicon.",
    val progressFraction: Float = 0f,
    val activeRateLabel: String = "--",
    // TTS output state
    val renderedWaveformPeaks: List<Float> = emptyList(),
    val renderedWavBytes: ByteArray? = null,
    val renderedDurationSec: Float = 0f,
    val lastExportMessage: String? = null,
    val playbackState: PlaybackState = PlaybackState(),
    // NPU output state
    val npuOutputText: String = "",
    val npuTokensPerSec: Float = 0f,
    val npuTtftMs: Long = 0L,
) {
    val activeAccelerator: HardwareAccelerator
        get() = loadedHandle?.accelerator ?: HardwareAccelerator.IDLE

    val effectiveMode: EngineMode
        get() = loadedHandle?.effectiveMode ?: selectedPreset.mode

    val isBusy: Boolean
        get() = executionState is StudioExecutionState.LoadingModel ||
            executionState is StudioExecutionState.RunningTts ||
            executionState is StudioExecutionState.StreamingNpu

    val chunkCountPreview: Int
        get() = TextChunker.splitIntoChunks(promptText, TextChunker.DEFAULT_MAX_CHARS).size
}

class VoxStudioViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepo = PreferencesRepository(application)
    private val hfRepo = HuggingFaceRepository(application)
    private val telemetryCollector = HardwareTelemetryCollector(application)
    private val audioInputManager = AudioInputManager(application)
    private val audioPlayer = AudioPlayerAndExporter(application, viewModelScope)
    private val coordinator = StudioEngineCoordinator(
        hfRepository = hfRepo,
        onnxTtsEngine = OnnxTtsEngine(),
        tensorNpuEngine = TensorNpuEngine(application),
    )

    private val _uiState = MutableStateFlow(VoxStudioUiState())
    val uiState: StateFlow<VoxStudioUiState> = _uiState.asStateFlow()

    private var activeTaskJob: Job? = null
    private var recordingJob: Job? = null

    init {
        val defaultRef = audioInputManager.createDefaultReferenceClip()
        _uiState.update {
            it.copy(
                referenceClip = defaultRef,
                telemetry = telemetryCollector.snapshot(),
            )
        }

        // Load persisted preferences once on startup
        viewModelScope.launch {
            val saved = prefsRepo.preferencesFlow.first()
            val preset = ModelPresetRegistry.byId(saved.lastPresetId)
            _uiState.update {
                it.copy(
                    hfToken = saved.hfToken,
                    selectedPreset = preset,
                    customRepoId = saved.customRepoId,
                    studioMasteringEnabled = saved.studioMasteringEnabled,
                    selectedLanguage = saved.selectedLanguage,
                    selectedKokoroVoice = saved.selectedKokoroVoice,
                )
            }
        }

        // Mirror AudioTrack playback state
        viewModelScope.launch {
            audioPlayer.playbackState.collect { pb ->
                _uiState.update { it.copy(playbackState = pb) }
            }
        }

        // Poll real Android thermal & heap telemetry every 2 seconds
        viewModelScope.launch {
            while (isActive) {
                val snap = telemetryCollector.snapshot()
                _uiState.update { it.copy(telemetry = snap) }
                delay(2000L)
            }
        }
    }

    fun selectPreset(preset: ModelPreset) {
        val current = _uiState.value
        if (current.selectedPreset.id == preset.id) return

        // Strict One-Model-At-A-Time Lifecycle: immediately cancel & unload previous model on switch
        activeTaskJob?.cancel()
        activeTaskJob = null
        audioPlayer.stop()

        _uiState.update {
            it.copy(
                selectedPreset = preset,
                loadedHandle = null,
                executionState = StudioExecutionState.Idle,
                progressFraction = 0f,
                activeRateLabel = "--",
                statusLog = "PURGED • Switched to ${preset.shortLabel}. Tap primary button to load.",
                lastExportMessage = null,
            )
        }

        viewModelScope.launch {
            prefsRepo.saveLastPreset(preset.id)
            coordinator.unloadAll()
            _uiState.update { it.copy(telemetry = telemetryCollector.snapshot()) }
        }
    }

    fun updateCustomRepoId(repo: String) {
        _uiState.update { it.copy(customRepoId = repo) }
        viewModelScope.launch { prefsRepo.saveCustomRepoId(repo) }
    }

    fun toggleHfTokenBar() {
        _uiState.update { it.copy(showHfTokenBar = !it.showHfTokenBar) }
    }

    fun saveHfToken(token: String) {
        val clean = token.trim()
        _uiState.update {
            it.copy(
                hfToken = clean,
                showHfTokenBar = false,
                statusLog = if (clean.isEmpty()) "HF Token cleared (public ungated mode)." else "HF Token saved locally.",
            )
        }
        viewModelScope.launch { prefsRepo.saveHfToken(clean) }
    }

    fun selectLanguage(code: String) {
        _uiState.update { it.copy(selectedLanguage = code) }
        viewModelScope.launch { prefsRepo.saveLanguage(code) }
    }

    fun selectKokoroVoice(voice: String) {
        _uiState.update { it.copy(selectedKokoroVoice = voice) }
        viewModelScope.launch { prefsRepo.saveKokoroVoice(voice) }
    }

    fun updatePromptText(text: String) {
        _uiState.update { it.copy(promptText = text) }
    }

    fun insertParalinguisticTag(tag: String) {
        val current = _uiState.value.promptText
        val separator = if (current.isEmpty() || current.endsWith(" ")) "" else " "
        _uiState.update { it.copy(promptText = "$current$separator$tag ") }
    }

    fun updateExaggeration(value: Float) {
        _uiState.update { it.copy(exaggeration = value.coerceIn(0.1f, 1.5f)) }
    }

    fun updateCfgWeight(value: Float) {
        _uiState.update { it.copy(cfgWeight = value.coerceIn(0.1f, 1.0f)) }
    }

    fun updateNpuTemperature(value: Float) {
        _uiState.update { it.copy(npuTemperature = value.coerceIn(0.1f, 1.4f)) }
    }

    fun updateNpuMaxTokens(value: Int) {
        _uiState.update { it.copy(npuMaxTokens = value.coerceIn(64, 2048)) }
    }

    fun toggleStudioMastering(enabled: Boolean) {
        _uiState.update { it.copy(studioMasteringEnabled = enabled) }
        viewModelScope.launch { prefsRepo.saveMasteringEnabled(enabled) }
    }

    fun unloadActiveModel() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        audioPlayer.stop()
        viewModelScope.launch {
            val msg = coordinator.unloadAll()
            _uiState.update {
                it.copy(
                    loadedHandle = null,
                    executionState = StudioExecutionState.Idle,
                    progressFraction = 0f,
                    activeRateLabel = "--",
                    statusLog = "UNLOADED • $msg",
                    telemetry = telemetryCollector.snapshot(),
                )
            }
        }
    }

    fun loadSelectedPresetOnly() {
        if (_uiState.value.isBusy) return
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            ensureModelLoaded()
        }
    }

    fun abortActiveTask() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        _uiState.update {
            it.copy(
                executionState = StudioExecutionState.Idle,
                statusLog = "ABORTED • Active execution cancelled.",
            )
        }
    }

    fun runPrimaryAction() {
        val state = _uiState.value
        if (state.isBusy) {
            abortActiveTask()
            return
        }
        if (state.promptText.isBlank()) {
            _uiState.update {
                it.copy(
                    executionState = StudioExecutionState.Error("Enter a prompt or synthesis script first."),
                    statusLog = "ERR • Empty input prompt.",
                )
            }
            return
        }

        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            val handle = ensureModelLoaded() ?: return@launch
            if (handle.effectiveMode == EngineMode.NPU_LITERT_LM) {
                executeNpuInference()
            } else {
                executeTtsSynthesis()
            }
        }
    }

    private suspend fun ensureModelLoaded(): LoadedModelHandle? {
        val state = _uiState.value
        val existing = state.loadedHandle
        val targetRepo = if (state.selectedPreset.isCustom) state.customRepoId.trim() else state.selectedPreset.repoId
        if (existing != null && existing.presetId == state.selectedPreset.id &&
            (!state.selectedPreset.isCustom || existing.resolvedRepoId.equals(targetRepo, ignoreCase = true))
        ) {
            return existing
        }

        return try {
            val handle = coordinator.loadPreset(
                preset = state.selectedPreset,
                customRepoId = state.customRepoId,
                selectedVoice = state.selectedKokoroVoice,
                hfToken = state.hfToken,
                onStageUpdate = { stage, frac ->
                    _uiState.update {
                        it.copy(
                            executionState = StudioExecutionState.LoadingModel(stage, frac),
                            progressFraction = frac,
                            statusLog = stage,
                        )
                    }
                },
                onDownloadProgress = { dl ->
                    val mbDone = dl.downloadedBytes / (1024f * 1024f)
                    val mbTotal = if (dl.totalBytes > 0) dl.totalBytes / (1024f * 1024f) else 0f
                    val dlStr = if (mbTotal > 0f) {
                        "DL [${dl.fileIndex}/${dl.totalFiles}] ${dl.fileName.substringAfterLast('/')}: %.1f/%.1f MB (%.1f MB/s)".format(mbDone, mbTotal, dl.speedMBps)
                    } else {
                        "DL [${dl.fileIndex}/${dl.totalFiles}] ${dl.fileName.substringAfterLast('/')}: %.1f MB".format(mbDone)
                    }
                    val overall = (0.18f + dl.fraction * 0.70f).coerceIn(0.18f, 0.88f)
                    _uiState.update {
                        it.copy(
                            executionState = StudioExecutionState.LoadingModel(dlStr, overall, dl),
                            progressFraction = overall,
                            statusLog = dlStr,
                        )
                    }
                },
            )
            _uiState.update {
                it.copy(
                    loadedHandle = handle,
                    executionState = StudioExecutionState.Idle,
                    progressFraction = 1.0f,
                    statusLog = "ONLINE • ${handle.diagnosticNote}",
                    telemetry = telemetryCollector.snapshot(),
                )
            }
            handle
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "Model loading failed."
            _uiState.update {
                it.copy(
                    loadedHandle = null,
                    executionState = StudioExecutionState.Error(msg),
                    progressFraction = 0f,
                    statusLog = "ERR • $msg",
                )
            }
            null
        }
    }

    private suspend fun executeTtsSynthesis() {
        val state = _uiState.value
        val refClip = state.referenceClip ?: audioInputManager.createDefaultReferenceClip()
        try {
            val result = coordinator.onnxTtsEngine.synthesize(
                params = TtsSynthesisParams(
                    text = state.promptText,
                    referenceClip = refClip,
                    exaggeration = state.exaggeration,
                    cfgWeight = state.cfgWeight,
                    temperature = 0.75f,
                    repetitionPenalty = 1.15f,
                    languageCode = state.selectedLanguage,
                    kokoroVoice = state.selectedKokoroVoice,
                    applyMastering = state.studioMasteringEnabled,
                ),
                onChunkProgress = { idx, total ->
                    val frac = idx.toFloat() / total.coerceAtLeast(1).toFloat()
                    _uiState.update {
                        it.copy(
                            executionState = StudioExecutionState.RunningTts(idx, total),
                            progressFraction = frac,
                            statusLog = "SYNTH • Chunk $idx/$total (≤120ch + 40ms cosine stitch)...",
                        )
                    }
                },
            )

            val peaks = AudioDspProcessor.computeWaveformPeaks(result.samples24kMono, barCount = 68)
            audioPlayer.loadAudio(result.samples24kMono)
            val duration = result.samples24kMono.size.toFloat() / AudioDspProcessor.TARGET_SAMPLE_RATE.toFloat()

            _uiState.update {
                it.copy(
                    executionState = StudioExecutionState.Idle,
                    progressFraction = 1f,
                    renderedWaveformPeaks = peaks,
                    renderedWavBytes = result.wavBytes,
                    renderedDurationSec = duration,
                    activeRateLabel = "RTF %.2fx".format(result.rtf),
                    statusLog = "DONE • ${result.diagnosticNote} • %.2fs PCM".format(duration),
                    lastExportMessage = null,
                    telemetry = telemetryCollector.snapshot(),
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "ONNX TTS synthesis failed."
            _uiState.update {
                it.copy(
                    executionState = StudioExecutionState.Error(msg),
                    statusLog = "ERR • $msg",
                )
            }
        }
    }

    private suspend fun executeNpuInference() {
        val state = _uiState.value
        _uiState.update {
            it.copy(
                npuOutputText = "",
                npuTokensPerSec = 0f,
                npuTtftMs = 0L,
                executionState = StudioExecutionState.StreamingNpu(0f, 0L, 0),
                progressFraction = 0.15f,
                statusLog = "PREFILL • Dispatching prompt to ${state.activeAccelerator.badge}...",
            )
        }

        try {
            val accText = StringBuilder()
            coordinator.tensorNpuEngine.generateStream(
                prompt = state.promptText,
                temperature = state.npuTemperature,
                maxTokens = state.npuMaxTokens,
                onToken = { chunk ->
                    accText.append(chunk)
                    _uiState.update { it.copy(npuOutputText = accText.toString()) }
                },
                onMetrics = { metrics ->
                    val frac = (metrics.tokenChunks.toFloat() / state.npuMaxTokens.toFloat()).coerceIn(0.15f, 0.99f)
                    _uiState.update {
                        it.copy(
                            executionState = StudioExecutionState.StreamingNpu(
                                tokensPerSec = metrics.tokensPerSec,
                                ttftMs = metrics.ttftMs,
                                chunksReceived = metrics.tokenChunks,
                            ),
                            npuTokensPerSec = metrics.tokensPerSec,
                            npuTtftMs = metrics.ttftMs,
                            progressFraction = frac,
                            activeRateLabel = "%.1f tok/s".format(metrics.tokensPerSec),
                            statusLog = "DECODE • %.1f tok/s • TTFT %dms • %d chunks".format(
                                metrics.tokensPerSec,
                                metrics.ttftMs,
                                metrics.tokenChunks,
                            ),
                        )
                    }
                },
            )
            _uiState.update {
                it.copy(
                    executionState = StudioExecutionState.Idle,
                    progressFraction = 1f,
                    statusLog = "DONE • %.1f tok/s • TTFT %dms on %s".format(
                        it.npuTokensPerSec,
                        it.npuTtftMs,
                        it.activeAccelerator.badge,
                    ),
                    telemetry = telemetryCollector.snapshot(),
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val msg = t.message ?: "LiteRT-LM inference failed."
            _uiState.update {
                it.copy(
                    executionState = StudioExecutionState.Error(msg),
                    statusLog = "ERR • $msg",
                )
            }
        }
    }

    fun importReferenceAudio(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(statusLog = "RESAMPLE • Decoding & converting to 24 kHz mono RIFF WAV...") }
            runCatching { audioInputManager.importAndResampleAudio(uri) }
                .onSuccess { clip ->
                    _uiState.update {
                        it.copy(
                            referenceClip = clip,
                            statusLog = "REF READY • ${clip.displayName} (%.1fs • 24kHz mono)".format(clip.durationSec),
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(statusLog = "ERR • Audio import failed: ${err.message}")
                    }
                }
        }
    }

    fun toggleMicRecording() {
        if (_uiState.value.isRecordingMic) {
            audioInputManager.stopRecording()
            return
        }
        recordingJob?.cancel()
        recordingJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isRecordingMic = true,
                    micRmsLevel = 0f,
                    statusLog = "REC • Capturing 24 kHz mono reference voice (max 15s)...",
                )
            }
            runCatching {
                audioInputManager.recordMicrophone24k(
                    maxDurationSeconds = 15,
                    onLevelUpdate = { rms -> _uiState.update { it.copy(micRmsLevel = rms) } },
                )
            }.onSuccess { clip ->
                _uiState.update {
                    it.copy(
                        isRecordingMic = false,
                        micRmsLevel = 0f,
                        referenceClip = clip,
                        statusLog = "REF CAPTURED • %.1fs • 24 kHz 16-bit mono WAV".format(clip.durationSec),
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isRecordingMic = false,
                        micRmsLevel = 0f,
                        statusLog = "ERR • Mic capture failed: ${err.message}",
                    )
                }
            }
        }
    }

    fun onMicPermissionDenied(message: String) {
        _uiState.update { it.copy(statusLog = message) }
    }

    fun resetReferenceClip() {
        val defaultRef = audioInputManager.createDefaultReferenceClip()
        _uiState.update {
            it.copy(
                referenceClip = defaultRef,
                statusLog = "REF RESET • Using Default Studio Ref (3.0s • 24 kHz).",
            )
        }
    }

    fun togglePlayback() {
        audioPlayer.togglePlayPause()
    }

    fun seekPlayback(fraction: Float) {
        audioPlayer.seekTo(fraction)
    }

    fun exportRenderedWav() {
        val wav = _uiState.value.renderedWavBytes ?: return
        viewModelScope.launch {
            runCatching { audioPlayer.exportWavToDownloads(wav) }
                .onSuccess { savedPath ->
                    _uiState.update {
                        it.copy(
                            lastExportMessage = "Saved: $savedPath",
                            statusLog = "EXPORT OK • $savedPath",
                        )
                    }
                }
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            lastExportMessage = "Export failed: ${err.message}",
                            statusLog = "ERR • WAV export failed: ${err.message}",
                        )
                    }
                }
        }
    }

    fun buildShareIntent(onReady: (Intent) -> Unit) {
        val wav = _uiState.value.renderedWavBytes ?: return
        viewModelScope.launch {
            runCatching { audioPlayer.createShareIntent(wav) }
                .onSuccess(onReady)
                .onFailure { err ->
                    _uiState.update { it.copy(statusLog = "ERR • Share failed: ${err.message}") }
                }
        }
    }

    fun clearNpuOutput() {
        _uiState.update { it.copy(npuOutputText = "", npuTokensPerSec = 0f, npuTtftMs = 0L) }
    }

    override fun onCleared() {
        super.onCleared()
        activeTaskJob?.cancel()
        recordingJob?.cancel()
        audioInputManager.stopRecording()
        audioPlayer.release()
    }
}
