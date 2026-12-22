package com.atlas.bigmoe.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import com.atlas.bigmoe.chat.ConversationExport
import com.atlas.bigmoe.chat.ConversationExport.BlockKind
import java.io.File
import java.io.OutputStream

/**
 * A conversation as a formatted PDF, drawn with Android's own PdfDocument and StaticLayout (no new
 * dependency): US Letter pages, the title and export time at the top of the first page, a bold
 * speaker label with an accent bar for each turn, the message's Markdown as headings, lists,
 * bold, inline code and shaded code blocks, and page numbers.
 */
object ConversationPdf {
    private const val PAGE_W = 612
    private const val PAGE_H = 792
    private const val MARGIN = 54f
    private const val FOOTER_H = 30f
    private const val CONTENT_W = PAGE_W - 2 * MARGIN
    private const val BAR_W = 3f
    private const val INDENT = 12f

    private const val INK = 0xFF1A1A1A.toInt()
    private const val MUTED = 0xFF6B6B6B.toInt()
    private const val LINE = 0xFFD0D0D0.toInt()
    private const val USER_ACCENT = 0xFF2F6FD6.toInt()
    private const val ASSISTANT_ACCENT = 0xFF3C8C5A.toInt()
    private const val NOTE_ACCENT = 0xFFB07A1E.toInt()
    private const val CODE_BG = 0xFFF1F1F1.toInt()

    /** Writes the conversation [title] with its [turns] as a PDF to [out], dated [exportedAt]. */
    fun write(out: OutputStream, title: String, turns: List<ConversationExport.Turn>, exportedAt: String) {
        val doc = PdfDocument()
        try {
            Pages(doc, title.ifEmpty { "Untitled conversation" }, exportedAt).apply {
                turns.forEachIndexed { i, t -> turn(t, first = i == 0) }
                if (turns.isEmpty()) empty()
                finish()
            }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    private class Pages(val doc: PdfDocument, val title: String, val exportedAt: String) {
        var page: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var y = 0f
        var number = 0
        val bottom = PAGE_H - MARGIN - FOOTER_H

        val body = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textSize = 10.5f; typeface = Typeface.SANS_SERIF }
        val code = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textSize = 9f; typeface = Typeface.MONOSPACE }
        val speaker = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textSize = 11.5f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        fun newPage() {
            page?.let { footer(it); doc.finishPage(it) }
            number++
            val p = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, number).create())
            page = p
            canvas = p.canvas
            y = MARGIN
            if (number == 1) header()
        }

        fun header() {
            val c = canvas!!
            val t = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = INK; textSize = 18f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
            val tl = layout(title, t, CONTENT_W.toInt())
            c.save(); c.translate(MARGIN, y); tl.draw(c); c.restore()
            y += tl.height + 4f
            val s = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = MUTED; textSize = 9.5f }
            c.drawText("Exported " + exportedAt, MARGIN, y - s.ascent(), s)
            y += s.descent() - s.ascent() + 8f
            fill.color = LINE; fill.strokeWidth = 0.8f
            c.drawLine(MARGIN, y, PAGE_W - MARGIN, y, fill)
            y += 14f
        }

        fun finish() {
            if (page == null) newPage()
            page?.let { footer(it); doc.finishPage(it) }
            page = null
        }

        fun footer(p: PdfDocument.Page) {
            val s = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = MUTED; textSize = 9f; textAlign = Paint.Align.CENTER }
            p.canvas.drawText("Page " + number, PAGE_W / 2f, PAGE_H - MARGIN + 6f, s)
        }

        fun ensure(h: Float) {
            if (page == null) newPage()
            if (y + h > bottom && y > MARGIN + 1f) newPage()
        }

        fun empty() {
            val l = layout("(No messages)", TextPaint(body).apply { color = MUTED }, CONTENT_W.toInt())
            place(l, MARGIN, null, 0f)
        }

        fun turn(t: ConversationExport.Turn, first: Boolean) {
            if (page == null) newPage()
            if (!first) {
                // A subtle divider between turns, never left alone at the bottom of a page.
                if (y + 60f > bottom) newPage() else {
                    y += 8f
                    fill.color = LINE; fill.strokeWidth = 0.6f
                    canvas!!.drawLine(MARGIN, y, PAGE_W - MARGIN, y, fill)
                    y += 10f
                }
            }
            val accent = when { t.note -> NOTE_ACCENT; t.user -> USER_ACCENT; else -> ASSISTANT_ACCENT }
            val label = layout(t.speaker, speaker, (CONTENT_W - INDENT).toInt())
            val blocks = ConversationExport.blocks(t.text)
            // Keep the speaker label with the start of its first block.
            val firstH = blocks.firstOrNull()?.let { blockHeight(it) } ?: 0f
            ensure(label.height + 4f + minOf(firstH, 40f))
            val top = y
            place(label, MARGIN + INDENT, null, 0f)
            y += 3f
            blocks.forEach { block(it) }
            // The accent bar beside the turn, on each page the turn touches is not tracked; draw it for
            // the label's page segment only when the turn stayed on one page.
            if (canvas != null && y >= top) {
                fill.color = accent
                canvas!!.drawRect(MARGIN, top, MARGIN + BAR_W, maxOf(top + label.height, minOf(y, bottom)), fill)
            }
        }

        fun blockHeight(b: ConversationExport.Block): Float = when (b.kind) {
            BlockKind.CODE -> layout(b.text.ifEmpty { " " }, code, (CONTENT_W - INDENT - 16f).toInt()).height + 12f
            else -> layout(styled(b.text, b.kind == BlockKind.HEADING), body, CONTENT_W.toInt()).height.toFloat()
        }

        fun block(b: ConversationExport.Block) {
            when (b.kind) {
                BlockKind.PARAGRAPH -> {
                    place(layout(styled(b.text, false), body, (CONTENT_W - INDENT).toInt()), MARGIN + INDENT, null, 0f)
                    y += 6f
                }
                BlockKind.HEADING -> {
                    val size = when (b.level) { 1 -> 14f; 2 -> 13f; 3 -> 12f; else -> 11f }
                    val p = TextPaint(body).apply { textSize = size; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
                    y += 3f
                    place(layout(styled(b.text, true), p, (CONTENT_W - INDENT).toInt()), MARGIN + INDENT, null, 0f)
                    y += 4f
                }
                BlockKind.BULLET -> {
                    val left = INDENT + 10f + b.level * 14f
                    val l = layout(styled(b.text, false), body, (CONTENT_W - left - 14f).toInt())
                    val marker = layout(b.marker, body, 40)
                    place(l, MARGIN + left + 14f, marker, MARGIN + left)
                    y += 2f
                }
                BlockKind.CODE -> {
                    val l = layout(b.text.ifEmpty { " " }, code, (CONTENT_W - INDENT - 16f).toInt())
                    y += 2f
                    place(l, MARGIN + INDENT + 8f, null, 0f, pad = 6f, background = CODE_BG, bgLeft = MARGIN + INDENT, bgRight = PAGE_W - MARGIN)
                    y += 8f
                }
            }
        }

        /**
         * Draws [l] at [x], starting at the current y, splitting it across pages by whole lines so no
         * line is cut at a page break. [marker] is drawn beside the first line (a list bullet).
         */
        fun place(
            l: StaticLayout, x: Float, marker: StaticLayout?, markerX: Float,
            pad: Float = 0f, background: Int? = null, bgLeft: Float = 0f, bgRight: Float = 0f,
        ) {
            if (page == null) newPage()
            y += pad
            var line = 0
            while (line < l.lineCount) {
                val lineH = (l.getLineBottom(line) - l.getLineTop(line)).toFloat()
                if (y + lineH + pad > bottom) {
                    if (y > MARGIN + 1f) { newPage(); continue }
                }
                // How many lines fit on this page from here.
                var end = line
                val top = l.getLineTop(line)
                while (end < l.lineCount && y + (l.getLineBottom(end) - top) + pad <= bottom) end++
                if (end == line) end = line + 1 // a single line taller than a page: draw it anyway
                val segTop = l.getLineTop(line)
                val segBottom = l.getLineBottom(end - 1)
                val c = canvas!!
                if (background != null) {
                    fill.color = background
                    c.drawRect(bgLeft, y - pad, bgRight, y + (segBottom - segTop) + pad, fill)
                }
                c.save()
                c.clipRect(0f, y - 1f, PAGE_W.toFloat(), y + (segBottom - segTop) + 1f)
                c.translate(x, y - segTop)
                l.draw(c)
                c.restore()
                if (marker != null && line == 0) {
                    c.save(); c.translate(markerX, y); marker.draw(c); c.restore()
                }
                y += (segBottom - segTop).toFloat()
                line = end
                if (line < l.lineCount) newPage()
            }
            y += pad
        }
    }

    private fun layout(text: CharSequence, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, maxOf(20, width))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setLineSpacing(1.5f, 1f)
            .build()

    private fun styled(text: String, boldAll: Boolean): CharSequence {
        val sb = SpannableStringBuilder()
        for (s in ConversationExport.inline(text)) {
            val start = sb.length
            sb.append(s.text)
            val end = sb.length
            if (s.bold || boldAll) sb.setSpan(StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.italic) sb.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (s.code) {
                sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(BackgroundColorSpan(CODE_BG), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    /**
     * Saves [bytes] as [name] in the phone's Downloads folder. Android 10+ uses MediaStore.Downloads
     * (no permission); Android 8-9 writes to the public Downloads folder, which needs the
     * WRITE_EXTERNAL_STORAGE permission (asked for only when missing). Returns the saved file name.
     */
    fun saveToDownloads(ctx: Context, name: String, bytes: ByteArray): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw java.io.IOException("Downloads is not available.")
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw java.io.IOException("Could not write the file.")
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            // MediaStore may have renamed it to avoid a clash; report the name it kept.
            val saved = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            return saved ?: name
        }
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dir.exists() && !dir.mkdirs()) throw java.io.IOException("Downloads is not available.")
        val file = uniqueFile(dir, name)
        file.outputStream().use { it.write(bytes) }
        return file.name
    }

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        val stem = name.removeSuffix(".pdf")
        var n = 1
        while (f.exists()) { f = File(dir, stem + " (" + n + ").pdf"); n++ }
        return f
    }

}
