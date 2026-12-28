package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val MARKS = Regex("\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*|(?<![*\\w])\\*(?=[^\\s*])([^*]+?)(?<=\\S)\\*(?![*\\w])|`([^`]+)`|~~(?=\\S)(.+?)(?<=\\S)~~")

/** Shows **bold** as bold. The marks are faint while the line is being edited and gone when it is not. */
private class Marked(private val faint: Color, private val editing: Boolean) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val found = MARKS.findAll(text.text).toList()
        if (found.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val spans = ArrayList<Triple<SpanStyle, Int, Int>>()
        val signs = ArrayList<IntRange>()
        found.forEach { match ->
            val size = if (match.value.startsWith("**") || match.value.startsWith("~~")) 2 else 1
            val style = when {
                match.value.startsWith("**") -> SpanStyle(fontWeight = FontWeight.Bold)
                match.value.startsWith("~~") -> SpanStyle(textDecoration = TextDecoration.LineThrough)
                match.value.startsWith("`") -> SpanStyle(fontFamily = FontFamily.Monospace)
                else -> SpanStyle(fontStyle = FontStyle.Italic)
            }
            spans += Triple(style, match.range.first + size, match.range.last + 1 - size)
            signs += match.range.first until match.range.first + size
            signs += match.range.last + 1 - size..match.range.last
        }
        if (editing) return TransformedText(buildAnnotatedString {
            append(text)
            spans.forEach { (style, from, to) -> addStyle(style, from, to) }
            signs.forEach { addStyle(SpanStyle(color = faint), it.first, it.last + 1) }
        }, OffsetMapping.Identity)
        // How far each place moves when the marks are left out.
        val shown = IntArray(text.length + 1)
        val real = ArrayList<Int>()
        var hidden = 0
        val gone = BooleanArray(text.length).also { all -> signs.forEach { range -> range.forEach { all[it] = true } } }
        for (i in text.indices) { shown[i] = i - hidden; if (gone[i]) hidden++ else real += i }
        shown[text.length] = text.length - hidden
        real += text.length
        return TransformedText(buildAnnotatedString {
            append(text.text.filterIndexed { i, _ -> !gone[i] })
            spans.forEach { (style, from, to) -> if (shown[to] > shown[from]) addStyle(style, shown[from], shown[to]) }
        }, object : OffsetMapping {
            override fun originalToTransformed(offset: Int) = shown[offset.coerceIn(0, text.length)]
            override fun transformedToOriginal(offset: Int) = real[offset.coerceIn(0, real.lastIndex)]
        })
    }
    override fun equals(other: Any?) = other is Marked && other.editing == editing && other.faint == faint
    override fun hashCode() = faint.hashCode() * 2 + if (editing) 1 else 0
}

/** One document: a title, the words, and at the bottom the tools for writing and asking for a change. */
@Composable
internal fun ConnectedChatActivity.DocumentPage(back: () -> Unit, rest: () -> Unit) {
    val p = palette
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val reviewing = docs.before != null
    Docked(top = { glass ->
        Row(Modifier.fillMaxWidth().frosted(glass, RectangleShape, p.canvas.copy(alpha = 0.82f), p.canvas).statusBarsPadding().then(pageSides).heightIn(min = 60.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = p.text, size = 24) { rest(); back() }
            Text(if (docs.problem != null) "Not saved" else if (reviewing) "Not saved yet" else if (docs.saved) "Saved on this phone" else "Saving", style = rowDetail, color = if (docs.problem != null) p.danger else p.soft,
                modifier = Modifier.weight(1f).padding(start = 8.dp).testTag("doc-state"))
            GlyphButton(R.drawable.gcai_glyph_undo, "Undo", "doc-undo", enabled = docs.canUndo && !reviewing && !docBusy, tint = p.text, size = 24) { docs.undo() }
            Box {
                GlyphButton(R.drawable.gcai_glyph_more, "Document options", "doc-options", tint = p.text, size = 24) { rest(); menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = p.raised, shape = RoundedCornerShape(20.dp)) {
                    DropdownMenuItem(text = { Text("Use in a new chat") }, enabled = !reviewing, onClick = { menu = false; useDocument() }, modifier = Modifier.testTag("doc-use"))
                    DropdownMenuItem(text = { Text("Share as text") }, enabled = !reviewing, onClick = { menu = false; shareDocument() }, modifier = Modifier.testTag("doc-share"))
                    DropdownMenuItem(text = { Text("Save a copy") }, enabled = !reviewing, onClick = { menu = false; exportDocument() }, modifier = Modifier.testTag("doc-export"))
                    DropdownMenuItem(text = { Text("Delete", color = p.danger) }, onClick = { menu = false; deleting = true }, modifier = Modifier.testTag("doc-delete"))
                }
            }
        }
    }, dock = { Column { DataLine(); DocumentDock(it, rest) } }) { room ->
        Box(Modifier.fillMaxSize().then(pageSides), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.fillMaxSize().widthIn(max = 720.dp).verticalScroll(rememberScrollState()).padding(room).padding(horizontal = 24.dp).padding(top = 10.dp, bottom = 30.dp).testTag("doc-page")) {
                val name = titleLine(32).copy(color = p.text)
                BasicTextField(docs.title, { docs.rename(it) }, readOnly = reviewing || docBusy, textStyle = name, cursorBrush = SolidColor(p.action), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp).testTag("doc-title").semantics { contentDescription = "Title" }, decorationBox = { field ->
                        Box { if (docs.title.text.isEmpty()) Text("Title", style = name, color = p.soft.copy(alpha = 0.6f)); field() } })
                docs.problem?.let { Notice(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                docs.pieces.forEach { piece -> key(piece.key) { PieceRow(piece, reviewing || docBusy) } }
                // Room to tap below the last line.
                if (!reviewing) Box(Modifier.fillMaxWidth().height(120.dp).clickable(interactionSource = null, indication = null) {
                    val last = docs.pieces.lastOrNull()
                    if (last == null || last.kind == Doc.Kind.TABLE || last.kind == Doc.Kind.LINE || last.kind == Doc.Kind.CODE) { docs.here = last?.key; docs.pieces.add(Piece(Doc.Kind.TEXT, "")) }
                    docs.wanted = docs.pieces.last().key
                }.semantics { contentDescription = "Write at the end" })
            }
        }
    }
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this document?") }, text = { Text("It is deleted from this phone. Copies in a backup stay.") },
        confirmButton = { TextButton(onClick = { deleting = false; docs.id?.let { id -> docs.remove(id) { openPage(ConnectedChatActivity.Page.HOME) } } }, modifier = Modifier.testTag("doc-delete-yes")) { Text("Delete", color = p.danger) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Keep") } })
}

@Composable
private fun ConnectedChatActivity.PieceRow(piece: Piece, locked: Boolean) {
    val p = palette
    val added = piece.key in docs.fresh
    val mark = if (added) Modifier.background(p.tint, RoundedCornerShape(8.dp)).semantics { stateDescription = "New or changed" } else Modifier
    when (piece.kind) {
        Doc.Kind.LINE -> Row(Modifier.fillMaxWidth().then(mark), verticalAlignment = Alignment.CenterVertically) {
            HorizontalDivider(Modifier.weight(1f).padding(vertical = 18.dp), color = p.line)
            if (!locked) GlyphButton(R.drawable.gcai_glyph_close, "Remove line", "doc-line-remove", tint = p.soft, size = 14) { docs.delete(piece) }
        }
        Doc.Kind.TABLE -> TablePiece(piece, locked, mark)
        else -> Row(Modifier.fillMaxWidth().padding(start = (piece.level * 20).dp).then(mark).padding(top = when (piece.kind) { Doc.Kind.BIG -> 14.dp; Doc.Kind.SMALL -> 10.dp; else -> 0.dp })) {
            when (piece.kind) {
                Doc.Kind.BULLET -> Text("•", fontSize = 18.sp, lineHeight = 27.sp, color = p.soft, modifier = Modifier.width(26.dp).padding(vertical = 5.dp))
                Doc.Kind.NUMBER -> Text("${docs.number(piece)}.", fontSize = 17.sp, lineHeight = 27.sp, color = p.soft, modifier = Modifier.widthIn(min = 26.dp).padding(vertical = 5.dp).padding(end = 6.dp))
                Doc.Kind.TODO, Doc.Kind.DONE -> Box(Modifier.offset(x = (-13).dp, y = (-2).dp).size(width = 46.dp, height = 37.dp).clickable(enabled = !locked, role = Role.Checkbox) { docs.tick(piece) }
                    .semantics { toggleableState = if (piece.kind == Doc.Kind.DONE) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off; contentDescription = piece.text }.testTag("doc-tick"), contentAlignment = Alignment.Center) {
                    val done = piece.kind == Doc.Kind.DONE
                    Box(Modifier.size(21.dp).background(if (done) p.action else Color.Transparent, RoundedCornerShape(5.dp)).border(2.dp, if (done) p.action else p.soft, RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
                        if (done) Glyph(R.drawable.gcai_glyph_check, p.onAction, size = 13) }
                }
                Doc.Kind.QUOTE -> Box(Modifier.padding(end = 14.dp).width(3.dp).height(37.dp).background(p.soft.copy(alpha = 0.5f), CircleShape))
                else -> {}
            }
            val style = when (piece.kind) {
                Doc.Kind.BIG -> titleLine(23)
                Doc.Kind.SMALL -> TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
                Doc.Kind.CODE -> TextStyle(fontSize = 15.sp, lineHeight = 22.sp, fontFamily = FontFamily.Monospace)
                Doc.Kind.DONE -> TextStyle(fontSize = 17.sp, lineHeight = 27.sp, textDecoration = TextDecoration.LineThrough)
                else -> TextStyle(fontSize = 17.sp, lineHeight = 27.sp)
            }.copy(color = if (piece.kind == Doc.Kind.DONE || piece.kind == Doc.Kind.QUOTE) p.soft else p.text)
            val focus = remember { FocusRequester() }
            var editing by remember { mutableStateOf(false) }
            LaunchedEffect(docs.wanted) { if (docs.wanted == piece.key) { withFrameNanos { }; try { focus.requestFocus() } catch (_: IllegalStateException) { }; docs.wanted = null } }
            BasicTextField(piece.value, { docs.typed(piece, it) }, readOnly = locked, textStyle = style, cursorBrush = SolidColor(p.action),
                visualTransformation = if (piece.kind == Doc.Kind.CODE) VisualTransformation.None else Marked(p.soft.copy(alpha = 0.55f), editing),
                keyboardOptions = KeyboardOptions(capitalization = if (piece.kind == Doc.Kind.CODE) KeyboardCapitalization.None else KeyboardCapitalization.Sentences),
                modifier = Modifier.weight(1f).then(if (piece.kind == Doc.Kind.CODE) Modifier.padding(vertical = 6.dp).background(p.well, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp) else Modifier.padding(vertical = 5.dp))
                    .focusRequester(focus).onFocusChanged { editing = it.isFocused; if (it.isFocused) docs.here = piece.key }.testTag("doc-line"),
                decorationBox = { field ->
                    Box {
                        if (piece.text.isEmpty() && docs.pieces.size == 1) Text("Write, or ask for a first draft below", style = style, color = p.soft.copy(alpha = 0.7f))
                        field()
                    }
                })
        }
    }
}

@Composable
private fun ConnectedChatActivity.TablePiece(piece: Piece, locked: Boolean, mark: Modifier) {
    val p = palette
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp).then(mark).testTag("doc-table")) {
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            piece.rows.forEachIndexed { r, row ->
                Row(Modifier.height(IntrinsicSize.Min)) {
                    row.forEachIndexed { c, cell ->
                        BasicTextField(cell, { row[c] = it.replace("\n", " "); docs.touched() }, readOnly = locked, textStyle = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, color = p.text, fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal),
                            cursorBrush = SolidColor(p.action), modifier = Modifier.width(if (row.size <= 2) 160.dp else 124.dp).padding(end = 12.dp, top = 9.dp, bottom = 9.dp).onFocusChanged { if (it.isFocused) docs.here = piece.key }
                                .testTag("doc-cell").semantics { contentDescription = "Row ${r + 1}, column ${c + 1}" }, decorationBox = { field -> Box { if (cell.isEmpty() && r == 0) Text("Heading", fontSize = 16.sp, lineHeight = 23.sp, color = p.soft.copy(alpha = 0.6f)); field() } })
                    }
                }
                HorizontalDivider(color = p.line)
            }
        }
        if (!locked) Row {
            TextButton(onClick = { docs.addRow(piece) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.testTag("doc-add-row")) { Text("Add row") }
            Spacer(Modifier.width(18.dp))
            if (piece.rows.first().size < Doc.MAX_COLUMNS) TextButton(onClick = { docs.addColumn(piece) }, contentPadding = PaddingValues(0.dp)) { Text("Add column") }
            Spacer(Modifier.weight(1f))
            GlyphButton(R.drawable.gcai_glyph_trash, "Remove table", "doc-table-remove", tint = p.soft, size = 20) { docs.delete(piece) }
        }
    }
}

@Composable
private fun ConnectedChatActivity.DocumentDock(backdrop: Backdrop, rest: () -> Unit) {
    val p = palette
    val soft = p.glass.soft
    val reviewing = docs.before != null
    Column(Modifier.fillMaxWidth().frosted(backdrop, RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp), p.glass.dock, p.glass.dock.copy(alpha = 1f), p.glass.rim).then(pageSides).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(top = 8.dp, bottom = 10.dp)) {
            docProblem?.let { Notice(it, Modifier.padding(horizontal = 24.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("doc-problem")) }
            if (reviewing) Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp).testTag("doc-review").semantics { liveRegion = LiveRegionMode.Polite }) {
                Text("Keep this change?", style = titleLine(20), color = p.text, modifier = Modifier.semantics { heading() })
                Text(if (docs.before?.body?.isBlank() == true) "This is a first draft. Nothing is saved yet." else if (docs.fresh.isEmpty()) "Parts were removed or moved. Nothing is saved yet." else "New and changed parts are marked. Nothing is saved yet.", style = MaterialTheme.typography.bodyMedium, color = soft, modifier = Modifier.padding(top = 3.dp, bottom = 12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { docs.accept() }, colors = quietButton(), modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("doc-accept")) { Text("Keep") }
                    Button(onClick = { docs.reject() }, colors = ButtonDefaults.buttonColors(containerColor = p.text.copy(alpha = 0.09f), contentColor = p.text), modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag("doc-reject")) { Text("Go back") }
                }
            } else {
                val now = docs.pieces.firstOrNull { it.key == docs.here }?.kind
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    Tool(R.drawable.gcai_glyph_style, "Heading", "doc-heading", now == Doc.Kind.BIG) { docs.style(Doc.Kind.BIG) }
                    Tool(R.drawable.gcai_glyph_bold, "Bold", "doc-bold", false) { docs.mark("**") }
                    Tool(R.drawable.gcai_glyph_list, "List", "doc-list", now == Doc.Kind.BULLET) { docs.style(Doc.Kind.BULLET) }
                    Tool(R.drawable.gcai_glyph_checkbox, "Checklist", "doc-check", now == Doc.Kind.TODO || now == Doc.Kind.DONE) { docs.style(Doc.Kind.TODO) }
                    Tool(R.drawable.gcai_glyph_numbers, "Numbered list", "doc-numbers", now == Doc.Kind.NUMBER) { docs.style(Doc.Kind.NUMBER) }
                    Tool(R.drawable.gcai_glyph_table, "Table", "doc-table-add", false) { docs.insert(Doc.Kind.TABLE) }
                    Tool(R.drawable.gcai_glyph_code, "Code", "doc-code", now == Doc.Kind.CODE) { docs.style(Doc.Kind.CODE) }
                }
                val writing = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, color = p.text)
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(docAsk, { if (it.text.length <= 4_000) docAsk = it }, enabled = !docBusy, maxLines = 4, textStyle = writing, cursorBrush = SolidColor(p.action), modifier = Modifier.weight(1f).testTag("doc-ask"), decorationBox = { field ->
                        Box(Modifier.heightIn(min = 48.dp).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                            if (docAsk.text.isEmpty()) Text(if (docBusy) "Writing it" else if (docs.pieces.all { it.text.isBlank() && it.kind != Doc.Kind.TABLE }) "Ask for a first draft" else "Ask for a change", style = writing, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            field()
                        } })
                    val ready = docAsk.text.isNotBlank() && foreground
                    IconButton(onClick = { if (docBusy) stopDocument() else { rest(); askDocument() } }, enabled = docBusy || ready, modifier = Modifier.size(58.dp).diamond(if (docBusy || ready) p.action else soft.copy(alpha = 0.16f)).testTag("doc-send")) {
                        Icon(androidx.compose.ui.res.painterResource(if (docBusy) R.drawable.gcai_glyph_stop else R.drawable.gcai_glyph_send), contentDescription = if (docBusy) "Stop" else "Ask", tint = if (docBusy || ready) p.onAction else soft, modifier = Modifier.size(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun Tool(icon: Int, name: String, tag: String, on: Boolean, onClick: () -> Unit) {
    val p = palette
    Box(Modifier.size(48.dp).clip(CircleShape).background(if (on) p.text.copy(alpha = 0.10f) else Color.Transparent).clickable(role = Role.Button, onClickLabel = name, onClick = onClick).semantics { contentDescription = name; selected = on }.testTag(tag), contentAlignment = Alignment.Center) {
        Glyph(icon, p.text, size = 22) }
}
