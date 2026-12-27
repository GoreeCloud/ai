package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** What a project adds to every message, in bytes. It has room of its own and takes none from the chat. */
internal class Beside(val files: Int, val instructions: Int)

/** Counts once for every change, however many places show it. Reading a long chat again for each letter typed would be slow. */
internal class RoomCounter {
    private var chat: OpenRouterHistory? = null
    private var sizes = IntArray(0)
    private var before: SmartRouter.Kind? = null
    private var words = ""
    private var files = 0
    private var server: Int? = null
    private var reach = ChatRoom.Reach.NORMAL
    private var room: ChatRoom? = null

    fun of(history: OpenRouterHistory, text: String, bytes: Int, back: ChatRoom.Reach, most: Int? = null): ChatRoom {
        if (chat !== history) { chat = history; sizes = ChatRoom.sizes(history); before = workBefore(history); room = null }
        room?.let { if (words == text && files == bytes && server == most && reach == back) return it }
        words = text; files = bytes; server = most; reach = back
        return ChatRoom.of(sizes, text, most ?: ChatRoom.limit(reach, SmartRouter.kind(text, bytes, before), false)).also { room = it }
    }
}

/**
 * How full the open chat is, or null where that says nothing: before the first answer, for a picture, and for one exact
 * model, where the person decides for each message what goes along.
 */
internal fun ConnectedChatActivity.chatRoom(): ChatRoom? {
    if (!automatic || history.exchanges().isEmpty() || makesPicture()) return null
    val text = if (shown.phase == LocalTurnController.Phase.RUNNING) "" else prompt
    val files = (beside?.files ?: 0) + attached.filter { it.isWords }.sumOf { it.bytes }
    return counter.of(history, text, files, reach(), serverRoom())
}

@Composable
private fun tone(state: ChatRoom.State) = when (state) {
    ChatRoom.State.OPEN -> palette.action
    ChatRoom.State.ALMOST -> palette.number
    ChatRoom.State.FULL -> palette.danger
}

@Composable
internal fun Ring(percent: Int, color: Color, size: Dp = 26.dp) {
    val track = palette.glass.track
    Canvas(Modifier.size(size)) {
        val line = this.size.minDimension * 3.4f / 24f
        val side = this.size.minDimension * 19f / 24f
        val at = Offset((this.size.width - side) / 2, (this.size.height - side) / 2)
        drawCircle(track, side / 2, style = Stroke(line))
        drawArc(color, -90f, 3.6f * percent, false, at, Size(side, side), style = Stroke(line, cap = StrokeCap.Round))
    }
}

/** Beside Send. Quiet while there is room, with words once there is not much left. */
@Composable
internal fun ConnectedChatActivity.RoomRing(room: ChatRoom, rest: () -> Unit) {
    val color = tone(room.state)
    val said = "Room in this chat: " + when (room.state) {
        ChatRoom.State.OPEN -> "${room.percent}% used"
        ChatRoom.State.ALMOST -> "almost full, ${room.percent}% used"
        ChatRoom.State.FULL -> "full"
    }
    Row(Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "See what fills it") { rest(); roomOpen = true }
        // One control with one description, also when it shows a number.
        .clearAndSetSemantics { contentDescription = said; testTag = "room-ring" }
        .heightIn(min = 48.dp).widthIn(min = 48.dp).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (room.state != ChatRoom.State.OPEN) Text(if (room.state == ChatRoom.State.FULL) "Full" else "${room.percent}%", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1,
            modifier = Modifier.padding(end = 7.dp))
        Ring(room.percent, color)
    }
}

/** Said once when a chat comes near its limit and once when it passes it. The ring and the line in the chat stay. */
@Composable
internal fun ConnectedChatActivity.RoomNotice(room: ChatRoom?, modifier: Modifier = Modifier) {
    val running = shown.phase == LocalTurnController.Phase.RUNNING
    val state = room?.state ?: ChatRoom.State.OPEN
    // Whoever sent another message has seen it.
    var seen by remember { mutableStateOf(state) }
    LaunchedEffect(running, state) { if (running) { if (seen > roomTold) roomTold = seen } else seen = state }
    if (room == null || running || historyFull || state <= roomTold) return
    val p = palette
    Column(modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Start a new chat") { startAfresh() }.testTag("room-notice").semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.padding(top = 2.dp, bottom = 12.dp)) {
            Glyph(R.drawable.gcai_glyph_info, tone(state), size = 20)
            Text(buildAnnotatedString {
                append(when {
                    state == ChatRoom.State.ALMOST -> "This chat is almost full. Soon the model will no longer see the oldest messages. "
                    room.left == history.exchanges().size -> "This chat is full. The model no longer sees the earlier messages. They stay in the chat. "
                    else -> "This chat is full. The model no longer sees the first ${room.left * 2} messages. They stay in the chat. "
                })
                withStyle(SpanStyle(color = p.action, fontWeight = FontWeight.SemiBold)) { append("Start a new chat") }
            }, fontSize = 15.sp, lineHeight = 21.sp, color = p.text, modifier = Modifier.weight(1f).padding(start = 10.dp))
        }
        HorizontalDivider(color = p.glass.soft.copy(alpha = 0.18f))
        Spacer(Modifier.height(8.dp))
    }
}

/** The person's own server is asked while its chat is open. Said until the next message is sent. OpenRouter has no such answer. */
@Composable
internal fun ConnectedChatActivity.MemoryNotice(modifier: Modifier = Modifier) {
    val running = shown.phase == LocalTurnController.Phase.RUNNING
    val asks = (own() || mixed()) && foreground
    LaunchedEffect(asks, running) {
        if (!asks) serverMemory = null
        // Not while it answers: the answer needs the server more than this line does.
        while (asks && !running) {
            serverMemory = ai?.let { OwnAi.status(it) }?.let { ServerModels.memory(it) }
            if (serverMemory?.scarce() == false) memoryTold = null
            delay(60_000)
        }
    }
    val left = serverMemory?.takeIf { it.scarce() }?.state
    var seen by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(running, left) { if (running) { if (seen != null) memoryTold = seen } else seen = left }
    if (left == null || running || left == memoryTold || memoryTold == "critical") return
    val p = palette
    Column(modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "See the memory on your server") { openPage(ConnectedChatActivity.Page.SETTINGS) }.testTag("memory-notice").semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(Modifier.padding(top = 2.dp, bottom = 12.dp)) {
            Glyph(R.drawable.gcai_glyph_info, p.danger, size = 20)
            Text(buildAnnotatedString {
                append("Your server is low on memory. Answers may get slow or stop. ")
                withStyle(SpanStyle(color = p.action, fontWeight = FontWeight.SemiBold)) { append("See why") }
            }, fontSize = 15.sp, lineHeight = 21.sp, color = p.text, modifier = Modifier.weight(1f).padding(start = 10.dp))
        }
        HorizontalDivider(color = p.glass.soft.copy(alpha = 0.18f))
        Spacer(Modifier.height(8.dp))
    }
}

/** In the chat itself, below the last message that is left out. */
@Composable
internal fun RoomLine(modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth().testTag("room-line"), verticalAlignment = Alignment.CenterVertically) {
    HorizontalDivider(Modifier.weight(1f), color = palette.line)
    Text("The model no longer sees what is above", fontSize = 14.sp, lineHeight = 19.sp, color = palette.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
    HorizontalDivider(Modifier.weight(1f), color = palette.line)
}

@Composable
private fun Part(color: Color?, name: String, bytes: Int, tag: String) = Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp).semantics(mergeDescendants = true) { }.testTag(tag), verticalAlignment = Alignment.CenterVertically) {
    if (color != null) Box(Modifier.padding(end = 12.dp).size(12.dp).background(color, RoundedCornerShape(4.dp)))
    Text(name, fontSize = 16.sp, lineHeight = 22.sp, color = palette.text, modifier = Modifier.weight(1f).padding(end = 12.dp))
    Text(ChatRoom.tokens(bytes.toLong()), fontSize = 16.sp, lineHeight = 22.sp, color = palette.soft)
}

/** What fills the chat, and the way out. */
@Composable
internal fun ConnectedChatActivity.RoomSheet() {
    if (!roomOpen) return
    val room = chatRoom()
    val close = { roomOpen = false }
    if (room == null || page != ConnectedChatActivity.Page.CHAT) { LaunchedEffect(Unit) { close() }; return }
    val p = palette
    val quiet = Modifier.padding(horizontal = 24.dp)
    Sheet("room-sheet", close) {
        SheetTitle("Room in this chat")
        FlowRow(quiet.padding(top = 6.dp).semantics(mergeDescendants = true) { }, horizontalArrangement = Arrangement.spacedBy(10.dp), itemVerticalAlignment = Alignment.Bottom) {
            Text(if (room.state == ChatRoom.State.FULL) "Full" else "${room.percent}%", style = titleLine(40), color = if (room.state == ChatRoom.State.OPEN) p.text else tone(room.state), modifier = Modifier.testTag("room-percent"))
            Text("About ${ChatRoom.tokens(room.used.toLong())} of ${ChatRoom.tokens(room.limit.toLong())} tokens", fontSize = 15.sp, lineHeight = 20.sp, color = p.soft, modifier = Modifier.padding(bottom = 7.dp))
        }
        Box(quiet.padding(top = 14.dp, bottom = 10.dp).fillMaxWidth().height(12.dp).clip(CircleShape).background(p.glass.track)) {
            Box(Modifier.fillMaxWidth((room.used.toFloat() / room.limit).coerceIn(0f, 1f)).fillMaxHeight().background(p.action)) }
        Part(p.action, "Messages and replies", room.used, "room-messages")
        Part(p.glass.track, "Free", room.limit - room.used, "room-free")
        if (room.left > 0) Text("The first ${room.left * 2} messages no longer fit. They stay in the chat, but the model does not see them.", fontSize = 15.sp, lineHeight = 21.sp, color = p.text, modifier = quiet.padding(top = 6.dp).testTag("room-left"))
        val words = attached.filter { it.isWords }.sumOf { it.bytes } + remember(history, room.left) { history.exchanges().drop(room.left).sumOf { one -> one.given.filter { it.isWords }.sumOf { it.bytes } } }
        val files = words + (beside?.files ?: 0)
        val rules = beside?.instructions ?: 0
        if (files > 0 || rules > 0) {
            HorizontalDivider(quiet.padding(vertical = 10.dp), color = p.line)
            Text("Goes along too, in room of its own", fontSize = 15.sp, lineHeight = 20.sp, color = p.soft, modifier = quiet.padding(bottom = 4.dp))
            if (files > 0) Part(null, "Files", files, "room-files")
            if (rules > 0) Part(null, "Project instructions", rules, "room-instructions")
        }
        HorizontalDivider(quiet.padding(vertical = 10.dp), color = p.line)
        Text("Tokens are pieces of words. These numbers are estimates, without pictures, sound and video. The app sends only the newest part of a long chat, so that it stays quick" + (if (own()) " and fits the model on your server." else " and does not cost more and more."),
            fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = quiet)
        HorizontalDivider(quiet.padding(top = 10.dp, bottom = 4.dp), color = p.line)
        val kept = saved()
        Row(Modifier.fillMaxWidth().clickable(enabled = shown.phase != LocalTurnController.Phase.RUNNING, role = Role.Button) { close(); startAfresh() }.heightIn(min = 60.dp).padding(horizontal = 24.dp, vertical = 8.dp).testTag("room-new-chat"),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Start a new chat", fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium, color = p.text)
                Text(if (kept) "This one stays as it is" else "This one is not saved. You are asked first", fontSize = 15.sp, lineHeight = 20.sp, color = p.soft)
            }
            Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 16)
        }
    }
}
