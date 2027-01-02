package com.goreecloud.ai.preview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A project while it is being made or changed. Nothing is stored until it is saved. */
internal class ProjectEdit(val existing: WorkspaceStore.Project?, start: String) {
    var name by mutableStateOf(existing?.name.orEmpty())
    var description by mutableStateOf(existing?.description.orEmpty())
    var glyph by mutableStateOf(existing?.glyph ?: "folder")
    var color by mutableStateOf(start)
}

/** The project's picture, oversized behind its name. Both painted parts share one place, so it looks like one. */
@Composable
internal fun Modifier.behindName(glyph: String, side: Dp, past: Dp, top: Dp, hidden: () -> Boolean = { false }, lift: () -> Float): Modifier {
    val context = LocalContext.current
    val icon = remember(glyph) { ProjectIcons.find(context, glyph) }
    val color = palette.watermark
    return clipToBounds().drawBehind {
        if (!hidden()) drawIcon(icon, color, Offset(size.width - side.toPx() + past.toPx(), top.toPx() - lift()), side.toPx())
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConnectedChatActivity.ProjectPage(project: WorkspaceStore.Project, back: () -> Unit, rest: () -> Unit) {
    val p = palette
    val list = rememberLazyListState()
    val big = tab == ConnectedChatActivity.Tab.CHATS
    val side = if (big) 320.dp else 210.dp
    val past = if (big) 96.dp else 44.dp
    val label = if (tab == ConnectedChatActivity.Tab.FILES) "Files" else "Instructions"
    val bar = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this) + 56.dp.toPx() }
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 90 } }
    var menu by remember { mutableStateOf(false) }
    Docked(dock = { if (tab == ConnectedChatActivity.Tab.INSTRUCTIONS) SaveInstructions(it, rest) else if (tab == ConnectedChatActivity.Tab.CHATS) NewChatHere(project, it, rest) }) { room -> Column(Modifier.fillMaxSize()) {
        FieldBar(Modifier.behindName(project.glyph, side, past, (-6).dp, { list.firstVisibleItemIndex > 0 }) { list.firstVisibleItemScrollOffset.toFloat() }) {
            GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = p.onField, size = 24, onClick = back)
            Text(if (scrolled) (if (big) project.name else label) else "", style = titleLine(20), color = p.onField, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            Box {
                GlyphButton(R.drawable.gcai_glyph_more, "Project options", "project-options", enabled = !diskBusy, tint = p.onField, size = 24) { rest(); menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = p.raised, shape = RoundedCornerShape(20.dp)) {
                    MenuLine(if (isPinned(project)) "Unpin project" else "Pin project", if (isPinned(project)) R.drawable.gcai_glyph_unpin else R.drawable.gcai_glyph_pinned) { menu = false; turnPin(project) }
                    MenuLine("Edit project", R.drawable.gcai_glyph_edit) { menu = false; afterInstructions { startEditor(project) } }
                    MenuLine("Tools", R.drawable.gcai_glyph_tools) { menu = false; afterInstructions { openPage(ConnectedChatActivity.Page.PROJECT_TOOLS) } }
                    MenuLine("Drafts", R.drawable.gcai_glyph_edit) { menu = false; afterInstructions { openWorkspace(project.id) } }
                    MenuLine("Delete project", R.drawable.gcai_glyph_trash, p.danger) { menu = false; deletingProject = project }
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("project-page"), state = list, contentPadding = PaddingValues(bottom = room.calculateBottomPadding() + 12.dp)) {
            item(key = "name") {
                Column(Modifier.fillMaxWidth().background(p.field).behindName(project.glyph, side, past, (-6).dp) { bar }
                    .then(pageSides).padding(start = 24.dp, end = 24.dp, top = if (big) 56.dp else 10.dp, bottom = if (big) 26.dp else 20.dp)) {
                    if (!big) Text(project.name, fontSize = 15.sp, lineHeight = 20.sp, color = p.onFieldSoft)
                    Text(if (big) project.name else label, style = titleLine(if (big) 38 else 30), color = p.onField, maxLines = 3, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }.testTag("project-name"))
                    if (big && project.description.isNotBlank()) Text(project.description, style = MaterialTheme.typography.bodyLarge, color = p.onFieldSoft,
                        maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                }
            }
            if (big) item(key = "belongings") { Belongings(project, rest) }
            when (tab) {
                ConnectedChatActivity.Tab.CHATS -> {
                    val inside = chats.filter { it.project == project.id && !it.archived }.sortedByDescending { it.pinned }
                    item(key = "space") { PageTitle("Chats", Modifier.then(pageSides).padding(top = 24.dp, bottom = 4.dp), 20) }
                    items(inside, key = { it.id }) { Box(pageSides) { ChatRow(it, ConnectedChatActivity.Page.PROJECT, showProject = false, rest) } }
                    if (inside.isEmpty()) item(key = "none") {
                        Text("No chats here yet. Start one below, or move a chat here from its menu.",
                            style = MaterialTheme.typography.bodyLarge, color = p.soft, modifier = pageSides.padding(horizontal = 24.dp, vertical = 10.dp))
                    }
                }
                ConnectedChatActivity.Tab.FILES -> fileList(this@ProjectPage)
                ConnectedChatActivity.Tab.INSTRUCTIONS -> item(key = "instructions") { Instructions(project) }
            }
        }
    } }
}

/** Everything that belongs to the project, one line each. */
@Composable
private fun ConnectedChatActivity.Belongings(project: WorkspaceStore.Project, rest: () -> Unit) = Column(pageSides) {
    @Composable fun line(icon: Int, title: String, detail: String, tag: String, open: () -> Unit) = FactRow(Modifier.clickable(role = Role.Button) { rest(); open() }.testTag("project-tab-" + tag), icon, title, detail) { Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18) }
    val here = shelf.servers.orEmpty().filter { (it.project == McpDefinitionStore.PERSONAL || it.project == project.id) && it.server.on && shelf.uses(it, project.id) }.map { it.service?.label?.removePrefix("GoreeCloud ") ?: it.place.label }.distinct()
    line(R.drawable.gcai_glyph_words, "Instructions", project.instructions.trim().lineSequence().firstOrNull()?.let { if (it.length > 60) it.take(59).trim() + "\u2026" else it }?.ifEmpty { null } ?: "How it should answer here", "instructions") { tab = ConnectedChatActivity.Tab.INSTRUCTIONS }
    val all = files?.items.orEmpty()
    line(R.drawable.gcai_glyph_files, "Files", if (files == null) "" else if (all.isEmpty()) "Nothing added yet" else "${all.count { it.on }} of ${all.size} are used", "files") { tab = ConnectedChatActivity.Tab.FILES }
    line(R.drawable.gcai_glyph_plugins, "Tools", if (here.isEmpty()) "None" else if (here.size <= 2) here.joinToString(" and ") else here.take(2).joinToString(", ") + " and ${here.size - 2} more", "tools") { openPage(ConnectedChatActivity.Page.PROJECT_TOOLS) }
    line(R.drawable.gcai_glyph_prompts, "Prompts", promptsSaid(promptsOf(project.id).size), "prompts") { openPage(ConnectedChatActivity.Page.PROJECT_PROMPTS) }
    line(R.drawable.gcai_glyph_brain, "Memory and cache", memorySaid(project.id), "memory") { openPage(ConnectedChatActivity.Page.PROJECT_MEMORY) }
}

internal fun kindIcon(kind: String) = when (kind) {
    "md" -> R.drawable.gcai_glyph_kind_md
    "csv" -> R.drawable.gcai_glyph_kind_csv
    "doc" -> R.drawable.gcai_glyph_kind_doc
    "pdf" -> R.drawable.gcai_glyph_kind_pdf
    Attachment.SOUND -> R.drawable.gcai_glyph_wave
    Attachment.VIDEO -> R.drawable.gcai_glyph_film
    "code" -> R.drawable.gcai_glyph_kind_code
    else -> R.drawable.gcai_glyph_kind_txt
}

private fun pages(count: Int) = if (count == 1) "1 page" else "%,d pages".format(count)

private fun androidx.compose.foundation.lazy.LazyListScope.fileList(app: ConnectedChatActivity) = with(app) {
    val listing = files
    val limit = OpenRouterRequest.MAX_SOURCE_BYTES
    item(key = "about") {
        val used = sentBytes()
        Column(pageSides.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 12.dp)) {
            Text("The model reads the files you switch on with every message in this project.", style = TextStyle(fontSize = 17.sp, lineHeight = 25.sp), color = palette.text)
            val part = (ProjectFiles.pagesFor(used).toFloat() / ProjectFiles.pagesFor(limit)).coerceIn(0f, 1f)
            Box(Modifier.padding(top = 14.dp).fillMaxWidth().height(8.dp).clip(CircleShape).background(palette.raised)
                .semantics { contentDescription = "${(part * 100).toInt()} percent of the limit" }) {
                Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(palette.action, CircleShape))
            }
            Text("About ${ProjectFiles.pagesFor(used)} of ${ProjectFiles.pagesFor(limit)} pages sent with each message", style = rowDetail, color = palette.soft,
                modifier = Modifier.padding(top = 7.dp).testTag("project-files-used"))
        }
    }
    items(listing?.items.orEmpty(), key = { it.id }) { item ->
        val fits = item.on || sentBytes() + item.bytes <= limit
        Row(pageSides.fillMaxWidth().clickable(enabled = !diskBusy, role = Role.Button, onClickLabel = "Show what is read from " + item.name) { showFile(item) }
            .testTag("project-file").padding(start = 24.dp, end = 24.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(kindIcon(item.kind), if (item.on) palette.action else palette.soft, size = 30)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(item.name, style = rowTitle, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(pages(item.pages()) + when { fits -> ""; item.bytes > limit -> ", too long to send"; else -> ", no room left" }, style = rowDetail, color = palette.soft)
            }
            Switch(checked = item.on, enabled = !diskBusy && fits, onCheckedChange = { turnFile(item, it) },
                modifier = Modifier.testTag("project-file-switch").semantics { contentDescription = "Send " + item.name })
        }
    }
    item(key = "add") {
        Row(Modifier.fillMaxWidth().clickable(enabled = !diskBusy, role = Role.Button) { chooseFiles() }.then(pageSides).heightIn(min = 56.dp)
            .padding(horizontal = 24.dp).testTag("project-add-files"), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) { Glyph(R.drawable.gcai_glyph_plus, palette.action, size = 24) }
            Text("Add files", style = rowTitle.copy(fontWeight = FontWeight.SemiBold), color = palette.action, modifier = Modifier.padding(start = 14.dp))
        }
    }
    item(key = "note") {
        if ((listing?.unreadable ?: 0) > 0) Notice("${listing?.unreadable} file(s) cannot be read on this phone, so messages in this project are held until they are removed.",
            pageSides.padding(horizontal = 24.dp)) { TextButton(enabled = !diskBusy, onClick = { removeUnreadable() }) { Text("Remove") } }
        Text("Text, Word, PDF and code. Only the words are kept, encrypted on this phone. They go to the AI you use only while switched on.",
            style = TextStyle(fontSize = 14.sp, lineHeight = 21.sp), color = palette.soft, modifier = pageSides.padding(horizontal = 24.dp, vertical = 12.dp))
    }
}

@Composable
private fun ConnectedChatActivity.Instructions(project: WorkspaceStore.Project) {
    val p = palette
    val value = newInstructions ?: project.instructions
    val writing = TextStyle(fontSize = 19.sp, lineHeight = 29.sp, color = p.text)
    Column(pageSides.padding(horizontal = 24.dp, vertical = 20.dp)) {
        Text("Every chat in this project follows these.", style = TextStyle(fontSize = 14.sp, lineHeight = 21.sp), color = p.soft)
        BasicTextField(value, { if (it.length <= OpenRouterRequest.MAX_INSTRUCTION_BYTES) newInstructions = if (it == project.instructions) null else it },
            textStyle = writing, cursorBrush = SolidColor(p.action),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 240.dp).testTag("project-instructions").semantics { contentDescription = "Project instructions" },
            decorationBox = { field ->
                Box {
                    if (value.isEmpty()) Text("Write how you want to be answered here. For example: Use plain words. Give the safest option first.", style = writing, color = p.soft)
                    field()
                }
            })
    }
}

@Composable
private fun ConnectedChatActivity.NewChatHere(project: WorkspaceStore.Project, backdrop: Backdrop, rest: () -> Unit) = Column(Modifier.fillMaxWidth()
    .frosted(backdrop, RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp), palette.glass.dock, palette.glass.dock.copy(alpha = 1f), palette.glass.rim).padding(top = 6.dp)) {
    StatusLines(pageSides.padding(horizontal = 24.dp))
    Box(Modifier.then(pageSides).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 16.dp)) {
        GuideButton("New chat in " + project.name, "project-new-chat") { rest(); newChatIn(project.id) } }
}

@Composable
private fun ConnectedChatActivity.SaveInstructions(backdrop: Backdrop, rest: () -> Unit) = Column(Modifier.fillMaxWidth()
    .frosted(backdrop, RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp), palette.glass.dock, palette.glass.dock.copy(alpha = 1f), palette.glass.rim).padding(top = 6.dp)) {
    StatusLines(pageSides.padding(horizontal = 24.dp))
    Row(Modifier.fillMaxWidth().then(pageSides).navigationBarsPadding().padding(start = 24.dp, end = 18.dp, top = 10.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Sent word for word. Keep private details out.", style = TextStyle(fontSize = 14.sp, lineHeight = 21.sp), color = palette.glass.soft, modifier = Modifier.weight(1f).padding(end = 16.dp))
        Button(enabled = newInstructions != null && !diskBusy, onClick = { rest(); saveInstructions() }, colors = quietButton(), contentPadding = PaddingValues(horizontal = 26.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag("project-save-instructions")) { Text(if (newInstructions == null) "Saved" else "Save", style = MaterialTheme.typography.titleMedium) }
    }
}

/** Name, color and picture on one screen. The top is the project exactly as it will look. */
@Composable
internal fun ConnectedChatActivity.EditPage(edit: ProjectEdit, back: () -> Unit) {
    val p = palette
    val context = LocalContext.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    if (choosing) return IconPage(edit) { choosing = false }
    val fits = remember(edit.name) { projectIconFits(context, edit.name) }
    var mixing by remember { mutableStateOf(false) }
    if (mixing) OwnColorSheet(edit) { mixing = false }
    val list = rememberLazyListState()
    val bar = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this) + 56.dp.toPx() }
    Column(Modifier.fillMaxSize().imePadding()) {
        FieldBar(Modifier.behindName(edit.glyph, 250.dp, 40.dp, 22.dp, { list.firstVisibleItemIndex > 0 }) { list.firstVisibleItemScrollOffset.toFloat() }) {
            GlyphButton(R.drawable.gcai_glyph_close, "Close", "connected-back", tint = p.onField, size = 24, onClick = back)
            Spacer(Modifier.weight(1f))
            Button(enabled = edit.name.isNotBlank() && !diskBusy, onClick = { saveEditor() }, contentPadding = PaddingValues(horizontal = 22.dp),
                colors = ButtonDefaults.buttonColors(containerColor = p.onField, contentColor = p.field, disabledContainerColor = p.watermark, disabledContentColor = p.onFieldSoft),
                modifier = Modifier.heightIn(min = 48.dp).padding(end = 6.dp).testTag("project-save")) {
                Text(if (edit.existing == null) "Create" else "Save", style = MaterialTheme.typography.titleMedium)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("project-editor"), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "name") {
                Column(Modifier.fillMaxWidth().background(p.field).behindName(edit.glyph, 250.dp, 40.dp, 22.dp) { bar }.then(pageSides)
                    .padding(start = 24.dp, end = 24.dp, top = 30.dp, bottom = 22.dp)) {
                    FieldLine(edit.name, "Project name", titleLine(36).copy(color = p.onField), 1, "project-name-field") { if (it.length <= 60) edit.name = it.replace('\n', ' ') }
                    Box(Modifier.padding(top = 4.dp, bottom = 12.dp).fillMaxWidth().height(2.dp).background(p.onField.copy(alpha = 0.45f)))
                    FieldLine(edit.description, "What it is for (optional)", MaterialTheme.typography.bodyLarge.copy(color = p.onField), 3, "project-description-field") {
                        if (it.length <= 300) edit.description = it }
                }
            }
            if (failure != null) item(key = "problem") { StatusLines(pageSides.padding(horizontal = 24.dp, vertical = 8.dp)) }
            item(key = "colors") {
                Column(pageSides.padding(start = 18.dp, end = 18.dp, top = 16.dp)) {
                    RoomColors.VALUES.toList().chunked(6).forEachIndexed { line, colors ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            colors.forEachIndexed { i, color -> ColorDot(color, RoomColors.NAMES[line * 6 + i], edit.color.equals(color, true)) { edit.color = color } }
                        }
                    }
                }
            }
            item(key = "own") {
                val own = RoomColors.VALUES.none { it.equals(edit.color, true) }
                Row(pageSides.fillMaxWidth().clickable(role = Role.Button) { mixing = true }.heightIn(min = 52.dp).padding(horizontal = 24.dp).testTag("project-own-color"), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(R.drawable.gcai_glyph_eyedropper, p.soft, size = 22)
                    Text("Your own color", style = rowTitle, color = p.text, modifier = Modifier.weight(1f).padding(start = 12.dp))
                    if (own) ColorDot(edit.color, "Your own color, chosen", true) { mixing = true } else Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 16)
                }
            }
            item(key = "icon") {
                Row(pageSides.fillMaxWidth().clickable(role = Role.Button) { choosing = true }.heightIn(min = 60.dp).padding(horizontal = 24.dp).testTag("project-icon"), verticalAlignment = Alignment.CenterVertically) {
                    IconShape(ProjectIcons.find(context, edit.glyph), p.soft, 22.dp)
                    Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
                        Text("Icon", style = rowTitle, color = p.text)
                        Text(ProjectIcons.find(context, edit.glyph).label, fontSize = 15.sp, lineHeight = 20.sp, color = p.soft)
                    }
                    Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 16)
                }
            }
            if (fits.isNotEmpty()) item(key = "fits") {
                Column(Modifier.testTag("project-icon-fits")) {
                    HorizontalDivider(color = p.line)
                    Text("Fits “${edit.name.trim()}”", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = pageSides.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp).semantics { heading() })
                    IconLine(fits, 6, edit.glyph) { edit.glyph = it }
                }
            }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
private fun FieldLine(value: String, hint: String, style: TextStyle, lines: Int, tag: String, onChange: (String) -> Unit) {
    val p = palette
    BasicTextField(value, onChange, textStyle = style, singleLine = lines == 1, maxLines = lines, cursorBrush = SolidColor(p.onField),
        modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = hint },
        decorationBox = { field ->
            Box(Modifier.heightIn(min = 30.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, style = style, color = p.onFieldSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                field()
            }
        })
}

@Composable
private fun ColorDot(color: String, name: String, chosen: Boolean, onClick: () -> Unit) {
    val room = remember(color) { RoomColors(RoomColors.parse(color), false) }
    Box(Modifier.size(50.dp).clip(CircleShape).clickable(role = Role.RadioButton, onClick = onClick)
        .semantics { selected = chosen; contentDescription = name }.testTag("project-color-" + name.lowercase()), contentAlignment = Alignment.Center) {
        if (chosen) {
            Box(Modifier.size(46.dp).background(palette.action, CircleShape))
            Box(Modifier.size(41.dp).background(palette.canvas, CircleShape))
        }
        val rim = room.rim(palette.canvas.toArgb())
        Box(Modifier.size(35.dp).background(Color(room.field), CircleShape)
            .then(if (rim != 0) Modifier.border(1.5.dp, Color(rim), CircleShape) else Modifier), contentAlignment = Alignment.Center) {
            if (chosen) Glyph(R.drawable.gcai_glyph_check, Color(room.onField), size = 18)
        }
    }
}
