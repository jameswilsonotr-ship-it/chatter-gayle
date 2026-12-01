package com.example

import io.voxbunny.chatterbox.audio.AudioDspProcessor
import io.voxbunny.chatterbox.audio.TextChunker
import io.voxbunny.chatterbox.data.EngineMode
import io.voxbunny.chatterbox.data.ModelPresetRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ExampleUnitTest {

    @Test
    fun modelPresetRegistry_exposesAllNineVerifiedEntries() {
        assertEquals(9, ModelPresetRegistry.presets.size)

        val gold = ModelPresetRegistry.byId("chatterbox_marmalade_fp16")
        assertEquals("onnx-community/chatterbox-ONNX", gold.repoId)
        assertEquals("fp16", gold.dtypeMap?.languageModel)
        assertEquals("fp32", gold.dtypeMap?.speechEncoder)
        assertEquals("fp32", gold.dtypeMap?.embedTokens)
        assertEquals("fp32", gold.dtypeMap?.conditionalDecoder)

        val gemmaNpu = ModelPresetRegistry.byId("gemma3_1b_tensor_g6_npu")
        assertEquals(EngineMode.NPU_LITERT_LM, gemmaNpu.mode)
        assertEquals("Gemma3-1B-IT_int8_aot_ekv4096_G6.litertlm", gemmaNpu.preferredArtifact)

        val qwen = ModelPresetRegistry.byId("qwen25_15b_litert")
        assertEquals("litert-community/Qwen2.5-1.5B-Instruct", qwen.repoId)
        assertEquals("Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm", qwen.preferredArtifact)
    }

    @Test
    fun textChunker_enforces120CharBoundaryAndPreservesTags() {
        val script =
            "Hello from Vox Studio [laugh]. This is a deliberately long synthesis sentence designed to verify automatic sentence and clause splitting without exceeding one hundred and twenty characters per chunk."
        val chunks = TextChunker.splitIntoChunks(script, 120)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 120 })
        assertTrue(chunks.first().contains("[laugh]"))
    }

    @Test
    fun dspMastering_enforcesTruePeakCeilingAndValid24kHzWavHeader() {
        val hotSignal = FloatArray(2400) { i -> if (i % 2 == 0) 1.5f else -1.5f }
        val mastered = AudioDspProcessor.applyStudioWarmthMastering(hotSignal)
        assertTrue(mastered.all { abs(it) <= 0.967f })

        val stitched = AudioDspProcessor.stitchWithCosineCrossfade(
            listOf(FloatArray(2000) { 0.5f }, FloatArray(2000) { 0.5f })
        )
        assertEquals(2000 + 2000 - AudioDspProcessor.CROSSFADE_SAMPLES, stitched.size)

        val wav = AudioDspProcessor.encodeWav24kMono16Bit(mastered)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(44 + mastered.size * 2, wav.size)
    }
}
