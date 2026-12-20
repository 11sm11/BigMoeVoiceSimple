package com.atlas.bigmoe

import com.atlas.bigmoe.voice.WakeWordTokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WakeWordTokenizerTest {
    private fun loadBundledVocab(): Set<String> {
        val candidates = listOf(
            File("src/main/assets/kws/tokens.txt"),
            File("app/src/main/assets/kws/tokens.txt"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate bundled assets/kws/tokens.txt from ${File(".").absolutePath}")
        return WakeWordTokenizer.parseTokensTxt(file.readText())
    }

    @Test
    fun parsesBundledTokensTxt() {
        val vocab = loadBundledVocab()
        assertTrue("Expected ~497 non-special BPE tokens, got ${vocab.size}", vocab.size >= 490)
        assertFalse(vocab.contains("<blk>"))
        assertFalse(vocab.contains("<sos/eos>"))
        assertFalse(vocab.contains("<unk>"))
        assertTrue(vocab.contains("\u2581HE"))
        assertTrue(vocab.contains("\u2581AT"))
    }

    @Test
    fun tokenizesHeyAtlasAndAtlasAgainstRealVocab() {
        val vocab = loadBundledVocab()
        val heyAtlas = WakeWordTokenizer.tokenizePhrase("hey atlas", vocab)
        val atlas = WakeWordTokenizer.tokenizePhrase("atlas", vocab)

        assertEquals(listOf("\u2581HE", "Y", "\u2581AT", "LA", "S"), heyAtlas)
        assertEquals(listOf("\u2581AT", "LA", "S"), atlas)
        assertTrue(heyAtlas.all { it in vocab })
        assertTrue(atlas.all { it in vocab })
    }

    @Test
    fun tokenizesArbitraryUserPhrasesIntoValidVocabTokens() {
        val vocab = loadBundledVocab()
        val phrases = listOf(
            "hello world",
            "hey siri",
            "alexa",
            "computer",
            "hey big moe",
            "wake up jarvis",
            "ok assistant!",
            "don't stop",
            "high-five",
        )
        for (phrase in phrases) {
            val tokens = WakeWordTokenizer.tokenizePhrase(phrase, vocab)
            assertTrue("Expected non-empty tokens for '$phrase'", tokens.isNotEmpty())
            for (tok in tokens) {
                assertTrue("Token '$tok' for '$phrase' missing from tokens.txt", tok in vocab)
            }
            val formatted = WakeWordTokenizer.formatKeywordsFile(phrase, vocab)
            assertTrue(
                "Formatted keywords.txt for '$phrase' must pass Sherpa-ONNX EncodeBase validation: $formatted",
                WakeWordTokenizer.isValidKeywordsSpec(formatted, vocab),
            )
        }
    }

    @Test
    fun parsesCommaAndNewlinePhrasesWithDeduplication() {
        val parsed = WakeWordTokenizer.parsePhrases("  hey atlas , ATLAS,\nHey   Atlas ; computer \n ")
        assertEquals(listOf("hey atlas", "ATLAS", "computer"), parsed)
        assertEquals("hey atlas", WakeWordTokenizer.primaryPhrase("hey atlas, atlas"))
    }

    @Test
    fun formatsKeywordsFileWithSherpaSafeDisplayNames() {
        val vocab = loadBundledVocab()
        val formatted = WakeWordTokenizer.formatKeywordsFile("hey atlas, atlas", vocab)
        val lines = formatted.lines()
        assertEquals(2, lines.size)
        // Sherpa-ONNX splits keywords.txt lines on whitespace, so multi-word @labels must use '_'.
        assertEquals("\u2581HE Y \u2581AT LA S @hey_atlas", lines[0])
        assertEquals("\u2581AT LA S @atlas", lines[1])
        assertTrue(WakeWordTokenizer.isValidKeywordsSpec(formatted, vocab))
        assertEquals("hey atlas", WakeWordTokenizer.displayKeyword("hey_atlas"))
    }

    @Test
    fun rejectsUnescapedSpacesAfterAtSignInKeywordsSpec() {
        val vocab = loadBundledVocab()
        // Regression test: "@hey atlas" caused Sherpa-ONNX C++ EncodeBase to treat "atlas" as OOV
        // and abort the process via SHERPA_ONNX_EXIT(-1).
        assertFalse(WakeWordTokenizer.isValidKeywordsSpec("\u2581HE Y \u2581AT LA S @hey atlas", vocab))
        assertTrue(WakeWordTokenizer.isValidKeywordsSpec("\u2581HE Y \u2581AT LA S @hey_atlas", vocab))
    }

    @Test
    fun blankInputFallsBackToDefaultWakeWords() {
        val vocab = loadBundledVocab()
        val formatted = WakeWordTokenizer.formatKeywordsFile("   ,  ", vocab)
        assertTrue(formatted.contains("@hey_atlas"))
        assertTrue(formatted.contains("@atlas"))
        assertTrue(WakeWordTokenizer.isValidKeywordsSpec(formatted, vocab))
    }
}
