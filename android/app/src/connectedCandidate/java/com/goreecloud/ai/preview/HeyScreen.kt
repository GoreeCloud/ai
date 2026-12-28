package com.goreecloud.ai.preview

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val Evergreen = Color(0xFF0E5C40)
private val Steps = listOf(196f to Color(0xFF126548), 142f to Color(0xFF17704F), 94f to Color(0xFF1D7C58))
private val Ring = Color(0xFF3A9C74)
private val Spark = Color(0xFFCDF56A)
private val Quiet = Color(0xFFCFE6DA)

private fun near(x: Float) = x.coerceIn(0f, 1f)
private fun out(x: Float) = 1f - (1f - near(x)).pow(3)
private fun both(x: Float) = near(x).let { if (it < 0.5f) 4 * it * it * it else 1f - (-2 * it + 2).pow(3) / 2 }
private fun back(x: Float) = near(x).let { val k = 1.4f; 1f + (k + 1) * (it - 1).pow(3) + k * (it - 1).pow(2) }
private fun wave(t: Float, k: Int) = 0.5f + 0.5f * sin(t * (2.1f + k * 1.3f) + k * 1.9f) * sin(t * (5.3f - k) + k)
/** The phone's voice does not say how loud it is, so the mark moves the way a voice does. */
private fun voice(t: Float) = min(1f, 0.12f + max(0f, sin(t * 7.3f) * 0.5f + sin(t * 11.9f + 1) * 0.32f + sin(t * 3.1f + 2) * 0.35f))

/** How far everything has moved. Each value goes toward where it belongs, so a change never jumps. */
private class Motion {
    /** Seconds since it opened. */
    var time by mutableFloatStateOf(0f)
    var answers = 0f; var shut = 0f; var thinks = 0f; var talks = 0f
    fun step(by: Float, hey: HeyTalk) {
        fun go(now: Float, on: Boolean, up: Float, down: Float) = near(now + by * if (on) up else -down)
        answers = go(answers, hey.now == HeyTalk.Now.ANSWERING || hey.now == HeyTalk.Now.TROUBLE || hey.now == HeyTalk.Now.CLOSING && answers > 0.5f, 1.25f, 1.6f)
        shut = go(shut, hey.now == HeyTalk.Now.CLOSING, 1.34f, 4f)
        thinks = go(thinks, hey.now == HeyTalk.Now.THINKING, 4f, 3f)
        val loud = if (hey.now == HeyTalk.Now.LISTENING) hey.ear.loudness else if (hey.speaking) voice(time * 0.9f + 4) * 0.75f else 0f
        talks += (loud - talks) * near(by * if (loud > talks) 16f else 7f)
        time += by
    }
    /** For people who want less movement: where everything would come to rest. */
    fun still(hey: HeyTalk) {
        time = 3f; answers = if (hey.now == HeyTalk.Now.ANSWERING || hey.now == HeyTalk.Now.TROUBLE) 1f else 0f
        shut = if (hey.now == HeyTalk.Now.CLOSING) 1f else 0f; thinks = if (hey.now == HeyTalk.Now.THINKING) 1f else 0f; talks = 0.25f
    }
}

/** The app's mark, in its own measure of 108. */
private class Mark {
    private fun path(d: String): Path = PathParser().parsePathString(d).toPath()
    val left = path("M42,72 L31,61 Q24,54 31,47 L46,32 Q54,24 62,32 L68,38")
    val right = path("M66,36 L77,47 Q84,54 77,61 L62,76 Q54,84 46,76 L40,70")
    val spark = path("M54 43 C55 50.5 57.5 53 65 54 C57.5 55 55 57.5 54 65 C53 57.5 50.5 55 43 54 C50.5 53 53 50.5 54 43Z")
    val long = PathMeasure().run { setPath(left, false); length }
}

/** Opens from a spark, listens, thinks and answers. The whole screen is one button that stops it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun HeyScreen(hey: HeyTalk) {
    val view = LocalView.current
    val moves = remember { motionAllowed(view.context) }
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    BackHandler { hey.close() }
    val said = hey.ear.said()
    LaunchedEffect(said) { hey.words() }
    val motion = remember { Motion() }
    if (moves) LaunchedEffect(Unit) {
        var last = 0L
        while (isActive) withFrameNanos { now -> if (last != 0L) motion.step(min(0.05f, (now - last) / 1e9f), hey); last = now }
    }
    val does = when (hey.now) { HeyTalk.Now.LISTENING -> if (said.isEmpty()) "Close" else "Send now"; HeyTalk.Now.THINKING -> "Stop"; HeyTalk.Now.ANSWERING -> if (hey.speaking) "Stop" else "Close"; else -> "Close" }
    BoxWithConstraints(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClickLabel = does, role = Role.Button) { hey.tap() }.testTag("hey")) {
        val mark = remember { Mark() }
        val shown by animateFloatAsState(if (hey.now == HeyTalk.Now.CLOSING) 0f else 1f, tween(if (moves) 260 else 0), label = "words")
        Canvas(Modifier.fillMaxSize()) { if (!moves) motion.still(hey); draw(motion, mark) }
        val high = maxHeight
        if (hey.now == HeyTalk.Now.LISTENING || hey.now == HeyTalk.Now.THINKING) {
            val words = if (hey.now == HeyTalk.Now.THINKING) hey.asked.ifEmpty { said } else said
            Words(words, moves, 90, TextStyle(fontSize = 25.sp, lineHeight = 33.sp, letterSpacing = (-0.3).sp, fontWeight = FontWeight.SemiBold, color = Color.White), Arrangement.Center,
                Modifier.align(Alignment.TopCenter).padding(top = high * 0.646f, bottom = 84.dp).graphicsLayer { alpha = shown }.testTag("hey-question"))
        }
        if (hey.now == HeyTalk.Now.ANSWERING || hey.now == HeyTalk.Now.TROUBLE) {
            val scroll = rememberScrollState()
            LaunchedEffect(scroll.maxValue) { if (moves) scroll.animateScrollTo(scroll.maxValue) else scroll.scrollTo(scroll.maxValue) }
            Column(Modifier.align(Alignment.TopCenter).fillMaxHeight().padding(top = high * 0.42f, bottom = 92.dp).navigationBarsPadding().verticalScroll(scroll)) {
                Words(hey.answer, moves && hey.now == HeyTalk.Now.ANSWERING, 230, TextStyle(fontSize = if (hey.answer.length > 420) 21.sp else 27.sp, lineHeight = if (hey.answer.length > 420) 30.sp else 37.sp, letterSpacing = (-0.3).sp, fontWeight = FontWeight.SemiBold, color = Color.White),
                    Arrangement.Start, Modifier.testTag("hey-answer"))
            }
        }
        Text(hey.said() + if (hey.mayKeep) "\nAn OpenRouter provider may keep what you say" else "", fontSize = 16.sp, lineHeight = 22.sp, color = Quiet, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 26.dp).padding(bottom = 30.dp)
                .graphicsLayer { alpha = shown * near((motion.time - 0.5f) * 4) }.semantics { liveRegion = LiveRegionMode.Polite }.testTag("hey-state"))
    }
}

/** Words come up one after the other, at about the pace of the voice. A screen reader gets them as one text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Words(text: String, moves: Boolean, pace: Long, style: TextStyle, side: Arrangement.Horizontal, modifier: Modifier) {
    val words = text.split(' ', '\n').filter { it.isNotEmpty() }
    var up by remember { mutableIntStateOf(0) }
    LaunchedEffect(words.size) {
        if (words.size < up) up = words.size
        // A word that is late because the next sentence began already comes at once.
        val before = up
        while (up < words.size) { up++; delay(if (words.size - before > 60 || !moves) 0 else pace) }
    }
    FlowRow(modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 26.dp).clearAndSetSemantics { contentDescription = text; if (text.isEmpty()) hideFromAccessibility() }, horizontalArrangement = side) {
        words.forEachIndexed { i, word ->
            val a by animateFloatAsState(if (!moves || i < up) 1f else 0f, tween(if (moves) 300 else 0), label = "word")
            Text("$word ", style = style, modifier = Modifier.graphicsLayer { alpha = a; translationY = (1f - a) * 9.dp.toPx() })
        }
    }
}

private fun DrawScope.diamond(at: Offset, half: Float, color: Color, alpha: Float, line: Float? = null) {
    if (alpha <= 0.003f || half <= 0f) return
    rotate(45f, at) {
        drawRoundRect(color.copy(alpha = near(alpha)), Offset(at.x - half, at.y - half), Size(half * 2, half * 2), CornerRadius(half * 0.6f), if (line == null) androidx.compose.ui.graphics.drawscope.Fill else Stroke(line))
    }
}

private fun DrawScope.draw(m: Motion, mark: Mark) {
    val t = m.time
    // Drawn for a screen of 342 by 700.
    val u = min(size.width / 342f, size.height / 700f)
    val high = size.height / 700f
    val open = out((t - 0.28f) / 0.95f); val shut = both(m.shut); val answers = both(m.answers); val talk = m.talks; val think = m.thinks
    val home = size.height - 54 * u
    var y = home + (286 * high - home) * back(t / 0.95f)
    y += (150 - 286) * high * answers
    y += (home - y) * shut
    val at = Offset(size.width / 2, y)
    // Wide enough for the farthest corner, whatever the shape of the screen.
    val cover = open * (1 - shut) * (size.width / 2 + max(y, size.height - y)) * 0.96f
    if (cover > 1) diamond(at, cover, Evergreen, 1f)
    if (open > 0.4f) {
        val rest = 0.35f + 0.65f * max(talk, think * 0.35f)
        val z = (1 - 0.38f * answers) * (1 - shut) * near((open - 0.4f) * 1.7f)
        Steps.forEachIndexed { k, (half, color) ->
            val r = (half + (talk * 46 + 10) * (wave(t, k) - 0.35f) * (1 + k * 0.15f)) * z
            diamond(at, r * (0.82f + 0.18f * rest) * u, color, near((open - 0.4f) * 2) * (1 - shut))
        }
    }
    if (open > 0) repeat(6) { i ->
        var p = (t * 0.34f + i / 6f) % 1f
        if (think > 0.5f) p = 1 - p
        val r = (58 + p * 250) * (if (answers > 0.5f) 0.8f else 1f) * (0.9f + 0.1f * talk)
        diamond(at, r * u, Ring, sin(PI.toFloat() * p) * (0.5f + 0.5f * talk) * open * (1 - shut), (1.4f + 2.4f * talk * (1 - p)) * u)
    }
    val s = 2.05f * (1 - 0.42f * answers) * (1 - 0.75f * shut) * (1 + 0.06f * talk) * u
    val drawn = both((t - 0.35f) / 0.8f) * (1 - both(m.shut * 1.6f))
    val gap = talk * 6 + think * (2.2f + 2.2f * sin(t * 4.4f))
    val degrees = 180f / PI.toFloat()
    withTransform({ translate(at.x, at.y); scale(s, s, Offset.Zero); rotate(think * sin(t * 2.6f) * 0.09f * degrees, Offset.Zero); translate(-54f, -54f) }) {
        if (drawn > 0.01f) listOf(mark.left to -1f, mark.right to 1f).forEach { (path, way) ->
            withTransform({ translate(way * gap * 0.72f, way * gap * 0.72f) }) {
                drawPath(path, Color.White, style = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = if (drawn >= 0.999f) null else PathEffect.dashPathEffect(floatArrayOf(mark.long * drawn, mark.long * 2))))
                if (think > 0.02f) drawPath(path, Spark, alpha = think, style = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(16f, mark.long - 16), t * 105)))
            }
        }
        val k = (if (t < 0.35f) 0.55f + 0.135f * sin(t * 20) else 1f) * (1 + talk * 0.35f)
        withTransform({ translate(54f, 54f); scale(k, k, Offset.Zero); rotate((both((t - 0.1f) / 0.95f) * PI.toFloat() / 2 + think * t * 0.6f) * degrees, Offset.Zero); translate(-54f, -54f) }) {
            drawPath(mark.spark, Spark, alpha = near(t * 8) * (1 - near((m.shut - 0.8f) * 5)))
        }
    }
}
