package com.atlas.bigmoe

import com.atlas.bigmoe.chat.ChatItem
import com.atlas.bigmoe.chat.ConversationExport
import com.atlas.bigmoe.chat.ConversationExport.Block
import com.atlas.bigmoe.chat.ConversationExport.BlockKind
import com.atlas.bigmoe.chat.ConversationExport.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The conversation PDF export's pure-Kotlin pieces: file names, Markdown blocks, inline styles, turns. */
class ConversationExportTest {
    private val day = LocalDate.of(2026, 12, 22)

    @Test fun fileNameFromTitleAndDate() {
        assertEquals("My-Chat-2026-12-22.pdf", ConversationExport.fileName("My Chat", day))
    }

    @Test fun fileNameDropsIllegalCharacters() {
        assertEquals("a-b-c-d-2026-12-22.pdf", ConversationExport.fileName("a/b:c?d", day))
        assertEquals("Trip-plan-2026-12-22.pdf", ConversationExport.fileName("  Trip   plan  ", day))
    }

    @Test fun fileNameForEmptyTitle() {
        assertEquals("Conversation-2026-12-22.pdf", ConversationExport.fileName("", day))
        assertEquals("Conversation-2026-12-22.pdf", ConversationExport.fileName("///", day))
    }

    @Test fun fileNameIsCapped() {
        val n = ConversationExport.fileName("x".repeat(200), day)
        assertTrue(n.length <= 60 + "-2026-12-22.pdf".length)
    }

    @Test fun fileNameKeepsPersonTag() {
        assertEquals("Ann-·-Trip-2026-12-22.pdf", ConversationExport.fileName("Ann · Trip", day))
    }

    @Test fun blocksParagraphsHeadingsAndLists() {
        val md = "# Title\n\nFirst line\nsecond line\n\n- one\n- two\n1. three\n\n## Sub"
        assertEquals(
            listOf(
                Block(BlockKind.HEADING, "Title", level = 1),
                Block(BlockKind.PARAGRAPH, "First line\nsecond line"),
                Block(BlockKind.BULLET, "one", marker = "•"),
                Block(BlockKind.BULLET, "two", marker = "•"),
                Block(BlockKind.BULLET, "three", marker = "1."),
                Block(BlockKind.HEADING, "Sub", level = 2),
            ),
            ConversationExport.blocks(md),
        )
    }

    @Test fun blocksKeepCodeFenceVerbatim() {
        val fence = "```"
        val md = "Before\n" + fence + "kotlin\nval a = **b**\n\n# not a heading\n" + fence + "\nAfter"
        assertEquals(
            listOf(
                Block(BlockKind.PARAGRAPH, "Before"),
                Block(BlockKind.CODE, "val a = **b**\n\n# not a heading"),
                Block(BlockKind.PARAGRAPH, "After"),
            ),
            ConversationExport.blocks(md),
        )
    }

    @Test fun blocksUnclosedFenceRunsToEnd() {
        val md = "```\ncode"
        assertEquals(listOf(Block(BlockKind.CODE, "code")), ConversationExport.blocks(md))
    }

    @Test fun blocksNestedBulletDepthAndRule() {
        val b = ConversationExport.blocks("- top\n  - inner\n\n---\n\nend")
        assertEquals(0, b[0].level)
        assertEquals(1, b[1].level)
        assertEquals(Block(BlockKind.PARAGRAPH, "end"), b[2])
    }

    @Test fun inlineBoldCodeItalic() {
        assertEquals(
            listOf(Span("a "), Span("bold", bold = true), Span(" "), Span("x", code = true), Span(" "), Span("it", italic = true)),
            ConversationExport.inline("a **bold** " + "`x`" + " *it*"),
        )
    }

    @Test fun inlineLinkKeepsText() {
        assertEquals(listOf(Span("see site here")), ConversationExport.inline("see [site](https://example.com) here"))
    }

    @Test fun inlineUnderscoresInWordsStay() {
        assertEquals(listOf(Span("snake_case_name")), ConversationExport.inline("snake_case_name"))
    }

    @Test fun turnsLabelSpeakers() {
        val items = listOf(
            ChatItem("1", ChatItem.KIND_USER, text = "Hi"),
            ChatItem("2", ChatItem.KIND_ASSISTANT, text = "Hello"),
            ChatItem("3", ChatItem.KIND_NOTICE, text = "Stopped"),
            ChatItem("4", ChatItem.KIND_TOOL, text = "ignored"),
            ChatItem("5", ChatItem.KIND_ASSISTANT, text = ""),
        )
        assertEquals(
            listOf(
                ConversationExport.Turn("Ann", "Hi", user = true),
                ConversationExport.Turn("Assistant", "Hello"),
                ConversationExport.Turn("Note", "Stopped", note = true),
            ),
            ConversationExport.turns("Ann · Hi", items),
        )
        assertEquals("You", ConversationExport.turns("Hi", items).first().speaker)
    }

    @Test fun turnsNoteImages() {
        val t = ConversationExport.turns("Chat", listOf(ChatItem("1", ChatItem.KIND_USER, text = "Look", images = listOf("a", "b"))))
        assertEquals("Look\n[2 images]", t.single().text)
    }
}
