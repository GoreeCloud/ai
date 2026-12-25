package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Where you left off, what today cost, what was made for you, and your projects. */
@Composable
internal fun ConnectedChatActivity.HomePage(rest: () -> Unit) {
    val p = palette
    val open = unsavedChat()
    val latest = if (open == null) chats.maxByOrNull { it.updatedAt } else null
    val project = projects?.firstOrNull { it.id == (latest?.project ?: chatProject) && (latest != null || open != null) }
    val list = rememberLazyListState()
    val mark = project?.glyph ?: "chatcircledots"
    val bar = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this) + 56.dp.toPx() }
    val rooms = remember(projects, pins, pinLimit) { sortedProjects().let { it.first + it.second } }
    LaunchedEffect(chats, projects) { collect() }
    Docked(dock = { Composer("Ask anything", 0L, it, rest) }) { room ->
        Column(Modifier.fillMaxSize()) {
            FieldBar(Modifier.behindName(mark, 300.dp, 78.dp, 14.dp, { list.firstVisibleItemIndex > 0 }) { list.firstVisibleItemScrollOffset.toFloat() }) {
                MenuButton(p.onField)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Mark(30, onField = true) }
                GlyphButton(R.drawable.gcai_glyph_search, "Search chats and projects", "connected-search", tint = p.onField, size = 24) { openPage(ConnectedChatActivity.Page.SEARCH) }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("connected-home"), state = list, contentPadding = PaddingValues(bottom = room.calculateBottomPadding() + 14.dp)) {
                item(key = "hero") {
                    Column(Modifier.fillMaxWidth().background(p.field).behindName(mark, 300.dp, 78.dp, 14.dp) { bar }.then(pageSides).padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 24.dp)) {
                        when {
                            open != null -> Hero(project?.name ?: "Open now", open, if (shown.phase == LocalTurnController.Phase.RUNNING) "A reply is being written." else history.exchanges().lastOrNull()?.let { Made.gist(it.reply) }.orEmpty()) {
                                rest(); page = ConnectedChatActivity.Page.CHAT }
                            latest != null -> Hero((project?.name?.plus(", ") ?: "") + whenSaid(latest.updatedAt), latest.title, collected?.lastWords?.takeIf { it.first == latest.id }?.second.orEmpty()) {
                                rest(); openChat(latest, ConnectedChatActivity.Page.HOME) }
                            else -> {
                                Text("Ask anything", style = titleLine(36), color = p.onField, modifier = Modifier.padding(top = 6.dp).semantics { heading() }.testTag("home-hero"))
                                Text("Type below, or add a photo or a file.", style = MaterialTheme.typography.bodyLarge, color = p.onFieldSoft, modifier = Modifier.padding(top = 6.dp))
                            }
                        }
                    }
                }
                if (chats.isNotEmpty()) item(key = "facts") { Facts(rest) }
                if (overDayLimit()) item(key = "limit") {
                    Row(Modifier.fillMaxWidth().then(pageSides).padding(start = 24.dp, end = 20.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 14.dp)) {
                            Text("Daily limit reached", style = rowTitle, color = p.text)
                            Text("The router now uses low-cost models only.", style = rowDetail, color = p.soft)
                        }
                        Button(onClick = { rest(); openPage(ConnectedChatActivity.Page.MODEL) }, colors = quietButton(), modifier = Modifier.heightIn(min = 48.dp).testTag("home-limit")) { Text("Change") }
                    }
                }
                val made = collected?.made.orEmpty().take(10)
                if (made.isNotEmpty()) item(key = "made") {
                    Section("Made for you")
                    LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 6.dp)) {
                        items(made) { one -> MadeThing(one) { rest(); openAtMessage(one) } }
                    }
                }
                if (rooms.isNotEmpty()) item(key = "projects") {
                    Section("Projects")
                    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.padding(top = 2.dp).testTag("home-projects")) {
                        items(rooms, key = { it.id }) { one ->
                            Column(Modifier.width(88.dp).clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button) { rest(); openProject(one.id) }.testTag("home-room").padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Emblem(one.glyph, one.color, 60.dp)
                                Text(one.name, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 4.dp))
                            }
                        }
                    }
                }
                val again = chats.filter { it.id != latest?.id && (open == null || it.id != chatId) }.take(4)
                if (again.isNotEmpty()) item(key = "again") { Section("Pick up again") }
                items(again, key = { it.id }) { Box(pageSides) { ChatRow(it, ConnectedChatActivity.Page.HOME, showProject = true, rest) } }
                if (chats.isEmpty() && open == null) item(key = "empty") { Box(Modifier.padding(top = 16.dp)) { FirstSteps() } }
                val starters = prompts.filter { it.pinned }
                if (starters.isNotEmpty()) item(key = "prompts") {
                    Section("Start from a prompt")
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        items(starters, key = { it.uid }) { prompt ->
                            Text(prompt.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1,
                                modifier = Modifier.clip(CircleShape).background(p.raised).clickable(role = Role.Button) { rest(); usePrompt(prompt) }
                                    .padding(horizontal = 20.dp, vertical = 13.dp).testTag("home-prompt"))
                        }
                    }
                }
                if (unreadableChats > 0) item(key = "unreadable") {
                    Notice("$unreadableChats saved chat file(s) cannot be read on this phone. They were left unchanged.", pageSides.padding(horizontal = 24.dp))
                }
            }
        }
    }
}

/** The conversation you were last in, large enough to continue without looking for it. */
@Composable
private fun Hero(where: String, title: String, words: String, onContinue: () -> Unit) {
    val p = palette
    Text(where, style = MaterialTheme.typography.bodyLarge, color = p.onFieldSoft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("home-line"))
    Text(title, style = titleLine(34), color = p.onField, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).semantics { heading() }.testTag("home-hero"))
    if (words.isNotEmpty()) Text(words, style = MaterialTheme.typography.bodyLarge, color = p.onFieldSoft, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp, end = 20.dp).testTag("home-words"))
    Text("Continue", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = p.onField, modifier = Modifier.padding(top = 18.dp).clip(CircleShape)
        .background(Color.White.copy(alpha = 0.14f)).clickable(role = Role.Button, onClick = onContinue).testTag("home-continue").padding(horizontal = 24.dp, vertical = 14.dp))
}

/** Three plain facts. Each opens the place that changes it. */
@Composable
private fun ConnectedChatActivity.Facts(rest: () -> Unit) {
    val week = remember(routeLog) { SmartRouter.counts(routeLog, System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000).sum() }
    Column(Modifier.then(pageSides).testTag("home-facts")) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 12.dp)) {
            Fact(1f, dollars(spentToday()), if (dayLimit > 0) "of " + dollars(dayLimit / 100.0) + " today" else "spent today", "home-spent") { rest(); openPage(ConnectedChatActivity.Page.MODEL) }
            VerticalDivider(Modifier.padding(vertical = 14.dp), color = palette.line)
            Fact(1.16f, "%,d".format(week), if (week == 1) "answer this week" else "answers this week", "home-answers") { rest(); openPage(ConnectedChatActivity.Page.MODEL) }
            VerticalDivider(Modifier.padding(vertical = 14.dp), color = palette.line)
            val (big, small) = backupFact()
            Fact(0.84f, big, small, "home-back-up") { rest(); offerBackup() }
        }
        HorizontalDivider(color = palette.line)
    }
}

@Composable
private fun RowScope.Fact(share: Float, big: String, small: String, tag: String, onClick: () -> Unit) {
    Column(Modifier.weight(share).fillMaxHeight().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick).testTag(tag).padding(horizontal = 12.dp, vertical = 14.dp)) {
        Text(big, style = titleLine(20), color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(small, fontSize = 14.sp, lineHeight = 19.sp, color = palette.soft)
    }
}

@Composable
private fun MadeThing(one: Kept, onClick: () -> Unit) {
    val p = palette
    val page = one.made?.kind == Made.Kind.PAGE
    Column(Modifier.width(132.dp).clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button, onClick = onClick).testTag("home-made")) {
        Box(Modifier.fillMaxWidth().height(104.dp).background(p.raised, RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
            Glyph(if (page) R.drawable.gcai_glyph_browser else R.drawable.gcai_glyph_interactive, p.quiet, size = 38) }
        Text(one.made?.title.orEmpty(), fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 7.dp, bottom = 4.dp, start = 2.dp, end = 2.dp))
    }
}

@Composable
private fun Section(text: String) = PageTitle(text, Modifier.then(pageSides).padding(top = 20.dp, bottom = 4.dp), 22)

/** One picture, as large as the screen allows. Pinch to look closer. */
@Composable
internal fun ConnectedChatActivity.Viewer() {
    val (chat, picture) = viewing ?: return
    val from = viewingFrom
    fun close() { viewing = null; viewingFrom = null }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var scale by remember(picture.id) { mutableFloatStateOf(1f) }
        var moved by remember(picture.id) { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black).semantics { testTagsAsResourceId = true }.testTag("picture-viewer")) {
            if (picture.isVideo) VideoScreen(chat, picture, Modifier.fillMaxSize())
            else Picture(chat, picture, Modifier.fillMaxSize().pointerInput(picture.id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    val reach = Offset(size.width * (scale - 1) / 2, size.height * (scale - 1) / 2)
                    moved = (moved + pan * scale).let { Offset(it.x.coerceIn(-reach.x, reach.x), it.y.coerceIn(-reach.y, reach.y)) }
                }
            }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = moved.x; translationY = moved.y }, large = true, fit = true)
            Row(Modifier.fillMaxWidth().background(Color(0x99000000)).safeDrawingPadding().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphButton(R.drawable.gcai_glyph_close, if (picture.isVideo) "Close video" else "Close picture", "viewer-close", tint = Color.White, size = 24, onClick = ::close)
                Text(picture.name, style = rowTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                GlyphButton(R.drawable.gcai_glyph_download, if (picture.isVideo) "Save video" else "Save picture", "viewer-save", tint = Color.White, size = 24) { exportPicture(chat, picture) }
                if (!picture.isVideo && (from == null || from.chat.id == chatId)) GlyphButton(R.drawable.gcai_glyph_paint, "Change this picture", "viewer-change", tint = Color.White, size = 24) { changePicture(picture) }
                if (from != null) TextButton(onClick = { close(); menuOpen = false; openAtMessage(from) }, modifier = Modifier.testTag("viewer-open-chat")) { Text("Open chat", color = Color.White) }
            }
        }
    }
}
