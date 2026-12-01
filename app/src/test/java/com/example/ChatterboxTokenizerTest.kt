package com.example

import io.voxbunny.chatterbox.engine.ChatterboxTokenizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatterboxTokenizerTest {

    @Test
    fun `parses HF tokenizer_json BPE merges and exact added_tokens`() {
        val tokenizerJson = """
            {
              "normalizer": {
                "type": "Sequence",
                "normalizers": [
                  { "type": "Replace", "pattern": { "Regex": "\\s+" }, "content": " " }
                ]
              },
              "pre_tokenizer": { "type": "ByteLevel", "add_prefix_space": false },
              "added_tokens": [
                { "id": 6561, "content": "[START]", "special": true },
                { "id": 6562, "content": "[STOP]", "special": true },
                { "id": 7001, "content": "[laugh]", "special": false },
                { "id": 7002, "content": "[en]", "special": false }
              ],
              "model": {
                "type": "BPE",
                "vocab": {
                  "h": 10, "i": 11, "hi": 12, "Ġ": 13, "Ġh": 14, "Ġhi": 15, "!": 16
                },
                "merges": [
                  ["h", "i"],
                  ["Ġ", "h"],
                  ["Ġh", "i"]
                ]
              }
            }
        """.trimIndent()

        val tok = ChatterboxTokenizer.fromJsonStrings(
            tokenizerJson = tokenizerJson,
            generationConfigJson = """{"bos_token_id": 50256, "eos_token_id": [50256, 6562], "repetition_penalty": 1.2}"""
        )

        val ids = tok.encode("[en]hi [laugh]!")
        assertArrayEquals(longArrayOf(7002L, 12L, 13L, 7001L, 16L), ids)
        assertEquals(1.2f, tok.defaultRepetitionPenalty)
        assertTrue(tok.eosTokenIds.contains(6562L))
    }

    @Test
    fun `prepends Llama BOS when post_processor is omitted and decomposes Korean Hangul Jamo`() {
        val tokenizerJson = """
            {
              "added_tokens": [
                { "id": 1, "content": "<s>", "special": true },
                { "id": 7003, "content": "[ko]", "special": false }
              ],
              "model": {
                "type": "BPE",
                "vocab": {
                  "a": 20, "b": 21, "ab": 22
                },
                "merges": ["a b"]
              }
            }
        """.trimIndent()

        val tok = ChatterboxTokenizer.fromJsonStrings(
            tokenizerJson = tokenizerJson,
            configJson = """{"text_config": {"bos_token_id": 1, "eos_token_id": [2, 6562]}}"""
        )

        val encoded = tok.encode("ab")
        assertArrayEquals(longArrayOf(1L, 22L), encoded)

        val koreanPrepared = tok.prepareMultilingualText("한글", "ko")
        assertTrue(koreanPrepared.startsWith("[ko]"))
        assertTrue(koreanPrepared.any { it in '\u1100'..'\u11FF' })
    }

    @Test
    fun `encodes Kokoro-82M prompt wrapped with pad token 0`() {
        val tok = ChatterboxTokenizer.fromJsonStrings(null)
        val ids = tok.encodeKokoro("Hello!")
        assertTrue(ids.size >= 4)
        assertEquals(0L, ids.first())
        assertEquals(0L, ids.last())
    }
}
