package com.goreecloud.ai.preview

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.util.concurrent.Executors

/** One piece of the open document. An invisible first character makes a backspace at the start noticeable. */
@Stable
internal class Piece(kind: Doc.Kind, text: String, level: Int = 0, rows: List<List<String>> = emptyList()) {
    val key = next++
    var kind by mutableStateOf(kind)
    var level by mutableIntStateOf(level)
    var value by mutableStateOf(TextFieldValue(EDGE + text, TextRange(EDGE.length + text.length)))
    val rows = rows.map { row -> mutableStateListOf(*row.toTypedArray()) }.toMutableStateList()
    val text: String get() = value.text.removePrefix(EDGE)
    /** What was just taken from the start of the line. Quick typing brings it back until the field has caught up. */
    var cut = ""
    /** The line that Enter just made. Quick typing can still land here before the cursor has moved there. */
    var made: Piece? = null
    fun block() = Doc.Block(kind, if (kind == Doc.Kind.LINE || kind == Doc.Kind.TABLE) "" else text, level, if (kind == Doc.Kind.TABLE) rows.map { it.toList() } else emptyList())
    companion object {
        const val EDGE = "\u200B"
        private var next = 0L
        fun of(block: Doc.Block) = Piece(block.kind, block.text, block.level, block.rows)
    }
}

/** The documents on this phone and the one being edited. Everything typed is saved by itself. */
@Stable
internal class DocDesk(context: Context) {
    private val store = DocStore(context.applicationContext)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private class Shot(val title: String, val body: String)

    var documents by mutableStateOf<List<DocStore.Saved>?>(null)
        private set
    var unreadable by mutableIntStateOf(0)
        private set
    var id by mutableStateOf<String?>(null)
        private set
    var title by mutableStateOf(TextFieldValue(""))
        private set
    val pieces = mutableStateListOf<Piece>()
    /** The piece with the cursor, and where the cursor should go next. */
    var here by mutableStateOf<Long?>(null)
    var wanted by mutableStateOf<Long?>(null)
    var saved by mutableStateOf(true)
        private set
    var problem by mutableStateOf<String?>(null)
    /** A change someone asked for, shown but not yet kept. [before] is what was there. */
    var before by mutableStateOf<Doc.Draft?>(null)
        private set
    var fresh by mutableStateOf<Set<Long>>(emptySet())
        private set
    private val undo = ArrayDeque<Shot>()
    var canUndo by mutableStateOf(false)
        private set
    private var last = Shot("", "")
    private val pause = Runnable { keep() }

    fun load() = io.execute {
        val found = try { store.list() } catch (_: Exception) { null }
        main.post { if (found != null) { documents = found.documents; unreadable = found.unreadable } }
    }

    fun body() = Doc.write(pieces.map { it.block() }.dropLastWhile { it.kind == Doc.Kind.TEXT && it.text.isBlank() })

    private fun show(name: String, body: String) {
        title = TextFieldValue(name, TextRange(name.length))
        pieces.clear()
        pieces.addAll(Doc.read(body).map { Piece.of(it) }.ifEmpty { listOf(Piece(Doc.Kind.TEXT, "")) })
        here = null
    }

    fun open(one: DocStore.Saved) {
        finish()
        id = one.id
        show(one.title, one.body)
        last = Shot(one.title, one.body)
        undo.clear(); canUndo = false; saved = true; problem = null; before = null; fresh = emptySet()
    }

    /** A new one is stored only once there is something in it. */
    fun start(name: String = "", body: String = "") {
        finish()
        id = DocStore.newId()
        show(name, body)
        last = Shot("", "")
        undo.clear(); canUndo = false; saved = true; problem = null; before = null; fresh = emptySet()
        if (body.isNotBlank()) keep() else wanted = pieces.first().key
    }

    fun rename(value: TextFieldValue) { val changed = value.text != title.text; title = value.copy(text = value.text.replace("\n", "").take(Doc.MAX_TITLE)); if (changed) touched() }

    fun touched() { saved = false; main.removeCallbacks(pause); main.postDelayed(pause, 900) }

    /** Saves what is on screen, and remembers the state before it for undo. */
    fun keep() {
        main.removeCallbacks(pause)
        // A proposal is never saved on its own, not even when the app is left.
        if (before != null) return
        val at = id ?: return
        val now = Shot(title.text, body())
        if (now.title == last.title && now.body == last.body) { saved = true; return }
        if (now.body.isBlank() && now.title.isBlank() && last.body.isEmpty() && last.title.isEmpty()) { saved = true; return }
        if (OpenRouterHistory.size(now.body) > Doc.MAX_BYTES) { problem = "This document is too long to save. Move part of it to a new document."; return }
        undo.addLast(last); if (undo.size > 100) undo.removeFirst()
        canUndo = true
        last = now
        write(at, now)
    }

    private fun write(at: String, shot: Shot) {
        val one = DocStore.Saved(at, shot.title, shot.body, System.currentTimeMillis())
        io.execute {
            val failed = try { store.put(one); null } catch (why: Exception) { why.message }
            main.post {
                if (id == at) { if (failed == null) { problem = null; saved = last === shot } else problem = "$failed. Copy what you need before leaving." }
                if (failed == null) documents = (listOf(one) + documents.orEmpty().filter { it.id != at })
            }
        }
    }

    fun undo() {
        keep()
        val back = undo.removeLastOrNull() ?: return
        canUndo = undo.isNotEmpty()
        last = back
        show(back.title, back.body)
        id?.let { write(it, back) }
    }

    fun finish() { if (before != null) reject(); keep(); id = null; pieces.clear(); here = null; before = null; fresh = emptySet() }

    fun remove(at: String, done: () -> Unit) {
        main.removeCallbacks(pause)
        if (id == at) { id = null; pieces.clear() }
        io.execute {
            val failed = try { store.remove(at); null } catch (_: Exception) { "That document could not be deleted." }
            main.post { problem = failed; load(); if (failed == null) done() }
        }
    }

    /** Shows a proposed version. Pieces that were not there before are marked. Nothing is saved until it is accepted. */
    fun propose(draft: Doc.Draft) {
        keep()
        val old = pieces.map { it.block() }.toHashSet()
        before = Doc.Draft(last.title, last.body)
        show(draft.title.ifBlank { last.title }, draft.body)
        // A first draft is all new, so marking it would say nothing.
        fresh = if (last.body.isBlank()) emptySet() else pieces.filter { it.block() !in old }.map { it.key }.toSet()
    }
    fun accept() { before = null; fresh = emptySet(); keep() }
    fun reject() { val back = before ?: return; before = null; fresh = emptySet(); show(back.title, back.body) }

    fun close() { keep(); io.shutdown() }

    // ---------------------------------------------------------------- Editing

    private fun at(piece: Piece) = pieces.indexOfFirst { it.key == piece.key }
    private fun put(piece: Piece, text: String, cursor: Int) { piece.value = TextFieldValue(Piece.EDGE + text, TextRange(Piece.EDGE.length + cursor)) }

    /** Everything typed into one piece comes through here: Enter splits it, a backspace at its start joins or simplifies it. */
    fun typed(piece: Piece, value: TextFieldValue) {
        val edge = Piece.EDGE.length
        if (!value.text.startsWith(Piece.EDGE)) {
            // Deleting at the start, or replacing everything at once.
            if (value.text == piece.text) back(piece) else { val rest = value.text.replace(Piece.EDGE, ""); put(piece, rest, minOf(value.selection.end, rest.length)); touched() }
            return
        }
        val sent = value.text.substring(edge)
        if (sent != piece.text && early(piece, sent, value.selection.end - edge)) return
        val behind = if (piece.cut.isNotEmpty() && sent.startsWith(piece.cut)) piece.cut.length else 0
        if (behind == 0) piece.cut = ""
        val words = sent.substring(behind)
        if ('\n' in words && piece.kind != Doc.Kind.CODE) { split(piece, words.replace(Piece.EDGE, "")); return }
        val start = maxOf(edge, value.selection.start - behind); val end = maxOf(edge, value.selection.end - behind)
        if (behind > 0) { val changed = words != piece.text; piece.value = TextFieldValue(Piece.EDGE + words, TextRange(start, end)); if (changed) touched(); return }
        val changed = value.text != piece.value.text
        piece.value = value.copy(selection = TextRange(start, end))
        if (changed) { shorthand(piece); touched() }
    }

    /** Letters typed right after Enter belong to the new line, even when its cursor is not there yet. */
    private fun early(piece: Piece, sent: String, cursor: Int): Boolean {
        val into = piece.made ?: return false
        val own = piece.text
        if (wanted != into.key || sent.length <= own.length || !sent.startsWith(own)) { piece.made = null; return false }
        put(piece, own, own.length)
        val more = sent.substring(own.length)
        if (more[0] == '\n') { val words = more.substring(1); typed(into, TextFieldValue(Piece.EDGE + words, TextRange(Piece.EDGE.length + (cursor - own.length - 1).coerceIn(0, words.length)))) }
        else { val from = into.value.selection.end; typed(into, TextFieldValue(into.value.text.substring(0, from) + more + into.value.text.substring(from), TextRange(from + more.length))) }
        return true
    }

    /** "- ", "1. ", "[] ", "# " and "> " at the start of a line do what people expect. */
    private fun shorthand(piece: Piece) {
        if (piece.kind != Doc.Kind.TEXT) return
        val text = piece.text
        val kind = when {
            text.startsWith("- ") || text.startsWith("* ") -> Doc.Kind.BULLET to 2
            text.startsWith("1. ") -> Doc.Kind.NUMBER to 3
            text.startsWith("[] ") -> Doc.Kind.TODO to 3
            text.startsWith("# ") -> Doc.Kind.BIG to 2
            text.startsWith("## ") -> Doc.Kind.SMALL to 3
            text.startsWith("> ") -> Doc.Kind.QUOTE to 2
            else -> return
        }
        piece.kind = kind.first
        piece.cut = text.substring(0, kind.second)
        put(piece, text.substring(kind.second), maxOf(0, piece.value.selection.end - Piece.EDGE.length - kind.second))
    }

    private fun split(piece: Piece, words: String) {
        val lines = words.split("\n")
        val index = at(piece)
        if (index < 0) return
        // Enter on an empty list item ends the list.
        if (lines.size == 2 && lines.all { it.isBlank() } && piece.kind != Doc.Kind.TEXT) { piece.kind = Doc.Kind.TEXT; piece.level = 0; put(piece, "", 0); touched(); return }
        put(piece, lines[0], lines[0].length)
        val kind = when (piece.kind) { Doc.Kind.DONE -> Doc.Kind.TODO; Doc.Kind.BIG, Doc.Kind.SMALL -> Doc.Kind.TEXT; else -> piece.kind }
        val added = lines.drop(1).take(Doc.MAX_BLOCKS - pieces.size).map { Piece(kind, it, piece.level) }
        if (added.isEmpty()) return
        pieces.addAll(index + 1, added)
        val into = added.last()
        if (lines.size == 2) put(into, lines[1], 0)
        wanted = into.key
        piece.made = into
        touched()
    }

    private fun back(piece: Piece) {
        put(piece, piece.text, 0)
        if (piece.kind.isList && piece.level > 0) { piece.level--; touched(); return }
        if (piece.kind != Doc.Kind.TEXT) { piece.kind = Doc.Kind.TEXT; touched(); return }
        val index = at(piece)
        if (index <= 0) return
        val above = pieces[index - 1]
        if (above.kind == Doc.Kind.LINE) { pieces.removeAt(index - 1); touched(); return }
        if (above.kind == Doc.Kind.TABLE) return
        val joint = above.text.length
        put(above, above.text + piece.text, joint)
        pieces.removeAt(index)
        wanted = above.key
        touched()
    }

    private fun current() = pieces.firstOrNull { it.key == here }

    /** Tapping the same style again returns to plain words. */
    fun style(kind: Doc.Kind) {
        val piece = current() ?: pieces.lastOrNull() ?: return
        if (piece.kind == Doc.Kind.TABLE || piece.kind == Doc.Kind.LINE) return
        piece.kind = if (piece.kind == kind || kind == Doc.Kind.TODO && piece.kind == Doc.Kind.DONE) Doc.Kind.TEXT else kind
        if (!piece.kind.isList) piece.level = 0
        touched()
    }

    /** Puts marks around the chosen words, or takes them away. */
    fun mark(sign: String) {
        val piece = current() ?: return
        if (piece.kind == Doc.Kind.CODE || piece.kind == Doc.Kind.TABLE || piece.kind == Doc.Kind.LINE) return
        val edge = Piece.EDGE.length
        val from = piece.value.selection.min - edge; val to = piece.value.selection.max - edge
        val text = piece.text
        val inside = text.substring(from, to)
        val around = from >= sign.length && text.startsWith(sign, from - sign.length) && text.startsWith(sign, to)
        val next = if (around) text.removeRange(to, to + sign.length).removeRange(from - sign.length, from) else text.substring(0, from) + sign + inside + sign + text.substring(to)
        val shift = if (around) -sign.length else sign.length
        piece.value = TextFieldValue(Piece.EDGE + next, TextRange(edge + from + shift, edge + to + shift))
        touched()
    }

    fun insert(kind: Doc.Kind) {
        if (pieces.size >= Doc.MAX_BLOCKS - 1) return
        val index = (current()?.let { at(it) } ?: pieces.lastIndex) + 1
        val made = if (kind == Doc.Kind.TABLE) Piece(kind, "", 0, listOf(listOf("", ""), listOf("", ""))) else Piece(kind, "")
        val after = Piece(Doc.Kind.TEXT, "")
        pieces.addAll(index, if (index >= pieces.size) listOf(made, after) else listOf(made))
        if (kind != Doc.Kind.TABLE) wanted = pieces.getOrNull(index + 1)?.key
        touched()
    }

    fun tick(piece: Piece) { piece.kind = if (piece.kind == Doc.Kind.DONE) Doc.Kind.TODO else Doc.Kind.DONE; touched() }
    fun delete(piece: Piece) { pieces.removeAll { it.key == piece.key }; if (pieces.isEmpty()) pieces.add(Piece(Doc.Kind.TEXT, "")); touched() }
    fun addRow(piece: Piece) { piece.rows.add(mutableStateListOf(*Array(piece.rows.first().size) { "" })); touched() }
    fun addColumn(piece: Piece) { if (piece.rows.first().size < Doc.MAX_COLUMNS) { piece.rows.forEach { it.add("") }; touched() } }
    fun number(piece: Piece): Int {
        var count = 1
        for (i in at(piece) - 1 downTo 0) { val one = pieces[i]; if (!one.kind.isList || one.level < piece.level) break; if (one.level == piece.level) { if (one.kind != Doc.Kind.NUMBER) break; count++ } }
        return count
    }
}
