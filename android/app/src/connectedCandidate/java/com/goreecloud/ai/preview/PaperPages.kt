package com.goreecloud.ai.preview

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import java.io.ByteArrayOutputStream

/**
 * Draws a document on pages of US Letter and gives back the PDF. Android does the drawing, so every script the phone
 * can show works. The words stay words: they can be searched and copied. Measures are points, 72 to an inch.
 */
internal object PaperPages {
    class Paper(val bytes: ByteArray, val pages: Int)

    private const val WIDE = 612; private const val HIGH = 792; private const val EDGE = 65f; private const val ROOM = WIDE - 2 * EDGE; private const val END = HIGH - EDGE
    private const val MOST = 300
    private val ink = Color.parseColor("#" + OfficeFiles.INK); private val green = Color.parseColor("#" + OfficeFiles.GREEN); private val soft = Color.parseColor("#" + OfficeFiles.SOFT)
    private val rule = Color.parseColor("#" + OfficeFiles.LINE); private val mist = Color.parseColor("#" + OfficeFiles.MIST)

    fun draw(title: String, blocks: List<Doc.Block>): Paper = Desk().run {
        if (title.isNotEmpty()) words(marked(title), pen(23f, green, bold = true), after = 14f, together = 60f)
        val counts = IntArray(Doc.MAX_LEVEL + 1); var listed = false
        for (one in blocks) {
            if (full()) break
            if (!one.kind.isList) { counts.fill(0); if (listed) y += 5f }
            listed = one.kind.isList
            when (one.kind) {
                Doc.Kind.BIG -> { if (!fresh) y += 11f; words(marked(one.text), pen(15.5f, green, bold = true), after = 6f, together = 48f) }
                Doc.Kind.SMALL -> { if (!fresh) y += 7f; words(marked(one.text), pen(12.5f, ink, bold = true), after = 4f, together = 42f) }
                Doc.Kind.BULLET, Doc.Kind.NUMBER, Doc.Kind.TODO, Doc.Kind.DONE -> {
                    val x = 18f + one.level * 18f
                    for (deeper in one.level + 1..Doc.MAX_LEVEL) counts[deeper] = 0
                    if (one.kind == Doc.Kind.NUMBER) counts[one.level]++
                    words(marked(one.text), pen(), x, after = 4f) { canvas, top, line -> sign(canvas, one, counts[one.level], EDGE + x, top, line) }
                }
                Doc.Kind.QUOTE -> words(marked(one.text), pen(11f, soft), 16f, after = 9f, behind = { canvas, top, bottom -> canvas.drawRect(EDGE, top, EDGE + 2.5f, bottom, fill(rule)) })
                Doc.Kind.CODE -> { y += 3f; words(one.text, pen(9f, ink).apply { typeface = Typeface.MONOSPACE }, 8f, after = 11f, behind = { canvas, top, bottom -> canvas.drawRect(EDGE, top - 4f, EDGE + ROOM, bottom + 4f, fill(mist)) }) }
                Doc.Kind.TABLE -> table(one.rows)
                Doc.Kind.LINE -> { need(20f); page().canvas.drawRect(EDGE, y + 7f, EDGE + ROOM, y + 7.8f, fill(rule)); y += 18f }
                else -> words(marked(one.text), pen(), after = 8f)
            }
        }
        finish()
    }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private fun pen(size: Float = 11f, color: Int = ink, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        textSize = size; this.color = color; typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT }

    private fun marked(text: String): CharSequence = SpannableStringBuilder().also { out ->
        InlineMarks.parse(text).forEach { span ->
            val from = out.length; out.append(span.text)
            fun set(what: Any) { if (out.length > from) out.setSpan(what, from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            if (span.bold && span.italic) set(StyleSpan(Typeface.BOLD_ITALIC)) else if (span.bold) set(StyleSpan(Typeface.BOLD)) else if (span.italic) set(StyleSpan(Typeface.ITALIC))
            if (span.code) set(TypefaceSpan("monospace"))
        }
    }
    private fun laid(text: CharSequence, pen: TextPaint, wide: Float, right: Boolean = false): StaticLayout = StaticLayout.Builder.obtain(text, 0, text.length, pen, wide.toInt().coerceAtLeast(8))
        .setAlignment(if (right) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.18f).setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE).build()
    /** Some lines of a text as a text of their own, so that nothing of the other lines is on the page, not even unseen. */
    private fun lines(all: StaticLayout, from: Int, until: Int, right: Boolean = false) =
        if (from == 0 && until == all.lineCount) all else laid(all.text.subSequence(all.getLineStart(from), all.getLineEnd(until - 1)).trimEnd('\n'), all.paint, all.width.toFloat(), right)

    /** What stands before an item: a dot, its number, or a box that can be ticked. */
    private fun sign(canvas: Canvas, one: Doc.Block, number: Int, x: Float, top: Float, line: Float) {
        val middle = top + line * .47f
        when (one.kind) {
            Doc.Kind.NUMBER -> pen().let { it.textAlign = Paint.Align.RIGHT; canvas.drawText("$number.", x - 5f, top - it.ascent() + .6f, it) }
            Doc.Kind.BULLET -> canvas.drawCircle(x - 9f, middle, if (one.level == 0) 1.9f else 1.5f, fill(green))
            else -> {
                val box = RectF(x - 14f, middle - 4.6f, x - 4.8f, middle + 4.6f)
                val line1 = fill(green).apply { style = Paint.Style.STROKE; strokeWidth = 1f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
                canvas.drawRoundRect(box, 2f, 2f, line1)
                if (one.kind == Doc.Kind.DONE) canvas.drawPath(Path().apply { moveTo(box.left + 2.2f, middle + .2f); lineTo(box.left + 4f, middle + 2.2f); lineTo(box.right - 2f, middle - 2.4f) }, line1.apply { strokeWidth = 1.4f })
            }
        }
    }

    private class Desk {
        private val book = PdfDocument(); private var open: PdfDocument.Page? = null; private var pages = 0
        var y = EDGE
        val fresh get() = y <= EDGE + .5f
        fun full() = pages > MOST
        fun page() = open ?: book.startPage(PdfDocument.PageInfo.Builder(WIDE, HIGH, ++pages).create()).also { open = it; y = EDGE }
        fun next() {
            val now = open ?: return
            if (pages > 1) pen(9f, soft).let { it.textAlign = Paint.Align.CENTER; now.canvas.drawText(pages.toString(), WIDE / 2f, HIGH - 32f, it) }
            book.finishPage(now); open = null; y = EDGE; page()
        }
        fun need(high: Float) { page(); if (!fresh && y + high > END) next() }

        fun words(text: CharSequence, pen: TextPaint, indent: Float = 0f, after: Float, together: Float = 0f, behind: ((Canvas, Float, Float) -> Unit)? = null, lead: ((Canvas, Float, Float) -> Unit)? = null) {
            val all = laid(text, pen, ROOM - indent - if (behind != null) 6f else 0f)
            need(together.coerceAtLeast(all.getLineBottom(0).toFloat()))
            var from = 0
            while (from < all.lineCount && !full()) {
                val start = all.getLineTop(from)
                var until = from + 1
                while (until < all.lineCount && y + all.getLineBottom(until) - start <= END) until++
                // One line of a paragraph does not stand alone at the top of a page when its neighbor can come along.
                if (until == all.lineCount - 1 && until - from > 2) until--
                val part = lines(all, from, until); val high = (all.getLineBottom(until - 1) - start).toFloat(); val canvas = page().canvas
                behind?.invoke(canvas, y, y + high)
                canvas.save(); canvas.translate(EDGE + indent, y); part.draw(canvas); canvas.restore()
                if (from == 0) lead?.invoke(canvas, y, all.getLineBottom(0).toFloat())
                y += high; from = until
                if (from < all.lineCount) next()
            }
            y += after
        }

        fun table(rows: List<List<String>>) {
            if (rows.isEmpty() || rows[0].isEmpty()) return
            val count = rows[0].size; val pad = 5f
            val right = BooleanArray(count) { OfficeFiles.figures(rows, it) }
            fun text(row: Int, column: Int) = rows[row].getOrNull(column).orEmpty()
            fun pen(row: Int) = pen(10f, if (row == 0) Color.WHITE else ink, row == 0)
            // Every column is as wide as its longest cell asks for, and never narrower than its longest word needs, as far as the page allows.
            val asked = FloatArray(count) { c -> rows.indices.maxOf { pen(it).measureText(marked(text(it, c)).toString()) }.coerceIn(24f, ROOM * .6f) + 2 * pad + 2f }
            val least = FloatArray(count) { c -> rows.indices.maxOf { r -> marked(text(r, c)).toString().split(' ').maxOf { pen(r).measureText(it) } }.coerceIn(16f, ROOM / count - 2 * pad - 2f) + 2 * pad + 2f }
            val spare = asked.sum() - ROOM
            val wide = if (spare <= 0) FloatArray(count) { asked[it] - spare / count } else { val give = asked.indices.map { (asked[it] - least[it]).coerceAtLeast(0f) }; val sum = give.sum().coerceAtLeast(1f)
                FloatArray(count) { asked[it] - give[it] * (spare / sum) } }
            y += 3f
            fun row(index: Int) {
                val cells = List(count) { c -> laid(marked(text(index, c)), pen(index), wide[c] - 2 * pad, right[c]) }
                val whole = cells.maxOf { it.height } + 2 * pad
                if (y + whole > END && !fresh && whole <= (END - EDGE) / 2) { next(); if (index > 0) row(0) }
                val from = IntArray(count)
                while (cells.indices.any { from[it] < cells[it].lineCount } && !full()) {
                    val until = IntArray(count) { c -> var last = from[c]; while (last < cells[c].lineCount && y + 2 * pad + cells[c].getLineBottom(last) - cells[c].getLineTop(from[c]) <= END) last++; last }
                    if (until.contentEquals(from)) { if (fresh) break; next(); continue }
                    val canvas = page().canvas
                    val high = cells.indices.maxOf { if (until[it] > from[it]) cells[it].getLineBottom(until[it] - 1) - cells[it].getLineTop(from[it]) else 0 } + 2 * pad
                    if (index == 0) canvas.drawRect(EDGE, y, EDGE + ROOM, y + high, fill(green)) else canvas.drawRect(EDGE, y + high - .6f, EDGE + ROOM, y + high, fill(rule))
                    var x = EDGE
                    cells.forEachIndexed { c, cell -> if (until[c] > from[c]) { canvas.save(); canvas.translate(x + pad, y + pad); lines(cell, from[c], until[c], right[c]).draw(canvas); canvas.restore() }; x += wide[c]; from[c] = until[c] }
                    y += high
                    if (cells.indices.any { from[it] < cells[it].lineCount }) next()
                }
            }
            need(60f)
            rows.indices.forEach { if (!full()) row(it) }
            y += 13f
        }

        fun finish(): Paper {
            page(); val now = open!!
            if (pages > 1) pen(9f, soft).let { it.textAlign = Paint.Align.CENTER; now.canvas.drawText(pages.toString(), WIDE / 2f, HIGH - 32f, it) }
            book.finishPage(now)
            val out = ByteArrayOutputStream(); book.writeTo(out); book.close()
            return Paper(out.toByteArray(), pages)
        }
    }
}
