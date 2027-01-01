package com.goreecloud.ai.preview

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A spoken conversation: it listens, sends what was said like any other message, reads the answer aloud sentence by
 * sentence, and listens again. The microphone is only open while the screen says so.
 */
internal class Talk(private val app: ConnectedChatActivity, private var target: Long?) {
    enum class Now(val said: String) { LISTENING("Listening"), THINKING("Thinking"), SPEAKING("Speaking"), RESTING("Tap to talk") }
    var now by mutableStateOf(Now.RESTING); private set
    var muted by mutableStateOf(false); private set
    /** What is being said, by either side. */
    var line by mutableStateOf(""); private set
    var problem by mutableStateOf(false); private set
    private var reader = Spoken.Reader()
    private var before = -1L
    private var toSay = 0
    private var over = false
    private var round = 0

    fun listen() {
        if (over) return
        hush()
        problem = false
        line = ""
        if (muted) { now = Now.RESTING; return }
        if (app.ear.start(::heard)) now = Now.LISTENING else rest("Another app is using the microphone.")
    }

    private fun heard(turn: TurnTaking.Now) { if (now == Now.LISTENING) { if (turn == TurnTaking.Now.FINISHED) send() else rest() } }

    /** Tapping the diamond: done speaking, interrupt the answer, or start again. */
    fun tap() = when (now) {
        Now.LISTENING -> if (app.ear.seconds > 0.4f) send() else Unit
        Now.SPEAKING -> listen()
        Now.THINKING -> Unit
        Now.RESTING -> { muted = false; listen() }
    }

    fun mute() { muted = !muted; if (muted) { if (now == Now.LISTENING) rest() } else if (now == Now.RESTING) listen() }

    fun rest(said: String? = null) {
        hush()
        app.ear.close()
        now = Now.RESTING
        line = said.orEmpty()
        problem = said != null
    }

    fun show() { hush(); app.ear.close(); now = Now.RESTING; line = ""; app.takePhoto() }

    fun end() { over = true; hush(); app.ear.close() }

    private fun hush() { round++; toSay = 0; fits = false; queue.clear(); app.voice.hush() }

    private fun send() {
        val ear = app.ear
        now = Now.THINKING
        ear.finish { words ->
            if (over || now != Now.THINKING) return@finish
            val sound = if (words.isEmpty() && ear.makesWords != true && !app.own()) ear.sound() else null
            val made = ear.makesWords
            ear.close()
            if (words.isEmpty() && sound == null) { rest(if (app.own() && made != true) "This phone cannot turn speech into words, and your server reads words only." else null); return@finish }
            line = words
            reader = Spoken.Reader()
            before = Long.MAX_VALUE
            app.sayInTalk(words, sound, target) { sent: Boolean ->
                if (over || now != Now.THINKING) return@sayInTalk
                if (sent) { target = null; before = app.shown.id } else rest(app.failure ?: "That could not be sent.")
            }
        }
    }

    /** Called whenever the answer grew or ended. */
    fun look() {
        if (over || now != Now.THINKING && now != Now.SPEAKING || app.shown.id < before) return
        val shown = app.shown
        val ended = shown.phase == LocalTurnController.Phase.COMPLETE
        when (shown.phase) {
            LocalTurnController.Phase.RUNNING -> if (app.shelf.question != null) { rest("A tool needs your answer. End the talk to see it."); return }
            LocalTurnController.Phase.COMPLETE -> Unit
            LocalTurnController.Phase.IDLE -> return
            else -> { rest(if (shown.phase == LocalTurnController.Phase.CANCELLED) "The answer was stopped." else app.explain(shown.failure)); return }
        }
        val more = reader.next(shown.reply, ended)
        toSay += more.size
        if (fits) more.forEach(::say) else if (more.isNotEmpty()) {
            // The voice follows the language of the answer, so the first sentence decides it.
            queue += more
            if (queue.size == more.size) { val mine = round; app.voice.fit(more.first()) { wrong ->
                if (mine != round || over) return@fit
                if (wrong != null) rest(wrong.said + " The answer is in the chat.") else { fits = true; val all = queue.toList(); queue.clear(); all.forEach(::say) }
            } }
        }
        next()
    }

    private var fits = false
    private val queue = ArrayList<String>()
    private fun say(words: String) {
        val mine = round
        app.voice.say(words, begins = { if (mine == round && !over) { now = Now.SPEAKING; line = words } }, ends = { good ->
            if (mine == round && !over) { toSay--; if (good) next() else rest("The phone's voice stopped working. The answer is in the chat.") } })
    }

    private fun next() {
        if (toSay > 0) return
        if (app.shown.phase == LocalTurnController.Phase.COMPLETE) listen() else now = Now.THINKING
    }
}

private val Night = Color(0xFF09281C)
private val Bright = Color(0xFFCDF56A)

@Composable
internal fun ConnectedChatActivity.TalkScreen(talk: Talk) {
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(shown.id, shown.phase, shown.reply, shelf.question) { talk.look() }
    BackHandler { endTalk() }
    val moves = remember { motionAllowed(applicationContext) }
    Column(Modifier.fillMaxSize().background(Night).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }.safeDrawingPadding().testTag("talk"), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (privateChat) "Private chat" else chatTitle.ifEmpty { "New chat" }, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).semantics { heading() })
            GlyphButton(if (captions) R.drawable.gcai_glyph_captions_on else R.drawable.gcai_glyph_captions, if (captions) "Hide the words" else "Show the words", "talk-captions", tint = Color.White, size = 25) { turnCaptions() }
        }
        if (mayBeKept()) Text("The provider may keep what you say", fontSize = 15.sp, lineHeight = 21.sp, color = Color(0xFFFFB4AB), modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag("talk-data"))
        Column(Modifier.weight(1f).fillMaxWidth().widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(horizontal = 30.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Rings(talk, if (talk.now == Talk.Now.LISTENING) ear.loudness else 0f, moves)
            Text(if (talk.muted && talk.now == Talk.Now.RESTING) "Muted" else talk.now.said, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = Bright,
                modifier = Modifier.padding(top = 14.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("talk-state"))
            if (attached.isNotEmpty()) Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                attached.filter { it.isPicture }.take(4).forEach { Picture(null, it, Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)), large = false) } }
            val words = if (talk.now == Talk.Now.LISTENING) ear.said() else talk.line
            Box(Modifier.heightIn(min = 110.dp).padding(top = 10.dp), contentAlignment = Alignment.TopCenter) {
                if (captions || talk.problem) Text(words, style = TextStyle(fontSize = if (words.length > 150) 19.sp else 23.sp, lineHeight = if (words.length > 150) 28.sp else 33.sp, fontWeight = FontWeight.Medium), color = Color.White, textAlign = TextAlign.Center,
                    maxLines = 9, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("talk-words")) }
        }
        Row(Modifier.fillMaxWidth().widthIn(max = 480.dp).padding(start = 30.dp, end = 30.dp, bottom = 28.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            val quiet = Color(0x24FFFFFF)
            Round(if (talk.muted) R.drawable.gcai_glyph_mic_on else R.drawable.gcai_glyph_mute, if (talk.muted) "Unmute" else "Mute", "talk-mute", quiet, Color.White) { talk.mute() }
            Round(R.drawable.gcai_glyph_camera_on, "Show it", "talk-show", quiet, Color.White, enabled = !own() && talk.now != Talk.Now.THINKING && attached.size < Attachment.MAX) { talk.show() }
            Round(R.drawable.gcai_glyph_close, "End", "talk-end", Color.White, Night) { endTalk() }
        }
    }
}

@Composable
private fun Round(icon: Int, label: String, tag: String, ground: Color, on: Color, enabled: Boolean = true, onClick: () -> Unit) =
    Column(Modifier.width(92.dp).clip(RoundedCornerShape(24.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(62.dp).background(ground, CircleShape), contentAlignment = Alignment.Center) { Glyph(icon, if (enabled) on else on.copy(alpha = 0.4f), size = 27) }
        Text(label, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = if (enabled) Color.White else Color(0x99FFFFFF), modifier = Modifier.padding(top = 7.dp))
    }

/** The app's diamond with rings around it. They follow the voice while listening, breathe while speaking and stay still at rest. */
@Composable
private fun Rings(talk: Talk, loudness: Float, moves: Boolean) {
    val breath = if (moves && (talk.now == Talk.Now.SPEAKING || talk.now == Talk.Now.THINKING)) rememberInfiniteTransition(label = "rings").animateFloat(0f, 1f,
        infiniteRepeatable(tween(if (talk.now == Talk.Now.SPEAKING) 900 else 1_500, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "rings").value else 0f
    val voice by animateFloatAsState(if (moves) loudness else 0f, tween(90), label = "voice")
    val does = when (talk.now) { Talk.Now.LISTENING -> "Send now"; Talk.Now.SPEAKING -> "Interrupt"; Talk.Now.THINKING -> "Thinking"; Talk.Now.RESTING -> "Talk" }
    Box(Modifier.size(290.dp).clip(CircleShape).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = talk.now != Talk.Now.THINKING, role = Role.Button) { talk.tap() }
        .semantics { contentDescription = does }.testTag("talk-diamond"), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val unit = size.minDimension / 300f
            val push = voice * 16f + breath * 6f
            fun square(half: Float, corner: Float) = Triple(Offset(center.x - half * unit, center.y - half * unit), Size(half * 2 * unit, half * 2 * unit), CornerRadius(corner * unit))
            rotate(45f) {
                val rest = talk.now == Talk.Now.RESTING
                listOf(Triple(62f, 3f, 0.95f), Triple(80f, 2.5f, 0.55f), Triple(98f, 2f, 0.3f)).forEachIndexed { i, (half, thick, strong) ->
                    val (at, wide, corner) = square(half + push * (0.35f + 0.25f * i), (half + push * (0.35f + 0.25f * i)) * 0.3f)
                    drawRoundRect(Bright.copy(alpha = if (rest) strong * 0.35f else strong), at, wide, corner, Stroke(thick * unit))
                }
                val (at, wide, corner) = square(44f, 26f)
                drawRoundRect(if (rest && talk.muted) Bright.copy(alpha = 0.4f) else Bright, at, wide, corner)
            }
        }
        Glyph(when (talk.now) { Talk.Now.LISTENING -> R.drawable.gcai_glyph_mic_on; Talk.Now.RESTING -> if (talk.muted) R.drawable.gcai_glyph_mute else R.drawable.gcai_glyph_mic_on; else -> R.drawable.gcai_glyph_sparkle_on }, Night, size = 46)
    }
}
