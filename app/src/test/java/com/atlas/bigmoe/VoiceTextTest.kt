package com.atlas.bigmoe

import com.atlas.bigmoe.voice.speakable
import com.atlas.bigmoe.voice.streamCut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** DarkProof voice: a reply's Markdown as the text read aloud, in chunks under the TTS input cap. */
class VoiceTextTest {
    @Test
    fun markdownIsStripped() {
        val md = "# Title\n\n**Bold** and _it_ with `code`.\n> quoted line\n\n```kotlin\nval x = 1\n```\nSee [the docs](https://example.com/a) or https://example.com/b now."
        val text = speakable(md).joinToString(" ")
        assertEquals("Title Bold and it with code. quoted line val x = 1 See the docs or now.", text)
        for (mark in listOf("#", "*", "_", ">", "`", "http", "](")) assertFalse(mark, text.contains(mark))
    }

    @Test
    fun blankIsNothing() {
        assertTrue(speakable("").isEmpty())
        assertTrue(speakable("  \n```\n```\n ** ").isEmpty())
    }

    @Test
    fun longTextIsChunkedUnderTheCap() {
        val sentence = "This is one sentence of a long answer that goes on for a while. "
        val chunks = speakable(sentence.repeat(200))
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length < 3500 && it.isNotBlank() })
        assertTrue(chunks.all { it.endsWith(".") })
        // A single run-on "sentence" past the cap is cut too.
        val runOn = speakable("word ".repeat(2000))
        assertTrue(runOn.size > 1)
        assertTrue(runOn.all { it.length < 3500 })
    }

    @Test
    fun streamCutWaitsForTenWordsThenTakesFinishedSentences() {
        val a = "Sure. Here is a short answer for you, and then more"
        // First chunk: not 10 words at "Sure." and not at the comma (9 words), so nothing yet.
        assertEquals(0, streamCut("Sure. Here is a short answer for you, and", 0, true))
        val cut = streamCut(a + " words follow. And", 0, true)
        assertEquals("Sure. Here is a short answer for you, and then more words follow. ", (a + " words follow. And").substring(0, cut))
        // Later chunks: every finished sentence, not the open one.
        val t = "One. Two three. Four fi"
        assertEquals("One. Two three. ", t.substring(0, streamCut(t, 0, false)))
        assertEquals(t.length - 7, streamCut(t, 0, false))
        // Nothing new: unchanged. A decimal point is not a sentence end.
        assertEquals(5, streamCut("A 3.5 b", 5, false))
        assertEquals(0, streamCut("It is 3.5 meters", 0, false))
    }

    @Test
    fun stageDirectionsAreNotRead() {
        assertEquals("Hello", speakable("{tilts head slightly} Hello {smirks}").joinToString(" "))
        assertEquals("Sure, here it is. Enjoy.", speakable("{crinkles face with a smirk} Sure, here it is. {A slight shift in my posture, a hint of interest} Enjoy. {Sitting straight up, listening intently}").joinToString(" "))
        // Across lines, and next to Markdown.
        assertEquals("Bold answer", speakable("**{nods}** Bold\n{leans in,\nquietly} answer").joinToString(" "))
        // A stage direction with sentence punctuation inside is dropped whole.
        assertEquals("Done.", speakable("{pauses. Then smiles!} Done.").joinToString(" "))
    }

    @Test
    fun onlyStageDirectionsIsNothingToRead() {
        assertTrue(speakable("{smirks}").isEmpty())
        assertTrue(speakable("{tilts head slightly}  {smirks}").isEmpty())
        // Still open at the end of the reply: not read either.
        assertTrue(speakable("{tilts head").isEmpty())
        assertEquals("Hello", speakable("Hello {tilts head").joinToString(" "))
    }

    @Test
    fun streamCutWaitsForAStageDirectionToClose() {
        // Split inside the opening direction: nothing is read yet.
        assertEquals(0, streamCut("{tilts head", 0, false))
        assertEquals(0, streamCut("{tilts head sl", 0, true))
        // Punctuation inside the direction is not a sentence or clause end.
        assertEquals(0, streamCut("{pauses. Then smiles!} Hello", 0, false))
        assertEquals(0, streamCut("{leans in, quietly. And waits} Hello there.", 0, true))
        // Closed: the whole thing can be read, and speakable drops the direction.
        val closed = "{pauses. Then smiles!} Hello there. Next"
        val cut = streamCut(closed, 0, false)
        assertEquals("{pauses. Then smiles!} Hello there. ", closed.substring(0, cut))
        assertEquals("Hello there.", speakable(closed.substring(0, cut)).joinToString(" "))
        // Text before an open direction is read; the direction waits.
        val mid = "One two. {smirks. Then"
        val c2 = streamCut(mid, 0, false)
        assertEquals("One two. ", mid.substring(0, c2))
        assertEquals(c2, streamCut(mid, c2, false))
        val c3 = streamCut(mid + " laughs} Three. Four", c2, false)
        assertEquals("{smirks. Then laughs} Three. ", (mid + " laughs} Three. Four").substring(c2, c3))
        assertEquals("Three.", speakable((mid + " laughs} Three. Four").substring(c2, c3)).joinToString(" "))
        // A closed direction earlier does not hold anything back.
        val done = "{smirks} Hello there. And {nods} more. Tail"
        assertEquals("{smirks} Hello there. And {nods} more. ", done.substring(0, streamCut(done, 0, false)))
    }

    @Test
    fun streamCutKeepsOutOfAnOpenFence() {
        val open = "Here is code:\n```kotlin\nval x = 1. val y = 2.\nfoo bar. baz"
        val cut = streamCut(open, 0, false)
        assertEquals("Here is code:", open.substring(0, cut).trim())
        // Inside the fence and nothing before it left: wait.
        assertEquals(cut, streamCut(open, cut, false))
        // Closed: the rest can be read.
        val closed = open + "\n```\nDone. Next"
        assertEquals(closed.length - 4, streamCut(closed, cut, false))
    }
}
