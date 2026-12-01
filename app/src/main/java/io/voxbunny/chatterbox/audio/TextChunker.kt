package io.voxbunny.chatterbox.audio

/**
 * Splits synthesis scripts at sentence and clause boundaries <= maxChars (120 chars default)
 * to prevent Chatterbox >160-character phoneme drift while preserving paralinguistic tags
 * such as [laugh], [chuckle], and [sigh].
 */
object TextChunker {
    const val DEFAULT_MAX_CHARS = 120

    fun splitIntoChunks(rawText: String, maxChars: Int = DEFAULT_MAX_CHARS): List<String> {
        val cleaned = rawText.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return emptyList()
        if (cleaned.length <= maxChars) return listOf(cleaned)

        val sentences = cleaned.split(Regex("(?<=[.!?])\\s+"))
        val chunks = mutableListOf<String>()
        val current = StringBuilder()

        fun flush() {
            val s = current.toString().trim()
            if (s.isNotEmpty()) chunks += s
            current.clear()
        }

        for (sentence in sentences) {
            if (sentence.length <= maxChars) {
                if (current.isEmpty()) {
                    current.append(sentence)
                } else if (current.length + 1 + sentence.length <= maxChars) {
                    current.append(' ').append(sentence)
                } else {
                    flush()
                    current.append(sentence)
                }
            } else {
                flush()
                // Sub-split long sentences on commas/semicolons first, then words
                val clauses = sentence.split(Regex("(?<=[,;:])\\s+"))
                for (clause in clauses) {
                    if (clause.length <= maxChars) {
                        if (current.isEmpty()) {
                            current.append(clause)
                        } else if (current.length + 1 + clause.length <= maxChars) {
                            current.append(' ').append(clause)
                        } else {
                            flush()
                            current.append(clause)
                        }
                    } else {
                        val words = clause.split(' ')
                        for (word in words) {
                            if (current.isEmpty()) {
                                current.append(word.take(maxChars))
                            } else if (current.length + 1 + word.length <= maxChars) {
                                current.append(' ').append(word)
                            } else {
                                flush()
                                current.append(word.take(maxChars))
                            }
                        }
                    }
                }
            }
        }
        flush()
        return chunks
    }
}
