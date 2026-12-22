package com.atlas.bigmoe.chat

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Turning a conversation into the pieces of a formatted PDF (ui/ConversationPdf.kt draws them):
 * the speaker of each turn, the Markdown blocks of a message, the inline bold and code in them,
 * and the file name. Plain Kotlin, so it is tested on the JVM.
 */
object ConversationExport {
    const val ASSISTANT = "Assistant"
    const val NOTE = "Note"

    /** One turn of the exported conversation: who said it, and its Markdown text. */
    data class Turn(val speaker: String, val text: String, val user: Boolean = false, val note: Boolean = false)

    /** The label of the person's turns: the name the title is tagged with ("Name · ..."), else "You". */
    fun userLabel(title: String): String = Profile.extract(title) ?: "You"

    /**
     * The turns to export, in order: the person's messages, the assistant's answers, and the server's
     * notices. Tool items and empty items are left out, as the chat screen leaves them out.
     */
    fun turns(title: String, items: List<ChatItem>): List<Turn> {
        val user = userLabel(title)
        return items.mapNotNull { item ->
            val text = item.text.trim()
            when (item.kind) {
                ChatItem.KIND_USER -> {
                    val images = if (item.images.isEmpty()) "" else (if (text.isEmpty()) "" else "\n") +
                        (if (item.images.size == 1) "[1 image]" else "[" + item.images.size + " images]")
                    if (text.isEmpty() && images.isEmpty()) null else Turn(user, text + images, user = true)
                }
                ChatItem.KIND_ASSISTANT -> if (text.isEmpty()) null else Turn(ASSISTANT, text)
                ChatItem.KIND_NOTICE -> if (text.isEmpty()) null else Turn(NOTE, text, note = true)
                else -> null
            }
        }
    }

    enum class BlockKind { PARAGRAPH, HEADING, BULLET, CODE }

    /** A block of a message: a paragraph, a heading (level 1-6), a list item ([marker] its bullet or number), or a code block. */
    data class Block(val kind: BlockKind, val text: String, val level: Int = 0, val marker: String = "")

    private val FENCE = Regex("^\\s{0,3}(```|~~~).*$")
    private val HEADING = Regex("^\\s{0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$")
    private val BULLET = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
    private val RULE = Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$")
    private val QUOTE = Regex("^\\s{0,3}>\\s?(.*)$")

    /** Splits a message's Markdown into blocks. Code inside a fence is kept as written. */
    fun blocks(markdown: String): List<Block> {
        val out = ArrayList<Block>()
        val para = ArrayList<String>()
        fun flush() {
            if (para.isNotEmpty()) { out.add(Block(BlockKind.PARAGRAPH, para.joinToString("\n"))); para.clear() }
        }
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val fence = FENCE.find(line)
            if (fence != null) {
                flush()
                val mark = fence.groupValues[1]
                val code = ArrayList<String>()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith(mark)) { code.add(lines[i]); i++ }
                i++ // past the closing fence, if there is one
                out.add(Block(BlockKind.CODE, code.joinToString("\n").trimEnd('\n')))
                continue
            }
            if (line.isBlank()) { flush(); i++; continue }
            if (RULE.matches(line)) { flush(); i++; continue }
            val h = HEADING.find(line)
            if (h != null) {
                flush()
                out.add(Block(BlockKind.HEADING, h.groupValues[2], level = h.groupValues[1].length))
                i++; continue
            }
            val b = BULLET.find(line)
            if (b != null) {
                flush()
                val depth = b.groupValues[1].replace("\t", "  ").length / 2
                val m = b.groupValues[2]
                val marker = if (m[0].isDigit()) m else "•"
                var text = b.groupValues[3]
                text = text.replace(Regex("^\\[ \\]\\s*"), "☐ ").replace(Regex("^\\[[xX]\\]\\s*"), "☑ ")
                out.add(Block(BlockKind.BULLET, text, level = depth.coerceAtMost(4), marker = marker))
                i++
                while (i < lines.size && lines[i].isNotBlank() && lines[i].startsWith("  ") &&
                    BULLET.find(lines[i]) == null && FENCE.find(lines[i]) == null) {
                    val last = out.removeAt(out.size - 1)
                    out.add(last.copy(text = last.text + "\n" + lines[i].trim()))
                    i++
                }
                continue
            }
            val q = QUOTE.find(line)
            para.add(if (q != null) q.groupValues[1] else line.trim())
            i++
        }
        flush()
        return out
    }

    /** A run of inline text with its style. */
    data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

    private val LINK = Regex("""!?\[([^\]]*)]\(([^)\s]+)(?:\s+"[^"]*")?\)""")

    /** Splits inline Markdown into styled runs: **bold**, *italic*, `code`, and [text](url) as its text. */
    fun inline(text: String): List<Span> {
        val plain = LINK.replace(text) { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
        val out = ArrayList<Span>()
        val buf = StringBuilder()
        var bold = false
        var italic = false
        fun flush() {
            if (buf.isNotEmpty()) { out.add(Span(buf.toString(), bold, italic)); buf.clear() }
        }
        var i = 0
        while (i < plain.length) {
            val c = plain[i]
            if (c == '`') {
                val end = plain.indexOf('`', i + 1)
                if (end > i + 1) {
                    flush()
                    out.add(Span(plain.substring(i + 1, end), bold, italic, code = true))
                    i = end + 1
                    continue
                }
            }
            if (c == '\\' && i + 1 < plain.length && !plain[i + 1].isLetterOrDigit()) {
                buf.append(plain[i + 1]); i += 2; continue
            }
            if ((c == '*' || c == '_') && i + 1 < plain.length && plain[i + 1] == c) {
                val wordInside = c == '_' && i > 0 && plain[i - 1].isLetterOrDigit() && bold.not()
                if (!wordInside) { flush(); bold = !bold; i += 2; continue }
            }
            if (c == '*' && !(i > 0 && plain[i - 1] == ' ' && (i + 1 >= plain.length || plain[i + 1] == ' '))) {
                val closes = italic && (i + 1 >= plain.length || plain[i + 1] != ' ')
                val opens = !italic && i + 1 < plain.length && plain[i + 1] != ' ' && plain[i + 1] != '*'
                if (closes || opens) { flush(); italic = !italic; i++; continue }
            }
            buf.append(c)
            i++
        }
        flush()
        return out
    }

    /** "My-Chat-2026-12-22.pdf": the title made safe for a file name, then the date. */
    fun fileName(title: String, date: LocalDate): String {
        var base = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), "-")
            .replace(Regex("-{2,}"), "-")
            .trim('-', '.', ' ')
        if (base.length > 60) base = base.take(60).trim('-', '.', ' ')
        if (base.isEmpty()) base = "Conversation"
        return base + "-" + date.format(DateTimeFormatter.ISO_LOCAL_DATE) + ".pdf"
    }
}
