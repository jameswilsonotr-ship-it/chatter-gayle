package io.voxbunny.chatterbox.engine

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer

/**
 * Pure-Kotlin Hugging Face `tokenizer.json` BPE + Added-Tokens + TemplateProcessing engine
 * supporting:
 * 1. Standard & Multilingual Chatterbox (Llama character/whitespace BPE, `[SPACE]` / `\s+`
 *    normalizers, paralinguistic & language tags `[en]`, `[es]`, `[fr]`, `[ko]`, `[sigh]`, etc.,
 *    Korean Hangul Jamo decomposition, optional Chinese Cangjie5 lookup, and
 *    `TemplateProcessing` post-processing).
 * 2. Chatterbox Turbo 350M (GPT-2 `ByteLevel` `bytesToUnicode` BPE, JSONArray `["a", "b"]` or
 *    `"a b"` merges, `[laugh]` / `[chuckle]` / `[sigh]` added tokens, and `<|endoftext|>` x2
 *    post-processing).
 * 3. Kokoro-82M v1.0 (`config.json` / `tokenizer.json` IPA & English grapheme-to-IPA vocab lookup
 *    mapped to IDs `1..177` and wrapped in `[0, ...tokens..., 0]`).
 */
class ChatterboxTokenizer private constructor(
    val vocab: Map<String, Long>,
    val addedTokens: Map<String, Long>,
    private val addedByFirstChar: Map<Char, List<AddedTokenEntry>>,
    private val mergeRanks: Map<Pair<String, String>, Int>,
    private val normalizerRules: List<ReplaceRule>,
    private val preTokenizerType: String?,
    private val useByteLevel: Boolean,
    private val unkTokenId: Long?,
    private val templateSingle: List<TemplateItem>?,
    val bosTokenId: Long?,
    val eosTokenIds: Set<Long>,
    val defaultRepetitionPenalty: Float?,
    private val cangjieWordToCode: Map<String, String>,
    private val cangjieCodeCounts: Map<String, List<String>>,
) {

    private data class AddedTokenEntry(
        val content: String,
        val id: Long,
        val special: Boolean,
    )

    private sealed class ReplaceRule {
        data class RegexReplace(val regex: Regex, val replacement: String) : ReplaceRule()
        data class LiteralReplace(val target: String, val replacement: String) : ReplaceRule()
    }

    private sealed class TemplateItem {
        data object SequenceA : TemplateItem()
        data class Special(val ids: List<Long>) : TemplateItem()
    }

    private sealed class SpanSegment {
        data class LiteralAdded(val id: Long) : SpanSegment()
        data class RawText(val text: String) : SpanSegment()
    }

    val hasTokenizerVocab: Boolean
        get() = vocab.isNotEmpty() || addedTokens.isNotEmpty()

    fun encode(text: String, addSpecialTokens: Boolean = true): LongArray {
        if (!hasTokenizerVocab) {
            return encodeDeterministicAsciiFallback(text)
        }

        val coreIds = ArrayList<Long>(text.length + 8)
        for (seg in splitByAddedTokens(text)) {
            when (seg) {
                is SpanSegment.LiteralAdded -> coreIds.add(seg.id)
                is SpanSegment.RawText -> {
                    val normalized = applyNormalizers(seg.text)
                    for (normSeg in splitByAddedTokens(normalized)) {
                        when (normSeg) {
                            is SpanSegment.LiteralAdded -> coreIds.add(normSeg.id)
                            is SpanSegment.RawText -> encodePlainSpan(normSeg.text, coreIds)
                        }
                    }
                }
            }
        }

        if (!addSpecialTokens) {
            return coreIds.toLongArray()
        }

        val template = templateSingle
        if (template != null && template.isNotEmpty()) {
            val out = ArrayList<Long>(coreIds.size + template.size + 2)
            for (item in template) {
                when (item) {
                    is TemplateItem.SequenceA -> out.addAll(coreIds)
                    is TemplateItem.Special -> out.addAll(item.ids)
                }
            }
            return out.toLongArray()
        }

        val bos = bosTokenId
        if (bos != null && bos >= 0L && bos != GPT2_ENDOFTEXT_ID) {
            if (coreIds.isEmpty() || coreIds.first() != bos) {
                val out = LongArray(coreIds.size + 1)
                out[0] = bos
                for (i in coreIds.indices) {
                    out[i + 1] = coreIds[i]
                }
                return out
            }
        }

        return coreIds.toLongArray()
    }

    fun prepareMultilingualText(text: String, languageCode: String): String {
        val lang = languageCode.trim().lowercase()
        var processed = text.trim()

        val existingPrefixRegex = Regex("^\\[([a-z]{2,3})](.*)$", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val existingMatch = existingPrefixRegex.matchEntire(processed)
        val effectiveLang = if (existingMatch != null) {
            processed = existingMatch.groupValues[2]
            existingMatch.groupValues[1].lowercase()
        } else {
            lang
        }

        if (effectiveLang == "ko" || containsKoreanHangul(processed)) {
            processed = normalizeKoreanHangulJamo(processed)
        } else if (effectiveLang == "zh" && cangjieWordToCode.isNotEmpty()) {
            processed = encodeChineseCangjie(processed)
        } else if (effectiveLang == "ja") {
            processed = Normalizer.normalize(processed, Normalizer.Form.NFKD)
        }

        return if (effectiveLang.isNotEmpty()) {
            "[$effectiveLang]$processed"
        } else {
            processed
        }
    }

    fun encodeKokoro(text: String, maxInnerTokens: Int = 510): LongArray {
        val lookup = if (vocab.isNotEmpty() && (vocab.values.maxOrNull() ?: 0L) <= 256L) {
            DEFAULT_KOKORO_VOCAB + vocab
        } else {
            DEFAULT_KOKORO_VOCAB
        }

        val cleaned = text.trim()
        if (cleaned.isEmpty()) {
            return longArrayOf(0L, lookup[" "] ?: 16L, 0L)
        }

        val phonemeStream = if (looksLikePrePhonemizedIpa(cleaned)) {
            cleaned.replace('g', 'ɡ')
        } else {
            englishToKokoroIpa(cleaned)
        }

        val inner = ArrayList<Long>(minOf(maxInnerTokens, phonemeStream.length + 8))
        var i = 0
        while (i < phonemeStream.length && inner.size < maxInnerTokens) {
            val cp = phonemeStream.codePointAt(i)
            val charCount = Character.charCount(cp)
            val sym = phonemeStream.substring(i, i + charCount)
            val mapped = lookup[sym] ?: if (sym == "g") lookup["ɡ"] else null
            if (mapped != null && mapped > 0L) {
                inner.add(mapped)
            }
            i += charCount
        }

        if (inner.isEmpty()) {
            inner.add(lookup["ə"] ?: 83L)
        }

        val result = LongArray(inner.size + 2)
        result[0] = 0L
        for (idx in inner.indices) {
            result[idx + 1] = inner[idx]
        }
        result[result.lastIndex] = 0L
        return result
    }

    private fun applyNormalizers(input: String): String {
        if (normalizerRules.isEmpty() || input.isEmpty()) return input
        var current = input
        for (rule in normalizerRules) {
            current = when (rule) {
                is ReplaceRule.RegexReplace -> current.replace(rule.regex, rule.replacement)
                is ReplaceRule.LiteralReplace -> current.replace(rule.target, rule.replacement)
            }
        }
        return current
    }

    private fun splitByAddedTokens(text: String): List<SpanSegment> {
        if (text.isEmpty() || addedByFirstChar.isEmpty()) {
            return if (text.isEmpty()) emptyList() else listOf(SpanSegment.RawText(text))
        }
        val segments = ArrayList<SpanSegment>()
        var pos = 0
        var lastTextStart = 0
        val len = text.length

        while (pos < len) {
            val candidates = addedByFirstChar[text[pos]]
            var matched: AddedTokenEntry? = null
            if (candidates != null) {
                for (entry in candidates) {
                    val tok = entry.content
                    if (pos + tok.length <= len && text.regionMatches(pos, tok, 0, tok.length)) {
                        matched = entry
                        break
                    }
                }
            }
            if (matched != null) {
                if (pos > lastTextStart) {
                    segments.add(SpanSegment.RawText(text.substring(lastTextStart, pos)))
                }
                segments.add(SpanSegment.LiteralAdded(matched.id))
                pos += matched.content.length
                lastTextStart = pos
            } else {
                pos++
            }
        }
        if (lastTextStart < len) {
            segments.add(SpanSegment.RawText(text.substring(lastTextStart, len)))
        }
        return segments
    }

    private fun encodePlainSpan(span: String, out: MutableList<Long>) {
        if (span.isEmpty()) return
        if (useByteLevel) {
            for (match in GPT2_PRETOKENIZE_REGEX.findAll(span)) {
                val piece = match.value
                if (piece.isEmpty()) continue
                val utf8 = piece.toByteArray(Charsets.UTF_8)
                val initialSymbols = ArrayList<String>(utf8.size)
                for (b in utf8) {
                    initialSymbols.add(BYTE_TO_UNICODE_ARRAY[b.toInt() and 0xFF])
                }
                for (merged in applyBpeMerges(initialSymbols)) {
                    val id = vocab[merged] ?: unkTokenId
                    if (id != null) out.add(id)
                }
            }
        } else {
            val pieces: Sequence<String> = when (preTokenizerType) {
                "Whitespace" -> WHITESPACE_PRETOKENIZE_REGEX.findAll(span).map { it.value }
                "Split" -> splitUnicodeCodePoints(span).asSequence()
                else -> sequenceOf(span)
            }
            for (piece in pieces) {
                if (piece.isEmpty()) continue
                val initialSymbols = splitUnicodeCodePoints(piece)
                for (merged in applyBpeMerges(initialSymbols)) {
                    val id = vocab[merged]
                        ?: mapByteFallbackIfPresent(merged)
                        ?: unkTokenId
                    if (id != null) out.add(id)
                }
            }
        }
    }

    private fun mapByteFallbackIfPresent(symbol: String): Long? {
        val bytes = symbol.toByteArray(Charsets.UTF_8)
        if (bytes.size != 1) return null
        val hex = "<0x%02X>".format(bytes[0].toInt() and 0xFF)
        return vocab[hex]
    }

    private fun applyBpeMerges(symbols: List<String>): List<String> {
        if (symbols.size <= 1 || mergeRanks.isEmpty()) return symbols
        var word = ArrayList<String>(symbols)
        while (word.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestIdx = -1
            for (i in 0 until word.size - 1) {
                val rank = mergeRanks[word[i] to word[i + 1]]
                if (rank != null && rank < bestRank) {
                    bestRank = rank
                    bestIdx = i
                }
            }
            if (bestIdx < 0) break

            val nextWord = ArrayList<String>(word.size - 1)
            var i = 0
            val mergedTargetFirst = word[bestIdx]
            val mergedTargetSecond = word[bestIdx + 1]
            val mergedToken = mergedTargetFirst + mergedTargetSecond
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == mergedTargetFirst && word[i + 1] == mergedTargetSecond) {
                    nextWord.add(mergedToken)
                    i += 2
                } else {
                    nextWord.add(word[i])
                    i += 1
                }
            }
            word = nextWord
        }
        return word
    }

    private fun encodeChineseCangjie(text: String): String {
        val sb = StringBuilder(text.length * 4)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val count = Character.charCount(cp)
            val glyph = text.substring(i, i + count)
            if (Character.getType(cp) == Character.OTHER_LETTER.toInt()) {
                val baseCode = cangjieWordToCode[glyph]
                if (baseCode != null) {
                    val homophones = cangjieCodeCounts[baseCode].orEmpty()
                    val idx = homophones.indexOf(glyph)
                    val fullCode = if (idx > 0) "$baseCode$idx" else baseCode
                    for (ch in fullCode) {
                        sb.append("[cj_").append(ch).append(']')
                    }
                    sb.append("[cj_.]")
                } else {
                    sb.append(glyph)
                }
            } else {
                sb.append(glyph)
            }
            i += count
        }
        return sb.toString()
    }

    private fun encodeDeterministicAsciiFallback(text: String): LongArray {
        val ids = ArrayList<Long>(text.length + 2)
        ids.add(0L)
        for (ch in text.take(256)) {
            val code = ch.code
            if (code in 32..126) {
                ids.add((code - 31).toLong())
            }
        }
        ids.add(0L)
        return ids.toLongArray()
    }

    companion object {
        const val GPT2_ENDOFTEXT_ID = 50256L

        private val GPT2_PRETOKENIZE_REGEX = Regex(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+"
        )

        private val WHITESPACE_PRETOKENIZE_REGEX = Regex(
            "[\\p{L}\\p{M}\\p{N}_]+|[^\\p{L}\\p{M}\\p{N}_\\s]+"
        )

        private val BYTE_TO_UNICODE_MAP: Map<Int, Char> by lazy {
            val bs = ArrayList<Int>(256)
            for (b in '!'.code..'~'.code) bs.add(b)
            for (b in 0xA1..0xAC) bs.add(b)
            for (b in 0xAE..0xFF) bs.add(b)
            val cs = ArrayList<Int>(bs)
            var extra = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + extra)
                    extra++
                }
            }
            val map = LinkedHashMap<Int, Char>(256)
            for (idx in bs.indices) {
                map[bs[idx]] = cs[idx].toChar()
            }
            map
        }

        private val BYTE_TO_UNICODE_ARRAY: Array<String> by lazy {
            Array(256) { b -> BYTE_TO_UNICODE_MAP.getValue(b).toString() }
        }

        private val DEFAULT_KOKORO_VOCAB: Map<String, Long> = mapOf(
            ";" to 1L, ":" to 2L, "," to 3L, "." to 4L, "!" to 5L, "?" to 6L,
            "—" to 9L, "…" to 10L, "\"" to 11L, "(" to 12L, ")" to 13L,
            "“" to 14L, "”" to 15L, " " to 16L, "\u0303" to 17L,
            "ʣ" to 18L, "ʥ" to 19L, "ʦ" to 20L, "ʨ" to 21L, "ᵝ" to 22L,
            "\uAB67" to 23L, "A" to 24L, "I" to 25L, "O" to 31L, "Q" to 33L,
            "S" to 35L, "T" to 36L, "W" to 39L, "Y" to 41L, "ᵊ" to 42L,
            "a" to 43L, "b" to 44L, "c" to 45L, "d" to 46L, "e" to 47L,
            "f" to 48L, "h" to 50L, "i" to 51L, "j" to 52L, "k" to 53L,
            "l" to 54L, "m" to 55L, "n" to 56L, "o" to 57L, "p" to 58L,
            "q" to 59L, "r" to 60L, "s" to 61L, "t" to 62L, "u" to 63L,
            "v" to 64L, "w" to 65L, "x" to 66L, "y" to 67L, "z" to 68L,
            "ɑ" to 69L, "ɐ" to 70L, "ɒ" to 71L, "æ" to 72L, "β" to 75L,
            "ɔ" to 76L, "ɕ" to 77L, "ç" to 78L, "ɖ" to 80L, "ð" to 81L,
            "ʤ" to 82L, "ə" to 83L, "ɚ" to 85L, "ɛ" to 86L, "ɜ" to 87L,
            "ɟ" to 90L, "ɡ" to 92L, "ɥ" to 99L, "ɨ" to 101L, "ɪ" to 102L,
            "ʝ" to 103L, "ɯ" to 110L, "ɰ" to 111L, "ŋ" to 112L, "ɳ" to 113L,
            "ɲ" to 114L, "ɴ" to 115L, "ø" to 116L, "ɸ" to 118L, "θ" to 119L,
            "œ" to 120L, "ɹ" to 123L, "ɾ" to 125L, "ɻ" to 126L, "ʁ" to 128L,
            "ɽ" to 129L, "ʂ" to 130L, "ʃ" to 131L, "ʈ" to 132L, "ʧ" to 133L,
            "ʊ" to 135L, "ʋ" to 136L, "ʌ" to 138L, "ɣ" to 139L, "ɤ" to 140L,
            "χ" to 142L, "ʎ" to 143L, "ʒ" to 147L, "ʔ" to 148L, "ˈ" to 156L,
            "ˌ" to 157L, "ː" to 158L, "ʰ" to 162L, "ʲ" to 164L, "↓" to 169L,
            "→" to 171L, "↗" to 172L, "↘" to 173L, "ᵻ" to 177L,
        )

        fun bytesToUnicode(): Map<Int, Char> = BYTE_TO_UNICODE_MAP

        fun containsKoreanHangul(text: String): Boolean =
            text.any { it in '\uAC00'..'\uD7AF' || it in '\u3130'..'\u318F' }

        fun normalizeKoreanHangulJamo(text: String): String {
            val sb = StringBuilder(text.length * 3)
            for (ch in text) {
                when {
                    ch in '\uAC00'..'\uD7A3' -> {
                        val base = ch.code - 0xAC00
                        val initial = (0x1100 + base / (21 * 28)).toChar()
                        val medial = (0x1161 + (base % (21 * 28)) / 28).toChar()
                        val finalIdx = base % 28
                        sb.append(initial).append(medial)
                        if (finalIdx > 0) {
                            sb.append((0x11A7 + finalIdx).toChar())
                        }
                    }
                    ch in '\uD7A4'..'\uD7AF' || ch in '\u3130'..'\u318F' -> {
                        sb.append(Normalizer.normalize(ch.toString(), Normalizer.Form.NFKD))
                    }
                    else -> sb.append(ch)
                }
            }
            return sb.toString().trim()
        }

        fun fromModelFiles(files: List<File>): ChatterboxTokenizer {
            val tokenizerFile = files.firstOrNull { it.name.equals("tokenizer.json", ignoreCase = true) }
            val configFile = files.firstOrNull { it.name.equals("config.json", ignoreCase = true) }
            val genConfigFile = files.firstOrNull { it.name.equals("generation_config.json", ignoreCase = true) }
            val vocabFile = files.firstOrNull { it.name.equals("vocab.json", ignoreCase = true) }
            val cangjieFile = files.firstOrNull { it.name.equals("Cangjie5_TC.json", ignoreCase = true) }

            return fromJsonStrings(
                tokenizerJson = tokenizerFile?.let { runCatching { it.readText() }.getOrNull() },
                configJson = configFile?.let { runCatching { it.readText() }.getOrNull() },
                generationConfigJson = genConfigFile?.let { runCatching { it.readText() }.getOrNull() },
                vocabJson = vocabFile?.let { runCatching { it.readText() }.getOrNull() },
                cangjieJson = cangjieFile?.let { runCatching { it.readText() }.getOrNull() },
            )
        }

        fun fromJsonStrings(
            tokenizerJson: String?,
            configJson: String? = null,
            generationConfigJson: String? = null,
            vocabJson: String? = null,
            cangjieJson: String? = null,
        ): ChatterboxTokenizer {
            val vocabMap = LinkedHashMap<String, Long>()
            val addedMap = LinkedHashMap<String, Long>()
            val addedEntries = ArrayList<AddedTokenEntry>()
            val mergeRanks = HashMap<Pair<String, String>, Int>()
            val normalizers = ArrayList<ReplaceRule>()
            var preTokenizerType: String? = null
            var decoderType: String? = null
            var unkTokenStr: String? = null
            var templateItems: List<TemplateItem>? = null

            val configRoot = configJson?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
            val genConfigRoot = generationConfigJson?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }

            if (!vocabJson.isNullOrBlank()) {
                runCatching { parseVocabObject(JSONObject(vocabJson), vocabMap) }
            }
            configRoot?.optJSONObject("vocab")?.let { parseVocabObject(it, vocabMap) }

            if (!tokenizerJson.isNullOrBlank()) {
                runCatching {
                    val root = JSONObject(tokenizerJson)
                    val addedArr = root.optJSONArray("added_tokens")
                    if (addedArr != null) {
                        for (i in 0 until addedArr.length()) {
                            val obj = addedArr.optJSONObject(i) ?: continue
                            val content = obj.optString("content", "")
                            val id = obj.optLong("id", -1L)
                            if (content.isNotEmpty() && id >= 0L) {
                                val special = obj.optBoolean("special", false)
                                addedMap[content] = id
                                addedEntries.add(AddedTokenEntry(content, id, special))
                            }
                        }
                    }

                    val modelObj = root.optJSONObject("model")
                    if (modelObj != null) {
                        if (!modelObj.isNull("unk_token")) {
                            unkTokenStr = modelObj.optString("unk_token", "").takeIf { it.isNotEmpty() }
                        }
                        modelObj.optJSONObject("vocab")?.let { parseVocabObject(it, vocabMap) }
                        val mergesArr = modelObj.optJSONArray("merges")
                        if (mergesArr != null) {
                            var rankCounter = 0
                            for (i in 0 until mergesArr.length()) {
                                val pair = parseMergeEntry(mergesArr.opt(i)) ?: continue
                                if (!mergeRanks.containsKey(pair)) {
                                    mergeRanks[pair] = rankCounter
                                }
                                rankCounter++
                            }
                        }
                    } else {
                        parseVocabObject(root, vocabMap)
                    }

                    for ((tok, id) in addedMap) {
                        if (!vocabMap.containsKey(tok)) vocabMap[tok] = id
                    }

                    root.optJSONObject("normalizer")?.let { parseNormalizer(it, normalizers) }
                    preTokenizerType = root.optJSONObject("pre_tokenizer")?.optString("type")?.takeIf { it.isNotEmpty() }
                    decoderType = root.optJSONObject("decoder")?.optString("type")?.takeIf { it.isNotEmpty() }
                    root.optJSONObject("post_processor")?.let { postObj ->
                        if (postObj.optString("type") == "TemplateProcessing") {
                            templateItems = parseTemplateProcessing(postObj)
                        }
                    }
                }
            }

            val groupedAdded = HashMap<Char, MutableList<AddedTokenEntry>>()
            for (entry in addedEntries.sortedByDescending { it.content.length }) {
                groupedAdded.getOrPut(entry.content[0]) { ArrayList() }.add(entry)
            }

            val useByteLevel = preTokenizerType == "ByteLevel" ||
                decoderType == "ByteLevel" ||
                vocabMap.keys.any { it.startsWith("Ġ") }

            val unkId = unkTokenStr?.let { vocabMap[it] ?: addedMap[it] }

            val bosTokenId = extractOptionalLong(genConfigRoot, "bos_token_id")
                ?: extractOptionalLong(configRoot, "bos_token_id")
                ?: extractOptionalLong(configRoot?.optJSONObject("text_config"), "bos_token_id")

            val eosTokenIds = LinkedHashSet<Long>().apply {
                collectLongOrArray(genConfigRoot, "eos_token_id", this)
                collectLongOrArray(configRoot, "eos_token_id", this)
                collectLongOrArray(configRoot?.optJSONObject("text_config"), "eos_token_id", this)
            }

            val repPenalty = genConfigRoot?.optDouble("repetition_penalty")
                ?.takeIf { !it.isNaN() && it > 0.0 }?.toFloat()
                ?: configRoot?.optDouble("repetition_penalty")
                    ?.takeIf { !it.isNaN() && it > 0.0 }?.toFloat()

            val (cjWord2Code, cjCode2Words) = parseCangjieJson(cangjieJson)

            return ChatterboxTokenizer(
                vocab = vocabMap,
                addedTokens = addedMap,
                addedByFirstChar = groupedAdded,
                mergeRanks = mergeRanks,
                normalizerRules = normalizers,
                preTokenizerType = preTokenizerType,
                useByteLevel = useByteLevel,
                unkTokenId = unkId,
                templateSingle = templateItems,
                bosTokenId = bosTokenId,
                eosTokenIds = eosTokenIds,
                defaultRepetitionPenalty = repPenalty,
                cangjieWordToCode = cjWord2Code,
                cangjieCodeCounts = cjCode2Words,
            )
        }

        private fun parseVocabObject(vocabObj: JSONObject, target: MutableMap<String, Long>) {
            val keys = vocabObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = vocabObj.optLong(key, -1L)
                if (id >= 0L) target[key] = id
            }
        }

        private fun parseMergeEntry(entry: Any?): Pair<String, String>? = when (entry) {
            is JSONArray -> if (entry.length() >= 2) {
                val l = entry.optString(0, "")
                val r = entry.optString(1, "")
                if (l.isNotEmpty() && r.isNotEmpty()) l to r else null
            } else null
            is String -> {
                val sep = entry.indexOf(' ')
                if (sep > 0 && sep < entry.length - 1) entry.substring(0, sep) to entry.substring(sep + 1) else null
            }
            else -> null
        }

        private fun parseNormalizer(normObj: JSONObject, out: MutableList<ReplaceRule>) {
            when (normObj.optString("type")) {
                "Sequence" -> {
                    val arr = normObj.optJSONArray("normalizers") ?: return
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { parseNormalizer(it, out) }
                }
                "Replace" -> {
                    val patObj = normObj.optJSONObject("pattern") ?: return
                    val content = normObj.optString("content", "")
                    if (patObj.has("Regex")) {
                        val patternStr = patObj.optString("Regex", "")
                        if (patternStr.isNotEmpty()) {
                            runCatching { Regex(patternStr) }.getOrNull()?.let {
                                out.add(ReplaceRule.RegexReplace(it, content))
                            }
                        }
                    } else if (patObj.has("String")) {
                        val literal = patObj.optString("String", "")
                        if (literal.isNotEmpty()) out.add(ReplaceRule.LiteralReplace(literal, content))
                    }
                }
            }
        }

        private fun parseTemplateProcessing(postObj: JSONObject): List<TemplateItem>? {
            val singleArr = postObj.optJSONArray("single") ?: return null
            val specialsObj = postObj.optJSONObject("special_tokens")
            val items = ArrayList<TemplateItem>(singleArr.length())
            for (i in 0 until singleArr.length()) {
                val step = singleArr.optJSONObject(i) ?: continue
                when {
                    step.has("Sequence") -> items.add(TemplateItem.SequenceA)
                    step.has("SpecialToken") -> {
                        val spKey = step.optJSONObject("SpecialToken")?.optString("id").orEmpty()
                        val idsArr = specialsObj?.optJSONObject(spKey)?.optJSONArray("ids")
                        if (idsArr != null && idsArr.length() > 0) {
                            val ids = ArrayList<Long>(idsArr.length())
                            for (k in 0 until idsArr.length()) {
                                val id = idsArr.optLong(k, -1L)
                                if (id >= 0L) ids.add(id)
                            }
                            if (ids.isNotEmpty()) items.add(TemplateItem.Special(ids))
                        }
                    }
                }
            }
            return items.takeIf { it.any { item -> item is TemplateItem.SequenceA } }
        }

        private fun extractOptionalLong(obj: JSONObject?, key: String): Long? {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return null
            return (obj.opt(key) as? Number)?.toLong()
        }

        private fun collectLongOrArray(obj: JSONObject?, key: String, target: MutableSet<Long>) {
            if (obj == null || !obj.has(key) || obj.isNull(key)) return
            when (val raw = obj.opt(key)) {
                is Number -> target.add(raw.toLong())
                is JSONArray -> for (i in 0 until raw.length()) {
                    val v = raw.optLong(i, -1L)
                    if (v >= 0L) target.add(v)
                }
            }
        }

        private fun parseCangjieJson(cangjieJson: String?): Pair<Map<String, String>, Map<String, List<String>>> {
            if (cangjieJson.isNullOrBlank()) return emptyMap<String, String>() to emptyMap()
            return runCatching {
                val arr = JSONArray(cangjieJson)
                val w2c = HashMap<String, String>(arr.length())
                val c2w = HashMap<String, MutableList<String>>()
                for (i in 0 until arr.length()) {
                    val entry = arr.optString(i, "")
                    val tab = entry.indexOf('\t')
                    if (tab > 0 && tab < entry.length - 1) {
                        val word = entry.substring(0, tab)
                        val rest = entry.substring(tab + 1)
                        val nextTab = rest.indexOf('\t')
                        val code = if (nextTab > 0) rest.substring(0, nextTab) else rest
                        w2c[word] = code
                        c2w.getOrPut(code) { ArrayList() }.add(word)
                    }
                }
                w2c to c2w
            }.getOrDefault(emptyMap<String, String>() to emptyMap())
        }

        private fun splitUnicodeCodePoints(input: String): List<String> {
            val list = ArrayList<String>(input.length)
            var i = 0
            while (i < input.length) {
                val cp = input.codePointAt(i)
                val count = Character.charCount(cp)
                list.add(input.substring(i, i + count))
                i += count
            }
            return list
        }

        private fun looksLikePrePhonemizedIpa(text: String): Boolean =
            text.any { it in "əɛɪʊɔɑæʃʒθðŋˈˌːɹʌ" }

        private fun englishToKokoroIpa(text: String): String {
            val lower = text.lowercase()
            val out = StringBuilder(lower.length * 2)
            var i = 0
            while (i < lower.length) {
                val rem = lower.substring(i)
                when {
                    rem.startsWith("tion") -> { out.append("ʃən"); i += 4 }
                    rem.startsWith("sion") -> { out.append("ʒən"); i += 4 }
                    rem.startsWith("igh") -> { out.append("aɪ"); i += 3 }
                    rem.startsWith("ing") -> { out.append("ɪŋ"); i += 3 }
                    rem.startsWith("ch") -> { out.append("ʧ"); i += 2 }
                    rem.startsWith("sh") -> { out.append("ʃ"); i += 2 }
                    rem.startsWith("th") -> { out.append("θ"); i += 2 }
                    rem.startsWith("ph") -> { out.append("f"); i += 2 }
                    rem.startsWith("ng") -> { out.append("ŋ"); i += 2 }
                    rem.startsWith("oo") -> { out.append("uː"); i += 2 }
                    rem.startsWith("ee") -> { out.append("iː"); i += 2 }
                    rem.startsWith("ea") -> { out.append("iː"); i += 2 }
                    rem.startsWith("ai") || rem.startsWith("ay") -> { out.append("eɪ"); i += 2 }
                    rem.startsWith("ou") || rem.startsWith("ow") -> { out.append("aʊ"); i += 2 }
                    rem.startsWith("oi") || rem.startsWith("oy") -> { out.append("ɔɪ"); i += 2 }
                    rem.startsWith("ar") -> { out.append("ɑɹ"); i += 2 }
                    rem.startsWith("or") -> { out.append("ɔɹ"); i += 2 }
                    rem.startsWith("er") || rem.startsWith("ir") || rem.startsWith("ur") -> { out.append("ɚ"); i += 2 }
                    else -> {
                        val ch = lower[i]
                        out.append(
                            when (ch) {
                                'a' -> "æ"
                                'c' -> "k"
                                'e' -> "ɛ"
                                'g' -> "ɡ"
                                'i' -> "ɪ"
                                'o' -> "ɒ"
                                'q' -> "k"
                                'r' -> "ɹ"
                                'u' -> "ʌ"
                                'x' -> "ks"
                                'y' -> "j"
                                else -> ch.toString()
                            }
                        )
                        i++
                    }
                }
            }
            return out.toString()
        }
    }
}
