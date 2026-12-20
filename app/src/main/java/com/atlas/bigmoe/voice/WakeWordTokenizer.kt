package com.atlas.bigmoe.voice

/**
 * Pure-Kotlin BPE tokenizer for Sherpa-ONNX English GigaSpeech KWS models.
 * Splits user-supplied wake phrases (e.g. "hey atlas, atlas") into greedy longest-match
 * tokens from the bundled `tokens.txt` so any custom wake word works on-device without retraining.
 */
object WakeWordTokenizer {
    const val DEFAULT_WAKE_WORDS = "hey atlas, atlas"
    private const val WORD_PREFIX = "\u2581" // SentencePiece U+2581 LOWER ONE EIGHTH BLOCK

    /** Parses `tokens.txt` (lines of `<token> <id>`), skipping special tokens like `<blk>`. */
    fun parseTokensTxt(content: String): Set<String> {
        val out = LinkedHashSet<String>(512)
        for (raw in content.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            val space = line.indexOfFirst { it.isWhitespace() }
            val tok = if (space > 0) line.substring(0, space) else line
            if (tok.isEmpty() || (tok.startsWith("<") && tok.endsWith(">"))) continue
            out.add(tok)
        }
        return out
    }

    /** Splits comma / semicolon / newline-separated user wake words into deduplicated phrases. */
    fun parsePhrases(raw: String): List<String> {
        val seen = LinkedHashSet<String>()
        val out = ArrayList<String>()
        for (part in raw.split(',', ';', '\n', '\r')) {
            val cleaned = part.trim().replace(Regex("\\s+"), " ")
            if (cleaned.isEmpty()) continue
            if (seen.add(cleaned.lowercase())) {
                out.add(cleaned)
            }
        }
        return out
    }

    /** Returns the first display phrase (or default) for notification/status labels. */
    fun primaryPhrase(raw: String): String =
        parsePhrases(raw).firstOrNull() ?: "hey atlas"

    /** Converts a Sherpa-ONNX `@` keyword label (e.g. `hey_atlas`) back to a readable phrase. */
    fun displayKeyword(raw: String): String =
        raw.replace('_', ' ').replace(Regex("\\s+"), " ").trim()

    /**
     * Greedy longest-match BPE tokenization of a single English phrase against [vocab].
     * Each word is uppercased and prefixed with SentencePiece `▁` (`\u2581`).
     */
    fun tokenizePhrase(phrase: String, vocab: Set<String>): List<String> {
        if (vocab.isEmpty()) return emptyList()
        val maxTokenLen = vocab.maxOfOrNull { it.length } ?: return emptyList()
        val words = phrase.uppercase()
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
     * Sherpa-ONNX's C++ `EncodeBase` splits each line by whitespace, so the `@` display label
     * must be a single whitespace-free token (spaces encoded as `_`, e.g. `@hey_atlas`).
     */
    fun formatKeywordsFile(raw: String, vocab: Set<String>): String {
        val phrases = parsePhrases(raw).ifEmpty { parsePhrases(DEFAULT_WAKE_WORDS) }
        val lines = ArrayList<String>(phrases.size)
        for (phrase in phrases) {
            val toks = tokenizePhrase(phrase, vocab)
            if (toks.isEmpty()) continue
            val display = phrase.replace("@", "").trim().replace(Regex("\\s+"), "_")
            if (display.isNotEmpty()) {
                lines.add(toks.joinToString(" ") + " @" + display)
            } else {
                lines.add(toks.joinToString(" "))
            }
        }
        return lines.joinToString("\n")
    }

    /**
     * Verifies that every whitespace-separated entry in [keywordsSpec] will be accepted by
     * Sherpa-ONNX's native `EncodeBase` (either present in [vocab] or a metadata token starting
     * with `@`, `:`, or `#`), preventing native `SHERPA_ONNX_EXIT(-1)` aborts.
     */
    fun isValidKeywordsSpec(keywordsSpec: String, vocab: Set<String>): Boolean {
        var hasLine = false
        for (rawLine in keywordsSpec.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            var hasToken = false
            for (word in line.split(Regex("\\s+"))) {
                if (word in vocab) {
                    hasToken = true
                } else if (word.length > 1 && (word[0] == '@' || word[0] == ':' || word[0] == '#')) {
                    // Valid Sherpa-ONNX metadata field (display label, boosting score, or threshold).
                } else {
                    return false
                }
            }
            if (!hasToken) return false
            hasLine = true
        }
        return hasLine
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
