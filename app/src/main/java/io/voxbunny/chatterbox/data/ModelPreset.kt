package io.voxbunny.chatterbox.data

enum class EngineMode {
    TTS_ONNX,
    NPU_LITERT_LM,
}

enum class HardwareAccelerator(val badge: String) {
    IDLE("[STANDBY]"),
    TENSOR_G6_NPU("[TENSOR G6 NPU]"),
    CPU_XNNPACK("[CPU XNNPACK]"),
    ONNX_CPU_SIMD("[ONNX SIMD]"),
}

enum class TtsArchitecture {
    CHATTERBOX_MULTI_COMPONENT,
    CHATTERBOX_SINGLE_FILE,
    KOKORO_82M,
    GENERIC_ONNX,
}

data class PerModuleDtypeMap(
    val embedTokens: String = "fp32",
    val speechEncoder: String = "fp32",
    val languageModel: String = "fp16",
    val conditionalDecoder: String = "fp32",
) {
    fun toSummary(): String =
        "emb:$embedTokens • enc:$speechEncoder • lm:$languageModel • dec:$conditionalDecoder"
}

data class ModelPreset(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val repoId: String,
    val fallbackRepoId: String? = null,
    val mode: EngineMode,
    val ttsArchitecture: TtsArchitecture? = null,
    val dtypeMap: PerModuleDtypeMap? = null,
    val preferredArtifact: String? = null,
    val preferNpu: Boolean = false,
    val supportsLanguages: Boolean = false,
    val supportsVoices: Boolean = false,
    val supportsParalinguistics: Boolean = false,
    val isCustom: Boolean = false,
    val notes: String = "",
)

object ModelPresetRegistry {
    const val CUSTOM_PRESET_ID = "custom_hf_repo"

    val kokoroVoices: List<String> = listOf("af_heart", "af_bella", "am_adam", "bf_emma")

    val multilingualLanguages: List<Pair<String, String>> = listOf(
        "en" to "English",
        "es" to "Spanish",
        "fr" to "French",
        "de" to "German",
        "it" to "Italian",
        "pt" to "Portuguese",
        "pl" to "Polish",
        "nl" to "Dutch",
        "sv" to "Swedish",
        "da" to "Danish",
        "fi" to "Finnish",
        "no" to "Norwegian",
        "el" to "Greek",
        "tr" to "Turkish",
        "ru" to "Russian",
        "ar" to "Arabic",
        "he" to "Hebrew",
        "hi" to "Hindi",
        "zh" to "Chinese",
        "ja" to "Japanese",
        "ko" to "Korean",
        "ms" to "Malay",
        "sw" to "Swahili",
    )

    val paralinguisticTags: List<String> = listOf("[laugh]", "[chuckle]", "[sigh]")

    val presets: List<ModelPreset> = listOf(
        ModelPreset(
            id = "chatterbox_marmalade_fp16",
            displayName = "[TTS] Chatterbox Marmalade Gold (FP16 Studio • CPU SIMD)",
            shortLabel = "Chatterbox Gold FP16",
            repoId = "onnx-community/chatterbox-ONNX",
            mode = EngineMode.TTS_ONNX,
            ttsArchitecture = TtsArchitecture.CHATTERBOX_MULTI_COMPONENT,
            dtypeMap = PerModuleDtypeMap(
                embedTokens = "fp32",
                speechEncoder = "fp32",
                languageModel = "fp16",
                conditionalDecoder = "fp32",
            ),
            notes = "4-component per-module dtype map • 120-char chunking + 40ms cosine crossfade",
        ),
        ModelPreset(
            id = "chatterbox_fast_q4",
            displayName = "[TTS] Chatterbox Fast Mobile (Q4 • CPU SIMD)",
            shortLabel = "Chatterbox Fast Q4",
            repoId = "onnx-community/chatterbox-ONNX",
            mode = EngineMode.TTS_ONNX,
            ttsArchitecture = TtsArchitecture.CHATTERBOX_MULTI_COMPONENT,
            dtypeMap = PerModuleDtypeMap(
                embedTokens = "fp32",
                speechEncoder = "fp32",
                languageModel = "q4",
                conditionalDecoder = "fp32",
            ),
            notes = "Q4 quantized language_model with FP32 acoustic encoder/decoder",
        ),
        ModelPreset(
            id = "chatterbox_multilingual_q4",
            displayName = "[TTS] Chatterbox Multilingual Q4 (23 Languages • 4-Component CPU SIMD)",
            shortLabel = "Chatterbox Multi Q4",
            repoId = "ipsilondev/chatterbox-multilingual-ONNX-q4",
            fallbackRepoId = "onnx-community/chatterbox-multilingual-ONNX",
            mode = EngineMode.TTS_ONNX,
            ttsArchitecture = TtsArchitecture.CHATTERBOX_MULTI_COMPONENT,
            dtypeMap = PerModuleDtypeMap(
                embedTokens = "fp32",
                speechEncoder = "fp32",
                languageModel = "q4",
                conditionalDecoder = "fp32",
            ),
            supportsLanguages = true,
            notes = "790 MB 4-component Q4 ONNX • 23 languages • auto-fallback repo probe",
        ),
        ModelPreset(
            id = "chatterbox_turbo_350m",
            displayName = "[TTS] Chatterbox Turbo 350M (FP16 Paralinguistic • CPU SIMD)",
            shortLabel = "Chatterbox Turbo 350M",
            repoId = "ResembleAI/chatterbox-turbo-ONNX",
            mode = EngineMode.TTS_ONNX,
            ttsArchitecture = TtsArchitecture.CHATTERBOX_MULTI_COMPONENT,
            dtypeMap = PerModuleDtypeMap(
                embedTokens = "fp32",
                speechEncoder = "fp32",
                languageModel = "fp16",
                conditionalDecoder = "fp32",
            ),
            supportsParalinguistics = true,
            notes = "Supports [laugh], [chuckle], [sigh] expressive tags on CPU SIMD",
        ),
        ModelPreset(
            id = "kokoro_82m_fp32",
            displayName = "[TTS] Kokoro-82M v1.0 (FP32 Studio • CPU SIMD)",
            shortLabel = "Kokoro-82M FP32",
            repoId = "onnx-community/Kokoro-82M-v1.0-ONNX",
            mode = EngineMode.TTS_ONNX,
            ttsArchitecture = TtsArchitecture.KOKORO_82M,
            preferredArtifact = "onnx/model.onnx",
            supportsVoices = true,
            notes = "Crystal-clear 82M FP32 neural voice synthesis • CPU SIMD",
        ),
        ModelPreset(
            id = "gemma3_1b_tensor_g6_npu",
            displayName = "[NPU] Gemma 3 1B-IT Tensor G6 INT8 AOT (Pixel 11 Pro NPU • Ungated)",
            shortLabel = "Gemma 3 1B Tensor G6",
            repoId = "litert-community/Gemma3-1B-IT-Tensor-NPU",
            mode = EngineMode.NPU_LITERT_LM,
            preferredArtifact = "Gemma3-1B-IT_int8_aot_ekv4096_G6.litertlm",
            preferNpu = true,
            notes = "Tensor G6 INT8 AOT LiteRT-LM • auto-fallback to XNNPACK CPU",
        ),
        ModelPreset(
            id = "gemma4_e4b_litert",
            displayName = "[NPU] Gemma 4 E4B Multimodal (Apache 2.0 Ungated • LiteRT-LM XNNPACK)",
            shortLabel = "Gemma 4 E4B LiteRT",
            repoId = "litert-community/gemma-4-E4B-it-litert-lm",
            mode = EngineMode.NPU_LITERT_LM,
            preferredArtifact = "gemma-4-E4B-it.litertlm",
            preferNpu = true,
            notes = "Apache 2.0 ungated .litertlm • NPU -> XNNPACK CPU (zero GPU)",
        ),
        ModelPreset(
            id = "qwen25_15b_litert",
            displayName = "[NPU] Qwen 2.5 1.5B Instruct (Ungated • LiteRT-LM XNNPACK)",
            shortLabel = "Qwen 2.5 1.5B LiteRT",
            repoId = "litert-community/Qwen2.5-1.5B-Instruct",
            mode = EngineMode.NPU_LITERT_LM,
            preferredArtifact = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            preferNpu = true,
            notes = "Ungated Q8 multi-prefill .litertlm • NPU -> XNNPACK CPU",
        ),
        ModelPreset(
            id = CUSTOM_PRESET_ID,
            displayName = "Custom Hugging Face Repo ID...",
            shortLabel = "Custom HF Repo",
            repoId = "",
            mode = EngineMode.TTS_ONNX,
            ttsArchitecture = TtsArchitecture.GENERIC_ONNX,
            preferNpu = true,
            isCustom = true,
            notes = "Self-healing Hugging Face API probe for any public .onnx or .litertlm repo",
        ),
    )

    fun byId(id: String): ModelPreset = presets.firstOrNull { it.id == id } ?: presets.first()
}
