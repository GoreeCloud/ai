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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** One conversation. Its top line says where it belongs, and tapping that opens the project. */
@Composable
internal fun ConnectedChatActivity.ChatPage(back: () -> Unit, rest: () -> Unit) {
    val p = palette
    val project = project()
    val saved = chats.firstOrNull { it.id == chatId }
    var menu by remember { mutableStateOf(false) }
    Docked(top = { glass ->
        Row(Modifier.fillMaxWidth().frosted(glass, androidx.compose.ui.graphics.RectangleShape, p.canvas.copy(alpha = 0.82f), p.canvas).statusBarsPadding().then(pageSides).heightIn(min = 60.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            MenuButton()
            Row(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).then(if (project == null) Modifier else Modifier.clickable(role = Role.Button,
                onClickLabel = "Open project") { rest(); openProject(project.id) }).heightIn(min = 48.dp).testTag("connected-project"), verticalAlignment = Alignment.CenterVertically) {
                if (project != null) Emblem(project.glyph, project.color, 38.dp)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(if (privateChat) "Private chat" else chatTitle.ifEmpty { ChatLibrary.title(shown.prompt.ifBlank { "New chat" }) }, style = rowTitle.copy(fontWeight = FontWeight.SemiBold),
                        color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("connected-chat-title"))
                    if (chatProject != 0L) Text(project?.name ?: if (projects == null) "Project" else "Project missing", style = rowDetail, color = p.soft,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (privateChat) GlyphButton(R.drawable.gcai_glyph_close, "End private chat", "private-end", tint = p.text, size = 24, onClick = back)
            else if (saved != null) Box {
                GlyphButton(R.drawable.gcai_glyph_more, "Chat options", "connected-chat-options", enabled = !diskBusy, tint = p.text, size = 24) { rest(); menu = true }
                ChatMenu(saved, menu) { menu = false }
            }
        }
    }, dock = { Column { DataLine(); Composer(if (canAdd()) "Add something while it writes" else if (privateChat) "Ask privately" else if (history.exchanges().isEmpty()) "Ask anything" else if (remember(history) { MadeFile.`in`(history.exchanges().last().reply) }) "Say what to change" else "Reply", null, it, rest) } }) { room ->
        Box(Modifier.fillMaxSize().then(pageSides), contentAlignment = Alignment.TopCenter) {
            val wide = Modifier.fillMaxSize().widthIn(max = 720.dp)
            WatchServer()
            val still = gone()
            if (history.exchanges().isEmpty() && shown.phase == LocalTurnController.Phase.IDLE) { if (still != null && !privateChat) StillPage(still, wide, room, rest) else Blank(wide, room, rest) } else Transcript(wide, room)
        }
    }
}

/** Before the first message. A private chat says exactly what private means here. */
@Composable
private fun ConnectedChatActivity.Blank(modifier: Modifier, room: PaddingValues, rest: () -> Unit) {
    val p = palette
    LaunchedEffect(focusComposer) { if (focusComposer) { withFrameNanos { }; composerFocus.requestFocus(); focusComposer = false } }
    Column(modifier.verticalScroll(rememberScrollState()).padding(room).padding(top = 22.dp, bottom = 12.dp)) {
        if (privateChat) Column(Modifier.padding(horizontal = 24.dp).testTag("private-blank")) {
            Glyph(R.drawable.gcai_glyph_private, p.model, size = 60)
            Text("Private chat", style = titleLine(34), color = p.text, modifier = Modifier.padding(top = 16.dp).semantics { heading() })
            Text("Nothing here is saved, learned from or shown on Home. Close it and it is gone.", style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 28.sp),
                color = p.soft, modifier = Modifier.padding(top = 12.dp))
            HorizontalDivider(color = p.line, modifier = Modifier.padding(vertical = 20.dp))
            Row {
                Glyph(R.drawable.gcai_glyph_cloud, p.model, size = 24)
                Text("OpenRouter and the model it picks still read what you send. Only providers listed as keeping no data are asked. What it costs still counts toward your daily limit.",
                    style = MaterialTheme.typography.bodyLarge, color = p.soft, modifier = Modifier.padding(start = 14.dp))
            }
        } else {
            Text("What are you working on?", style = titleLine(28), color = p.text, modifier = Modifier.padding(horizontal = 24.dp).semantics { heading() }.testTag("chat-blank"))
            Spacer(Modifier.height(10.dp))
            val here = if (chatProject == 0L) emptyList() else promptsOf(chatProject)
            (here.ifEmpty { prompts.take(6) }).forEach { PromptRow(it, edit = false, here = true) }
            TextButton(onClick = { rest(); go(ConnectedChatActivity.Page.PROMPTS) }, modifier = Modifier.padding(horizontal = 12.dp)) { Text("All prompts") }
        }
    }
}

@Composable
private fun ConnectedChatActivity.Transcript(modifier: Modifier, room: PaddingValues) {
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
    LaunchedEffect(openedChats) {
        val wanted = openAt?.let { id -> exchanges.indexOfFirst { it.id == id } } ?: -1
        openAt = null
        // Coming from the sidebar, the message something was made in is shown instead of the newest one.
        if (wanted >= 0) { follow = false; list.scrollToItem(wanted) } else { follow = true; list.scrollToItem(end) }
    }
    LaunchedEffect(shown.id) { if (running) { follow = true; list.scrollToItem(end) } }
    LaunchedEffect(shown.reply, shown.phase, exchanges.size, room.calculateBottomPadding()) { if (follow && !dragged) list.scrollToItem(end) }
    // A question is shown down to its answers. One too long for the screen starts at its top, so that nothing in it is missed.
    var asked by remember { mutableIntStateOf(0) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    LaunchedEffect(shelf.question) {
        if (shelf.question == null) return@LaunchedEffect
        repeat(2) { withFrameNanos { } }
        list.scrollToItem(end)
        withFrameNanos { }
        val room0 = list.layoutInfo.viewportSize.height - with(density) { (room.calculateTopPadding() + room.calculateBottomPadding()).toPx() }
        if (asked > room0) list.scroll { scrollBy(room0 - asked) }
        follow = asked <= room0
    }
    var original by remember(openedChats) { mutableLongStateOf(0L) }
    val unseen = chatRoom()?.left ?: 0
    Box(modifier) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("connected-transcript"),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = room.calculateTopPadding() + 12.dp, bottom = room.calculateBottomPadding())) {
            itemsIndexed(exchanges, key = { _, it -> it.id }) { index, exchange ->
                val before = exchanges.getOrNull(index - 1)?.takeIf { it.cut }?.reply
                val onward = exchange.cut && (index < exchanges.lastIndex || live)
                if (unseen > 0 && index == unseen) RoomLine(Modifier.padding(bottom = 22.dp))
                Column(Modifier.padding(bottom = 22.dp).alpha(if (index < unseen) 0.7f else 1f)) {
                    GivenWith(chatId, exchange.given)
                    UserMessage(exchange.prompt)
                    LinkRows(exchange.prompt, { givenTexts() }, linkPreviews && !privateChat, mine = true) { openLink(it) }
                    if (before != null) AddedNote("Added while it was writing")
                    Spacer(Modifier.height(22.dp))
                    if (before == null) AnswerHead("GoreeCloud AI")
                    Activity(exchange, remember(exchange, filesSent[exchange.id]) { Step.of(filesSent[exchange.id] ?: 0, exchange.used) }, runs = false, time = exchange.run?.time().orEmpty())
                    if (exchange.drawn.isEmpty()) AnswerBody(if (before == null) exchange.reply else remember(exchange) { AddedWords.fresh(before, exchange.reply) }, tools(), AnswerPhase.COMPLETE, raw = original == exchange.id) else Drawn(chatId, exchange.drawn)
                    if (original != exchange.id && exchange.drawn.isEmpty()) LinkRows(exchange.reply, { givenTexts() }, linkPreviews && !privateChat, mine = false) { openLink(it) }
                    if (!onward) Spacer(Modifier.height(4.dp))
                    val said = if (before == null) exchange.reply else history.whole(index)
                    if (player.on == exchange.id) PlayerBar()
                    // The answer goes on below, so its buttons come at its end.
                    if (!onward) ReplyFooter(exchange, index == exchanges.lastIndex && !live, said, onWhy = if (routed.containsKey(exchange.id)) ({ why = exchange.id }) else null,
                        canRetry = automatic && !diskBusy && !catalogLoading, raw = original == exchange.id,
                        onRaw = { original = if (original == exchange.id) 0L else exchange.id }, onRetry = { askAgain() }, onKeep = if (privateChat || exchange.drawn.isNotEmpty()) null else ({ keepAsDocument(history.whole(index)) }),
                        onRead = if (exchange.drawn.isNotEmpty()) null else ({ if (player.on == exchange.id) player.stop() else { failure = null; player.read(exchange.id, said) } }), reading = player.on == exchange.id)
                    memory.fresh?.takeIf { it.first == exchange.id && !privateChat }?.let { (_, facts) -> Learned(facts) { memory.undo() } }
                    if (!onward && index == exchanges.lastIndex && !live && automatic) NextQuestions(exchange.reply) { askNext(it) }
                }
                if (unseen > exchanges.lastIndex && index == exchanges.lastIndex) RoomLine(Modifier.padding(bottom = 22.dp))
            }
            if (live) item(key = "live") {
                Column(Modifier.padding(bottom = 22.dp)) {
                    GivenWith(chatId, givenNow)
                    UserMessage(shown.prompt)
                    LinkRows(shown.prompt.orEmpty(), { givenTexts() }, linkPreviews && !privateChat, mine = true) { openLink(it) }
                    val before = exchanges.lastOrNull()?.takeIf { it.cut }?.reply
                    if (before != null) AddedNote("Added while it was writing")
                    Spacer(Modifier.height(22.dp))
                    val waiting = shown.reply.isEmpty()
                    // Who is behind it is named only when the provider or the person's own server said so.
                    val who = if (ownNow) (answeredBy ?: askedModel)?.let { ServerModels.said(it) } ?: "Your server" else answeredBy?.substringAfter('/')
                    val seconds = if (elapsed > 1) "$elapsed s" else ""
                    if (before == null || running && (shelf.using != null || shelf.question != null)) AnswerHead("GoreeCloud AI", if (!running) "" else if (shelf.question != null) "Needs your answer" else listOfNotNull(who, seconds.ifEmpty { null }).joinToString(", "))
                    val doing = when {
                        !running -> null
                        shelf.question != null -> Step(R.drawable.gcai_glyph_shield, shelf.question!!.item.tool.title, shelf.question!!.item.serverLabel + ", waits for your answer", Step.State.NOW)
                        shelf.using != null -> Step(R.drawable.gcai_glyph_tools, shelf.using!!.tool.title, shelf.using!!.serverLabel, Step.State.NOW)
                        makingPicture() -> Step(R.drawable.gcai_glyph_image, "Making the picture", "", Step.State.NOW)
                        waiting && (shelf.used.isNotEmpty() || sending > 0) -> Step(R.drawable.gcai_glyph_sparkle, if (ownNow) "Thinking" else "Working out the answer", "", Step.State.NOW)
                        else -> null
                    }
                    // The line to OpenRouter was lost. The person's own server has words of its own for this, see [ServerTrouble].
                    val lost = if (running || ownNow || shown.phase != LocalTurnController.Phase.FAILED || shown.failure != LocalTurnController.Failure.TRANSPORT) null else Step(R.drawable.gcai_glyph_info, "The connection was lost",
                        (if (shelf.used.any { it.reached() }) "What stands above was done. " else "") + (if (waiting) "The answer did not arrive, so nothing is repeated without you" else "The answer is not complete. Nothing is repeated without you"), Step.State.LOST)
                    Activity(shown.id, Step.of(if (running || waiting) sending else 0, shelf.used) + listOfNotNull(doing, lost.takeIf { waiting }), runs = running || lost != null && waiting)
                    if (running && waiting && doing == null) { if (ownNow) ServerThinks(finishAway) else Waiting() }
                    if (!waiting) AnswerBody(if (before == null) shown.reply else AddedWords.fresh(before, shown.reply), tools(), when {
                        running -> AnswerPhase.WRITING
                        shown.phase == LocalTurnController.Phase.COMPLETE -> AnswerPhase.COMPLETE
                        else -> AnswerPhase.STOPPED
                    }, raw = false, modifier = Modifier.testTag("connected-reply"))
                    held?.let { UserMessage(it); AddedNote("Goes in when this step is done") }
                    if (running) shelf.question?.let { Box(Modifier.padding(top = if (waiting) 0.dp else 16.dp).onSizeChanged { size -> asked = size.height }) { AskBand(it) } }
                    if (lost != null && !waiting) { Spacer(Modifier.height(10.dp)); Activity(shown.id, listOf(lost), runs = true) }
                    if (!running && ownNow && shown.phase == LocalTurnController.Phase.FAILED) ServerTrouble(explain(shown.failure, modeNow))
                    else if (lost != null) Row(Modifier.padding(start = 38.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (automatic) Button({ askAgain() }, Modifier.heightIn(min = 48.dp).testTag("connected-retry"), enabled = !diskBusy && !catalogLoading && gone() != Gone.NET, colors = quietButton()) { Text("Ask again", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                        TextButton({ prompt = shown.prompt; composerFocus.requestFocus() }, Modifier.padding(start = 8.dp).heightIn(min = 48.dp).testTag("lost-edit"), enabled = prompt.isBlank() && !diskBusy) { Text("Edit", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                    }
                    else if (!running && shown.phase != LocalTurnController.Phase.COMPLETE) Notice(
                        if (shown.phase == LocalTurnController.Phase.CANCELLED) (if (before == null) "Stopped. This reply is not saved." else "Stopped. The part after your last message is not saved.") else explain(shown.failure, modeNow),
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
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = room.calculateBottomPadding() + 10.dp).size(44.dp).border(1.dp, palette.line, CircleShape).testTag("connected-latest"),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = palette.canvas, contentColor = palette.text)) {
            Icon(painterResource(R.drawable.gcai_glyph_latest), contentDescription = "Go to the newest message", modifier = Modifier.size(20.dp))
        }
    }
}

/** A pulse while the model has not written anything. Still when system animations are off. */
/** What was just remembered, with the way back beside it. */
@Composable
private fun Learned(facts: List<ProjectMemory.Fact>, undo: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().testTag("learned"), verticalAlignment = Alignment.CenterVertically) {
        Glyph(R.drawable.gcai_glyph_brain, p.quiet, size = 20)
        Text("Will remember: " + facts.joinToString(" ") { it.words }, style = rowDetail, color = p.soft, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
        TextButton(onClick = undo, modifier = Modifier.testTag("learned-undo")) { Text("Undo") }
    }
}

/** Questions that may come next. A tap asks one at once, and what stands in the message box stays there. */
@Composable
private fun NextQuestions(reply: String, ask: (String) -> Unit) {
    val all = remember(reply) { Levels.next(reply) }
    if (all.isEmpty()) return
    val p = palette
    Column(Modifier.fillMaxWidth().padding(top = 6.dp).testTag("next-questions")) {
        all.forEachIndexed { index, one ->
            if (index > 0) HorizontalDivider(color = p.line)
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Ask this") { ask(one) }.testTag("next-question").heightIn(min = 54.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.gcai_glyph_undo, p.quiet, size = 22)
                Text(one, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = p.text, modifier = Modifier.padding(start = 18.dp))
            }
        }
    }
}

@Composable
private fun ConnectedChatActivity.Waiting() {
    val moving = remember { motionAllowed(applicationContext) }
    val alpha = if (moving) rememberInfiniteTransition(label = "waiting").animateFloat(0.3f, 1f,
        infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "waiting").value else 1f
    Box(Modifier.padding(vertical = 8.dp).size(width = 28.dp, height = 4.dp).graphicsLayer { this.alpha = alpha }
        .background(palette.model, RoundedCornerShape(50)))
}
