package io.voxbunny.chatterbox.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class ProbedRepoPlan(
    val resolvedRepoId: String,
    val detectedMode: EngineMode,
    val filesToDownload: List<String>,
    val diagnosticNote: String,
)

data class DownloadProgress(
    val fileName: String,
    val fileIndex: Int,
    val totalFiles: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedMBps: Float,
) {
    val fraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

class HuggingFaceRepository(private val context: Context) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun modelDirForRepo(repoId: String): File {
        val safe = repoId.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(File(context.filesDir, "models"), safe).apply { mkdirs() }
    }

    fun getCachedFiles(repoId: String): List<File> {
        val dir = modelDirForRepo(repoId)
        if (!dir.exists()) return emptyList()
        return dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.toList()
    }

    suspend fun probeRepo(
        preset: ModelPreset,
        customRepoId: String = "",
        selectedVoice: String = "af_heart",
        hfToken: String = "",
    ): ProbedRepoPlan = withContext(Dispatchers.IO) {
        val primaryRepo = if (preset.isCustom) customRepoId.trim() else preset.repoId
        require(primaryRepo.contains("/") && primaryRepo.length >= 3) {
            "Enter a valid Hugging Face repo ID in username/repo format."
        }

        val probePrimary = runCatching { fetchRepoSiblings(primaryRepo, hfToken) }
        val (resolvedRepo, siblings, usedFallback) = when {
            probePrimary.isSuccess -> Triple(primaryRepo, probePrimary.getOrThrow(), false)
            !preset.fallbackRepoId.isNullOrBlank() -> {
                val fb = fetchRepoSiblings(preset.fallbackRepoId, hfToken)
                Triple(preset.fallbackRepoId, fb, true)
            }
            else -> throw probePrimary.exceptionOrNull()
                ?: IllegalStateException("Failed to probe Hugging Face repository: $primaryRepo")
        }

        val litertFiles = siblings.filter { it.endsWith(".litertlm", ignoreCase = true) || it.endsWith(".task", ignoreCase = true) }
        val onnxFiles = siblings.filter { it.endsWith(".onnx", ignoreCase = true) }

        val detectedMode = when {
            !preset.isCustom -> preset.mode
            litertFiles.isNotEmpty() -> EngineMode.NPU_LITERT_LM
            onnxFiles.isNotEmpty() -> EngineMode.TTS_ONNX
            else -> throw IllegalStateException("No .onnx or .litertlm artifacts found in $resolvedRepo")
        }

        val selectedFiles = mutableListOf<String>()
        val noteBuilder = StringBuilder()
        if (usedFallback) {
            noteBuilder.append("Fallback repo active ($resolvedRepo). ")
        }

        if (detectedMode == EngineMode.NPU_LITERT_LM) {
            val target = resolveLitertArtifact(litertFiles, preset.preferredArtifact)
                ?: throw IllegalStateException("No .litertlm bundle found in $resolvedRepo")
            selectedFiles += target
            noteBuilder.append("Resolved LiteRT-LM artifact: $target")
        } else {
            val resolvedOnnx = resolveOnnxArtifacts(
                siblings = siblings,
                onnxFiles = onnxFiles,
                preset = preset,
                selectedVoice = selectedVoice,
            )
            if (resolvedOnnx.isEmpty()) {
                throw IllegalStateException("No loadable .onnx files discovered in $resolvedRepo")
            }
            selectedFiles += resolvedOnnx
            noteBuilder.append("Mapped ${resolvedOnnx.size} artifact(s) with zero-404 sibling probe")
        }

        ProbedRepoPlan(
            resolvedRepoId = resolvedRepo,
            detectedMode = detectedMode,
            filesToDownload = selectedFiles.distinct(),
            diagnosticNote = noteBuilder.toString(),
        )
    }

    private fun resolveLitertArtifact(litertFiles: List<String>, preferred: String?): String? {
        if (litertFiles.isEmpty()) return null
        if (!preferred.isNullOrBlank()) {
            litertFiles.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
            litertFiles.firstOrNull { it.endsWith("/$preferred", ignoreCase = true) }?.let { return it }
        }
        return litertFiles.firstOrNull { it.contains("G6", ignoreCase = true) && it.endsWith(".litertlm", true) }
            ?: litertFiles.firstOrNull { it.endsWith(".litertlm", true) }
            ?: litertFiles.first()
    }

    private fun resolveOnnxArtifacts(
        siblings: List<String>,
        onnxFiles: List<String>,
        preset: ModelPreset,
        selectedVoice: String,
    ): List<String> {
        val result = mutableListOf<String>()
        val siblingSet = siblings.toSet()

        fun addWithExternalData(onnxPath: String) {
            result += onnxPath
            val exactData = "${onnxPath}_data"
            if (exactData in siblingSet) result += exactData
            siblings.filter { it.startsWith("${onnxPath}_data_") }.forEach { result += it }
        }

        when (preset.ttsArchitecture) {
            TtsArchitecture.CHATTERBOX_MULTI_COMPONENT -> {
                val map = preset.dtypeMap ?: PerModuleDtypeMap()
                val components = listOf(
                    "embed_tokens" to map.embedTokens,
                    "speech_encoder" to map.speechEncoder,
                    "language_model" to map.languageModel,
                    "conditional_decoder" to map.conditionalDecoder,
                )
                for ((component, dtype) in components) {
                    val matched = findBestComponentOnnx(onnxFiles, component, dtype)
                    if (matched != null) {
                        addWithExternalData(matched)
                    }
                }
            }
            TtsArchitecture.KOKORO_82M -> {
                val kokoroModel = onnxFiles.firstOrNull { it.equals("onnx/model.onnx", true) }
                    ?: onnxFiles.firstOrNull { it.endsWith("model.onnx", true) }
                    ?: onnxFiles.firstOrNull()
                if (kokoroModel != null) addWithExternalData(kokoroModel)
                val voiceFile = siblings.firstOrNull {
                    it.equals("voices/$selectedVoice.bin", true) || it.endsWith("/$selectedVoice.bin", true)
                } ?: siblings.firstOrNull { it.startsWith("voices/") && it.endsWith(".bin") }
                if (voiceFile != null) result += voiceFile
            }
            TtsArchitecture.CHATTERBOX_SINGLE_FILE,
            TtsArchitecture.GENERIC_ONNX,
            null -> {
                val primary = onnxFiles.firstOrNull { it.contains("q4", true) }
                    ?: onnxFiles.firstOrNull { it.contains("fp16", true) }
                    ?: onnxFiles.firstOrNull { it.endsWith("model.onnx", true) }
                    ?: onnxFiles.firstOrNull()
                if (primary != null) {
                    addWithExternalData(primary)
                } else {
                    onnxFiles.take(4).forEach(::addWithExternalData)
                }
            }
        }

        // Always pull tokenizer.json / config.json / generation_config.json / Cangjie5_TC.json if present
        listOf("tokenizer.json", "config.json", "generation_config.json", "vocab.json", "Cangjie5_TC.json").forEach { meta ->
            siblings.firstOrNull {
                it.equals(meta, ignoreCase = true) || it.endsWith("/$meta", ignoreCase = true)
            }?.let { result += it }
        }

        return result
    }

    private fun findBestComponentOnnx(
        onnxFiles: List<String>,
        componentName: String,
        preferredDtype: String,
    ): String? {
        val candidates = onnxFiles.filter { it.contains(componentName, ignoreCase = true) }
        if (candidates.isEmpty()) return null

        val suffix = when (preferredDtype.lowercase()) {
            "fp32" -> "$componentName.onnx"
            "fp16" -> "${componentName}_fp16.onnx"
            "q4" -> "${componentName}_q4.onnx"
            "q8", "int8" -> "${componentName}_int8.onnx"
            else -> "${componentName}_$preferredDtype.onnx"
        }

        return candidates.firstOrNull { it.endsWith(suffix, ignoreCase = true) }
            ?: candidates.firstOrNull { it.endsWith("$componentName.onnx", ignoreCase = true) }
            ?: candidates.firstOrNull { it.contains(preferredDtype, ignoreCase = true) }
            ?: candidates.first()
    }

    private fun fetchRepoSiblings(repoId: String, hfToken: String): List<String> {
        val url = "https://huggingface.co/api/models/$repoId"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "VoxStudio-Android/1.0")
        if (hfToken.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${hfToken.trim()}")
        }
        client.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                val hint = if (response.code == 401 || response.code == 403) {
                    " (repo may be gated — add an HF Token via the key icon)"
                } else {
                    ""
                }
                throw IllegalStateException("HF API HTTP ${response.code} for $repoId$hint")
            }
            val body = response.body?.string().orEmpty()
            val json = JSONObject(body)
            val siblingsArray = json.optJSONArray("siblings") ?: return emptyList()
            return buildList {
                for (i in 0 until siblingsArray.length()) {
                    val item = siblingsArray.optJSONObject(i)
                    val fileName = item?.optString("rfilename").orEmpty()
                    if (fileName.isNotBlank()) add(fileName)
                }
            }
        }
    }

    suspend fun downloadFiles(
        repoId: String,
        files: List<String>,
        hfToken: String,
        onProgress: (DownloadProgress) -> Unit,
    ): List<File> = withContext(Dispatchers.IO) {
        val repoDir = modelDirForRepo(repoId)
        val downloaded = mutableListOf<File>()

        files.forEachIndexed { index, remotePath ->
            currentCoroutineContext().ensureActive()
            val targetFile = File(repoDir, remotePath)
            targetFile.parentFile?.mkdirs()

            if (targetFile.exists() && targetFile.length() > 0L) {
                onProgress(
                    DownloadProgress(
                        fileName = remotePath,
                        fileIndex = index + 1,
                        totalFiles = files.size,
                        downloadedBytes = targetFile.length(),
                        totalBytes = targetFile.length(),
                        speedMBps = 0f,
                    )
                )
                downloaded += targetFile
                return@forEachIndexed
            }

            val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
            val existingBytes = if (partFile.exists()) partFile.length() else 0L
            val downloadUrl = "https://huggingface.co/$repoId/resolve/main/$remotePath"

            val reqBuilder = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "VoxStudio-Android/1.0")
            if (hfToken.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${hfToken.trim()}")
            }
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }

            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful && response.code != 206) {
                    throw IllegalStateException("Download failed (HTTP ${response.code}) for $remotePath")
                }
                val isResumed = response.code == 206 && existingBytes > 0L
                val body = response.body ?: throw IllegalStateException("Empty body for $remotePath")
                val contentLength = body.contentLength()
                val totalBytes = if (contentLength > 0L) {
                    if (isResumed) existingBytes + contentLength else contentLength
                } else {
                    -1L
                }

                var written = if (isResumed) existingBytes else 0L
                val startNs = System.nanoTime()
                var lastEmitNs = startNs

                body.byteStream().use { input ->
                    FileOutputStream(partFile, isResumed).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            written += read

                            val nowNs = System.nanoTime()
                            if (nowNs - lastEmitNs >= 120_000_000L) {
                                val elapsedSec = ((nowNs - startNs).coerceAtLeast(1L)) / 1_000_000_000f
                                val deltaBytes = (written - (if (isResumed) existingBytes else 0L)).coerceAtLeast(0L)
                                val speedMBps = (deltaBytes / (1024f * 1024f)) / elapsedSec
                                onProgress(
                                    DownloadProgress(
                                        fileName = remotePath,
                                        fileIndex = index + 1,
                                        totalFiles = files.size,
                                        downloadedBytes = written,
                                        totalBytes = totalBytes,
                                        speedMBps = speedMBps,
                                    )
                                )
                                lastEmitNs = nowNs
                            }
                        }
                        output.flush()
                    }
                }

                if (targetFile.exists()) targetFile.delete()
                check(partFile.renameTo(targetFile)) {
                    "Failed to finalize downloaded model file: ${targetFile.name}"
                }

                onProgress(
                    DownloadProgress(
                        fileName = remotePath,
                        fileIndex = index + 1,
                        totalFiles = files.size,
                        downloadedBytes = targetFile.length(),
                        totalBytes = targetFile.length(),
                        speedMBps = 0f,
                    )
                )
                downloaded += targetFile
            }
        }

        downloaded
    }
}
