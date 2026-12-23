package com.goreecloud.ai.preview

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** One conversation. Its top line says where it belongs, and tapping that opens the project. */
@Composable
internal fun ConnectedChatActivity.ChatPage(back: () -> Unit, rest: () -> Unit) {
    val p = palette
    val project = project()
    val saved = chats.firstOrNull { it.id == chatId }
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().then(pageSides).heightIn(min = 60.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = p.text, size = 24, onClick = back)
            Row(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).then(if (project == null) Modifier else Modifier.clickable(role = Role.Button,
                onClickLabel = "Open project") { rest(); openProject(project.id) }).heightIn(min = 48.dp).testTag("connected-project"), verticalAlignment = Alignment.CenterVertically) {
                if (project != null) Emblem(project.glyph, project.color, 38.dp) else Mark(24, Modifier.padding(horizontal = 4.dp))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(chatTitle.ifEmpty { ChatLibrary.title(shown.prompt.ifBlank { "New chat" }) }, style = rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("connected-chat-title"))
                    if (chatProject != 0L) Text(project?.name ?: if (projects == null) "Project" else "Project missing", style = rowDetail, color = p.soft,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (saved != null) Box {
                GlyphButton(R.drawable.gcai_glyph_more, "Chat options", "connected-chat-options", enabled = !diskBusy, tint = p.text, size = 24) { rest(); menu = true }
                ChatMenu(saved, menu) { menu = false }
            }
        }
        Transcript(Modifier.fillMaxWidth().widthIn(max = 720.dp).weight(1f).then(pageSides))
        StatusLines(Modifier.fillMaxWidth().widthIn(max = 720.dp).then(pageSides).padding(horizontal = 24.dp))
        Composer("Reply", null, rest)
    }
}

@Composable
private fun ConnectedChatActivity.Transcript(modifier: Modifier) {
    val running = shown.phase == LocalTurnController.Phase.RUNNING
    val exchanges = history.exchanges()
    // A finished reply is drawn from the chat itself. This covers one that is running, unfinished or too long to keep.
    val live = shown.phase != LocalTurnController.Phase.IDLE &&
        !(shown.phase == LocalTurnController.Phase.COMPLETE && shown.id == recordedId && replyKept)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var follow by remember { mutableStateOf(true) }
    val end = exchanges.size + if (live) 1 else 0
    // Follow a new reply only while the reader is already at the bottom.
    LaunchedEffect(dragged) { if (dragged) follow = false }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { if (!it) follow = !list.canScrollForward } }
    LaunchedEffect(openedChats) { follow = true; list.scrollToItem(end) }
    LaunchedEffect(shown.id) { if (running) { follow = true; list.scrollToItem(end) } }
    LaunchedEffect(shown.reply, shown.phase, exchanges.size) { if (follow && !dragged) list.scrollToItem(end) }
    var original by remember(openedChats) { mutableLongStateOf(0L) }
    Box(modifier) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("connected-transcript"),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp)) {
            itemsIndexed(exchanges, key = { _, it -> it.id }) { index, exchange ->
                Column(Modifier.padding(bottom = 22.dp)) {
                    UserMessage(exchange.prompt)
                    Spacer(Modifier.height(22.dp))
                    filesSent[exchange.id]?.let { Given(it) }
                    ReplyBody(exchange.reply, streaming = false, raw = original == exchange.id)
                    Spacer(Modifier.height(4.dp))
                    ReplyFooter(exchange, index == exchanges.lastIndex && !live, canRetry = automatic && !diskBusy && !catalogLoading, raw = original == exchange.id,
                        onRaw = { original = if (original == exchange.id) 0L else exchange.id }, onRetry = { askAgain() })
                }
            }
            if (live) item(key = "live") {
                Column(Modifier.padding(bottom = 22.dp)) {
                    UserMessage(shown.prompt)
                    Spacer(Modifier.height(22.dp))
                    val waiting = shown.reply.isEmpty()
                    if (running) ModelLine(answeredBy?.substringAfter('/') ?: if (waiting) "Choosing a model" else "GoreeCloud AI",
                        status = (if (waiting) "Waiting" else "Writing") + if (elapsed > 1) "  $elapsed s" else "")
                    if (running && waiting) Waiting()
                    if (!waiting) ReplyBody(shown.reply, streaming = shown.phase != LocalTurnController.Phase.COMPLETE, raw = false, modifier = Modifier.testTag("connected-reply"))
                    if (!running && shown.phase != LocalTurnController.Phase.COMPLETE) Notice(
                        if (shown.phase == LocalTurnController.Phase.CANCELLED) "Stopped. This reply is not saved." else explain(shown.failure),
                        Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        problem = shown.phase == LocalTurnController.Phase.FAILED) {
                        if (automatic) TextButton(enabled = !diskBusy && !catalogLoading, onClick = { askAgain() },
                            modifier = Modifier.testTag("connected-retry")) { Text("Ask again") }
                    }
                    if (!running && !waiting) Box(Modifier.offset(x = (-14).dp)) { CopyButton("Copy reply", shown.reply, "connected-copy-reply") }
                }
            }
            item(key = "end") { Spacer(Modifier.height(4.dp)) }
        }
        if (list.canScrollForward && !follow) FilledIconButton(onClick = { follow = true; scope.launch { list.scrollToItem(end) } },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).size(44.dp).border(1.dp, palette.line, CircleShape).testTag("connected-latest"),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = palette.canvas, contentColor = palette.text)) {
            Icon(painterResource(R.drawable.gcai_glyph_latest), contentDescription = "Go to the newest message", modifier = Modifier.size(20.dp))
        }
    }
}

/** What the model was given besides the conversation. */
@Composable
private fun Given(count: Int) = Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
    Glyph(R.drawable.gcai_glyph_file, palette.model, size = 20)
    Text(if (count == 1) "Sent 1 project file" else "Sent $count project files", style = MaterialTheme.typography.bodyMedium, color = palette.soft,
        modifier = Modifier.padding(start = 10.dp).testTag("connected-files-sent"))
}

/** Teal pulse while the model has not written anything. Still when system animations are off. */
@Composable
private fun ConnectedChatActivity.Waiting() {
    val moving = remember { motionAllowed(applicationContext) }
    val alpha = if (moving) rememberInfiniteTransition(label = "waiting").animateFloat(0.3f, 1f,
        infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "waiting").value else 1f
    Box(Modifier.padding(vertical = 8.dp).size(width = 28.dp, height = 4.dp).graphicsLayer { this.alpha = alpha }
        .background(palette.model, RoundedCornerShape(50)))
}
