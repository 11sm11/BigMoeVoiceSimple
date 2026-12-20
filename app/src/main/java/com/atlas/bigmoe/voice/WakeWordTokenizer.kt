package com.atlas.bigmoe.voice

/**
 * Converts user-typed English wake phrases (e.g. "hey atlas, atlas") into the BPE token lines
 * expected by the sherpa-onnx GigaSpeech Zipformer KWS model's `keywords.txt`.
 *
 * The model's `tokens.txt` uses SentencePiece BPE pieces where each word begins with U+2581 ('▁')
 * and all letters are uppercase (for example: `▁HE Y ▁AT LA S @hey atlas`).
 */
object WakeWordTokenizer {
    private const val WORD_PREFIX = "\u2581"
    const val DEFAULT_WAKE_WORDS = "hey atlas, atlas"

    /** Parses a `tokens.txt` file into the set of valid non-special BPE tokens. */
    fun parseTokensTxt(content: String): Set<String> {
        val out = LinkedHashSet<String>(512)
        for (line in content.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val token = trimmed.substringBefore(' ')
            if (token.isEmpty() || (token.startsWith('<') && token.endsWith('>'))) continue
            out.add(token)
        }
        return out
    }

    /**
     * Splits comma- or newline-separated user wake words, normalizing whitespace and dropping
     * blanks and case-insensitive duplicates while preserving original order.
     */
    fun parsePhrases(raw: String): List<String> {
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>()
        for (part in raw.split(',', '\n', ';')) {
            val normalized = part.trim().replace(Regex("\\s+"), " ")
            if (normalized.isEmpty()) continue
            val key = normalized.lowercase()
            if (seen.add(key)) result.add(normalized)
        }
        return result
    }

    /** Returns the primary display wake word (for notification status text). */
    fun primaryPhrase(raw: String): String = parsePhrases(raw).firstOrNull() ?: "hey atlas"

    /**
     * Tokenizes a single wake phrase into valid BPE tokens present in [vocab].
     * Uses greedy longest-prefix matching per word starting with `▁`. Every token in the returned
     * list is guaranteed to be a member of [vocab].
     */
    fun tokenizePhrase(phrase: String, vocab: Set<String>): List<String> {
        if (vocab.isEmpty()) return emptyList()
        val maxTokenLen = vocab.maxOfOrNull { it.length } ?: 1
        val words = phrase.trim()
            .uppercase()
            .split(Regex("\\s+"))
            .map { cleanWord(it, vocab) }
            .filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()

        val tokens = ArrayList<String>()
        for (word in words) {
            val piece = WORD_PREFIX + word
            var i = 0
            while (i < piece.length) {
                var matched: String? = null
                val maxEnd = minOf(piece.length, i + maxTokenLen)
                for (end in maxEnd downTo i + 1) {
                    val cand = piece.substring(i, end)
                    if (cand in vocab) {
                        matched = cand
                        break
                    }
                }
                if (matched != null) {
                    tokens.add(matched)
                    i += matched.length
                } else {
                    // Skip any character not present in the model vocabulary.
                    i += 1
                }
            }
        }
        return tokens
    }

    /**
     * Builds the `keywords.txt` content for [raw] wake phrases using [vocab].
     * Each valid line has the form `<tok1> <tok2> ... @<display_phrase>`.
     */
    fun formatKeywordsFile(raw: String, vocab: Set<String>): String {
        val phrases = parsePhrases(raw).ifEmpty { parsePhrases(DEFAULT_WAKE_WORDS) }
        val lines = ArrayList<String>(phrases.size)
        for (phrase in phrases) {
            val toks = tokenizePhrase(phrase, vocab)
            if (toks.isEmpty()) continue
            val display = phrase.replace("@", "").trim()
            lines.add(toks.joinToString(" ") + " @" + display)
        }
        return lines.joinToString("\n")
    }

    private fun cleanWord(word: String, vocab: Set<String>): String {
        val sb = StringBuilder(word.length)
        for (ch in word) {
            when {
                ch in 'A'..'Z' -> sb.append(ch)
                (ch == '\'' || ch == '-') && ch.toString() in vocab -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
