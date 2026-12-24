package com.goreecloud.ai.preview

import android.text.format.DateFormat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** A page settles into place when it opens. Nothing moves when the person turned animations off. */
@Composable
internal fun Arriving(page: Any, moves: Boolean, content: @Composable () -> Unit) = key(page) {
    val shown = remember { Animatable(if (moves) 0f else 1f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(170)) }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = shown.value; translationY = (1f - shown.value) * 10.dp.toPx() }) { content() }
}

/** The line under a chat's name: a clock time today, then a day, then a date. */
@Composable
internal fun whenSaid(time: Long): String {
    val context = LocalContext.current
    return remember(time) {
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(time).atZone(zone).toLocalDate()
        val ago = ChronoUnit.DAYS.between(day, LocalDate.now(zone))
        when {
            ago <= 0 -> DateFormat.getTimeFormat(context).format(java.util.Date(time))
            ago == 1L -> "Yesterday"
            ago < 7 -> day.format(DateTimeFormatter.ofPattern("EEEE"))
            day.year == LocalDate.now(zone).year -> day.format(DateTimeFormatter.ofPattern("MMMM d"))
            else -> day.format(DateTimeFormatter.ofPattern("MMMM d, yyyy"))
        }
    }
}

/** The painted strip that holds the clock and a page's own buttons. */
@Composable
internal fun FieldBar(behind: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().background(palette.field).then(behind).statusBarsPadding()
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(horizontal = 12.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

internal val pageSides: Modifier @Composable get() = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))

@Composable
internal fun PageTitle(text: String, modifier: Modifier = Modifier, size: Int = 26) = Text(text, style = titleLine(size), color = palette.text,
    modifier = modifier.padding(horizontal = 24.dp).semantics { heading() })

/** Settings and the model page: a plain sheet with one large name. */
@Composable
internal fun ConnectedChatActivity.PlainPage(title: String, back: () -> Unit, menu: Boolean = false, content: @Composable (Modifier) -> Unit) {
    Column(Modifier.fillMaxSize().then(pageSides).statusBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (menu) MenuButton() else GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = palette.text, size = 24, onClick = back)
        }
        Text(title, style = titleLine(34), color = palette.text, modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 6.dp)
            .semantics { heading() })
        content(Modifier.fillMaxWidth().widthIn(max = 720.dp).weight(1f).navigationBarsPadding())
    }
}

/** One line in a list. Holding it opens the same menu a chat has at its top. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConnectedChatActivity.ChatRow(chat: ChatLibrary.Summary, from: ConnectedChatActivity.Page, showProject: Boolean, rest: () -> Unit) {
    var menu by remember(chat.id) { mutableStateOf(false) }
    val project = projects?.firstOrNull { it.id == chat.project }
    val said = whenSaid(chat.updatedAt)
    Box {
        Row(Modifier.fillMaxWidth().combinedClickable(enabled = !diskBusy, role = Role.Button, onLongClickLabel = "Options for " + chat.title,
            onLongClick = { menu = true }) { rest(); openChat(chat, from) }.testTag("connected-chat-row")
            .padding(horizontal = 24.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showProject) {
                Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                    if (project != null) Emblem(project.glyph, project.color, 38.dp) else Glyph(R.drawable.gcai_glyph_chat, palette.soft, size = 24)
                }
                Spacer(Modifier.width(14.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(chat.title, style = rowTitle, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (showProject && project != null) project.name + ", " + said else said, style = rowDetail, color = palette.soft,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (chat.pinned) Icon(painterResource(R.drawable.gcai_glyph_pin), contentDescription = "Pinned", tint = palette.action,
                modifier = Modifier.padding(start = 12.dp).size(18.dp))
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(end = 24.dp)) { ChatMenu(chat, menu) { menu = false } }
    }
}

internal val rowTitle = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)
internal val rowDetail = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)

@Composable
internal fun ConnectedChatActivity.ChatMenu(chat: ChatLibrary.Summary, open: Boolean, close: () -> Unit) {
    DropdownMenu(expanded = open, onDismissRequest = close, containerColor = palette.raised, shape = RoundedCornerShape(20.dp)) {
        MenuLine(if (chat.pinned) "Unpin" else "Pin", if (chat.pinned) R.drawable.gcai_glyph_unpin else R.drawable.gcai_glyph_pin) { close(); pinChat(chat) }
        MenuLine("Rename", R.drawable.gcai_glyph_edit) { close(); renaming = chat }
        if (!projects.isNullOrEmpty() || chat.project != 0L) MenuLine("Move to a project", R.drawable.gcai_glyph_move) { close(); moving = chat }
        MenuLine("Save as text file", R.drawable.gcai_glyph_file) { close(); startText(chat) }
        MenuLine("Delete", R.drawable.gcai_glyph_trash, palette.danger) { close(); deleting = chat }
    }
}

@Composable
internal fun MenuLine(label: String, icon: Int, color: Color = palette.text, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(label, style = MaterialTheme.typography.bodyLarge, color = color) }, leadingIcon = { Glyph(icon, if (color == palette.text) palette.soft else color) },
    onClick = onClick, contentPadding = PaddingValues(horizontal = 18.dp))

/** A chat that is still being answered, or that is not saved, stays one tap away. */
internal fun ConnectedChatActivity.unsavedChat(): String? {
    if (privateChat) return null
    val running = shown.phase == LocalTurnController.Phase.RUNNING
    val first = history.exchanges().firstOrNull()?.prompt ?: if (shown.phase != LocalTurnController.Phase.IDLE) shown.prompt else return null
    return if (running || savedCount < history.exchanges().size || history.exchanges().isEmpty()) chatTitle.ifEmpty { ChatLibrary.title(first) } else null
}

@Composable
internal fun ConnectedChatActivity.OpenChatRow(title: String) {
    val running = shown.phase == LocalTurnController.Phase.RUNNING
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { page = ConnectedChatActivity.Page.CHAT }.testTag("connected-open-chat").then(pageSides)
        .padding(horizontal = 24.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { Mark(28) }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(title, style = rowTitle, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (running) "Writing a reply" else "Not saved", style = rowDetail, color = if (running) palette.model else palette.soft)
        }
    }
}

/** What to do on a first visit. Each line only starts a sentence; nothing is sent. */
@Composable
internal fun ConnectedChatActivity.FirstSteps() {
    Column(Modifier.fillMaxWidth().then(pageSides)) {
        Text(if (saveChats) "Your chats will be listed here, encrypted on this phone. Start with one of these." else "Saving chats is off. You can turn it on in Settings.",
            style = MaterialTheme.typography.bodyLarge, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp).testTag("connected-no-chats"))
        Starter(R.drawable.gcai_glyph_brain, "Explain an idea", "Explain ")
        Starter(R.drawable.gcai_glyph_edit, "Write or edit text", "Help me write ")
        Starter(R.drawable.gcai_glyph_code, "Work through code", "Help me with this code:\n")
        Starter(R.drawable.gcai_glyph_list, "Make a plan", "Make a step-by-step plan for ")
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { openPage(ConnectedChatActivity.Page.SETTINGS) }.heightIn(min = 54.dp)
            .padding(horizontal = 24.dp).testTag("connected-restore-hint"), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.gcai_glyph_upload, palette.soft, size = 24)
            Text("Restore from a backup", style = rowTitle, color = palette.soft, modifier = Modifier.padding(start = 18.dp))
        }
    }
}

@Composable
private fun ConnectedChatActivity.Starter(icon: Int, label: String, opening: String) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { prompt = opening; composerFocus.requestFocus() }
        .heightIn(min = 54.dp).padding(horizontal = 24.dp).testTag("connected-starter"), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, palette.text, size = 24)
        Text(label, style = rowTitle, color = palette.text, modifier = Modifier.padding(start = 18.dp))
    }
}

/** Finds chats and projects by name. What was said stays encrypted, so it is not searched. */
@Composable
internal fun ConnectedChatActivity.SearchPage(back: () -> Unit, rest: () -> Unit) {
    val p = palette
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val wanted = query.trim()
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(Modifier.fillMaxSize().then(pageSides).statusBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 20.dp, top = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = p.text, size = 24, onClick = back)
            LineField(query, "Search chats and projects", Modifier.weight(1f).focusRequester(focus).testTag("connected-search-field")) { query = it }
        }
        LazyColumn(Modifier.weight(1f).navigationBarsPadding()) {
            val found = projects.orEmpty().filter { wanted.isNotEmpty() && it.name.contains(wanted, ignoreCase = true) }
            val matching = chats.filter { wanted.isNotEmpty() && it.title.contains(wanted, ignoreCase = true) }
            items(found, key = { "p" + it.id }) { project ->
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { rest(); openProject(project.id) }.padding(horizontal = 24.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Emblem(project.glyph, project.color, 38.dp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(project.name, style = rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("Project", style = rowDetail, color = p.soft)
                    }
                }
            }
            items(matching, key = { it.id }) { ChatRow(it, ConnectedChatActivity.Page.HOME, showProject = true, rest) }
            if (wanted.isEmpty() || found.isEmpty() && matching.isEmpty()) item {
                Text(if (wanted.isEmpty()) "Searches names only. What was said in a chat stays encrypted." else "Nothing has that name.",
                    style = MaterialTheme.typography.bodyLarge, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp))
            }
        }
        StatusLines(Modifier.padding(horizontal = 24.dp))
    }
}

/** A rounded one-line search field. */
@Composable
internal fun LineField(value: String, hint: String, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
    val p = palette
    BasicTextField(value, { if (it.length <= 60) onChange(it) }, singleLine = true, cursorBrush = SolidColor(p.action),
        textStyle = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, color = p.text), modifier = modifier.semantics { contentDescription = hint },
        decorationBox = { field ->
            Row(Modifier.fillMaxWidth().background(p.raised, CircleShape).heightIn(min = 48.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.gcai_glyph_search, p.soft, size = 20)
                Box(Modifier.weight(1f).padding(start = 12.dp)) {
                    if (value.isEmpty()) Text(hint, style = TextStyle(fontSize = 17.sp, lineHeight = 24.sp), color = p.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
            }
        })
}
