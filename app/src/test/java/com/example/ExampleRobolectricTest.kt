package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.voxbunny.chatterbox.audio.AudioDspProcessor
import io.voxbunny.chatterbox.audio.TextChunker
import io.voxbunny.chatterbox.data.EngineMode
import io.voxbunny.chatterbox.data.ModelPresetRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `read app_name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Vox Studio", appName)
    }

    @Test
    fun `model preset registry exposes all 9 verified entries with chatterbox dtype maps`() {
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
    }

    @Test
    fun `text chunker enforces 120 char boundary and preserves paralinguistics`() {
        val script = "Hello from Vox Studio [laugh]. This is a deliberately long synthesis sentence designed to verify automatic sentence and clause splitting without exceeding one hundred and twenty characters per chunk."
        val chunks = TextChunker.splitIntoChunks(script, 120)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.length <= 120 })
        assertTrue(chunks.first().contains("[laugh]"))
    }

    @Test
    fun `dsp mastering enforces true peak ceiling and valid 24kHz RIFF WAV header`() {
        val hotSignal = FloatArray(2400) { i -> if (i % 2 == 0) 1.5f else -1.5f }
        val mastered = AudioDspProcessor.applyStudioWarmthMastering(hotSignal)
        assertTrue(mastered.all { abs(it) <= 0.967f })

        val stitched = AudioDspProcessor.stitchWithCosineCrossfade(listOf(FloatArray(2000) { 0.5f }, FloatArray(2000) { 0.5f }))
        assertEquals(2000 + 2000 - AudioDspProcessor.CROSSFADE_SAMPLES, stitched.size)

        val wav = AudioDspProcessor.encodeWav24kMono16Bit(mastered)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(44 + mastered.size * 2, wav.size)
    }
}
