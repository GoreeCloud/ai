package com.goreecloud.ai.preview

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goreecloud.ui.material3.GoreeAiProvider
import kotlinx.coroutines.delay

/** Whether this phone has a way to a network right now. It looks at the phone only and asks nobody outside. */
internal object Signal {
    /** True until the phone says otherwise, so that a wrong guess never keeps a message back. */
    var there by mutableStateOf(true); private set
    private var watches = false
    private val main = Handler(Looper.getMainLooper())

    /** Tests say what the phone would say. */
    internal var pretend: Boolean? = null
        set(now) { field = now; if (now != null) there = now }
    private fun way(all: ConnectivityManager) = all.activeNetwork?.let { all.getNetworkCapabilities(it) }?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    fun look(context: Context): Boolean { try { there = pretend ?: way(context.getSystemService(ConnectivityManager::class.java)) } catch (_: RuntimeException) { there = true }; return there }

    fun watch(context: Context) {
        look(context)
        if (watches) return
        val app = context.applicationContext; val all = app.getSystemService(ConnectivityManager::class.java) ?: return
        fun again() { main.post { look(app) } }
        try {
            all.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = again()
                // Another network may take over in this moment, so what is there is read and not assumed.
                override fun onLost(network: Network) { again(); main.postDelayed({ look(app) }, 1_500) }
                override fun onCapabilitiesChanged(network: Network, now: NetworkCapabilities) = again()
            })
            watches = true
        } catch (_: RuntimeException) { there = true }
    }
}

/** Why nothing new can be answered. No way out of this phone, or a server that does not answer. */
internal enum class Gone { NET, SERVER }

/** A server on this very phone needs no network, so the server itself is asked before anything is said about it. */
internal fun ConnectedChatActivity.gone(): Gone? = when {
    !hasAi() -> null
    own() -> if (serverThere != false) null else if (Signal.there) Gone.SERVER else Gone.NET
    Signal.there -> null
    else -> Gone.NET
}

/** Asks the person's own server whether it is there, once when it matters, and now and then while it is not. */
@Composable
internal fun ConnectedChatActivity.WatchServer() {
    val own = own()
    LaunchedEffect(own, Signal.there, foreground, askedServer) {
        if (!own || !foreground) return@LaunchedEffect
        while (true) { val here = ai?.let { OwnAi.status(it) } != null; serverThere = here; if (here) break; delay(20_000) }
    }
}

// ---------------------------------------------------------------- Nothing can be answered now

/** The line of the app, cut, with the light out. */
@Composable
internal fun Cut(size: Dp, color: Color = palette.soft) = Canvas(Modifier.size(size)) {
    val u = this.size.minDimension / 24f; val w = 1.8f * u
    drawLine(color, Offset(1.5f * u, 12 * u), Offset(5.5f * u, 12 * u), w, StrokeCap.Round); drawLine(color, Offset(18.5f * u, 12 * u), Offset(22.5f * u, 12 * u), w, StrokeCap.Round)
    val shape = androidx.compose.ui.graphics.Path().apply { moveTo(12 * u, 6.8f * u); lineTo(17.2f * u, 12 * u); lineTo(12 * u, 17.2f * u); lineTo(6.8f * u, 12 * u); close() }
    drawPath(shape, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.3f * u, 2.9f * u))))
}

/** The sign of the app with its light out, on a line that ends before it. */
@Composable
private fun OutSign() {
    val p = palette; val faint = p.quiet.copy(alpha = 0.42f).compositeOver(p.canvas)
    Canvas(Modifier.fillMaxWidth().height(104.dp)) {
        val y = size.height / 2; val w = 3.dp.toPx(); fun x(at: Int) = at.dp.toPx()
        drawLine(p.action, Offset(0f, y), Offset(x(80), y), w, StrokeCap.Round)
        for (at in listOf(94, 223)) drawLine(faint, Offset(x(at), y), Offset(x(at + 6), y), w, StrokeCap.Round)
        drawLine(p.line, Offset(x(242), y), Offset(size.width, y), w)
        val unit = x(104) / 64f
        withTransform({ translate(x(110), 0f); scale(unit, unit, Offset.Zero); translate(-22f, -22f) }) {
            val line = Stroke(5.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(markOne, faint, style = line); drawPath(markTwo, faint, style = line); drawPath(markSpark, faint, style = Stroke(2.6f, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun Way(icon: Int, title: String, detail: String, tag: String, go: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = go).testTag(tag).heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, p.action, size = 25)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
            Text(detail, fontSize = 15.sp, lineHeight = 21.sp, color = p.soft)
        }
        Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 17)
    }
}

/** A new chat while nothing can be answered: what is wrong, what still works, and a way to look again. */
@Composable
internal fun ConnectedChatActivity.StillPage(why: Gone, modifier: Modifier, room: PaddingValues, rest: () -> Unit) {
    val p = palette
    val context = LocalContext.current
    var looked by remember(why) { mutableIntStateOf(0) }
    var looking by remember(why) { mutableStateOf(false) }
    var paying by remember { mutableStateOf(false) }
    LaunchedEffect(looked) { if (looked > 0) { looking = true; delay(if (why == Gone.NET) 900 else 3_000); looking = false } }
    Column(modifier.verticalScroll(rememberScrollState()).padding(room).padding(top = 10.dp, bottom = 16.dp).testTag(if (why == Gone.NET) "no-connection" else "no-server")) {
        OutSign()
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 12.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            Text(if (why == Gone.NET) "You are not connected" else "Your server does not answer", style = titleLine(31), color = p.text, modifier = Modifier.semantics { heading() })
            Text(if (why == Gone.NET) "New answers need the internet. What is on this phone is still here." else "This phone is connected. Your GoreeCloud AI server may be off or restarting. Nothing was sent anywhere else.",
                fontSize = 17.sp, lineHeight = 25.sp, color = p.soft, modifier = Modifier.padding(top = 10.dp))
        }
        if (why == Gone.NET) {
            Way(R.drawable.gcai_glyph_chats, "Read your chats", "Also their pictures and files", "still-chats") { rest(); openPage(ConnectedChatActivity.Page.RECENT) }
            HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = p.line)
            Way(R.drawable.gcai_glyph_edit, "Write a prompt", "It is kept on this phone", "still-prompts") { rest(); openPage(ConnectedChatActivity.Page.PROMPTS) }
        } else {
            if (GoreeAiProvider.OpenRouter in ai?.state?.saved.orEmpty()) {
                Way(R.drawable.gcai_glyph_cloud, "Use OpenRouter instead", "Asks first, and can cost money", "still-openrouter") { paying = true }
                HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = p.line)
            }
            Way(R.drawable.gcai_glyph_server, "Look at the server", "Its address, and a test of the connection", "still-server") { rest(); openPage(ConnectedChatActivity.Page.AI) }
        }
        Button({ if (why == Gone.NET) Signal.look(context) else askedServer++; looked++ }, Modifier.padding(start = 24.dp, top = 16.dp).heightIn(min = 50.dp).testTag("still-again"), enabled = !looking, colors = quietButton(), contentPadding = PaddingValues(horizontal = 24.dp)) {
            Text(if (looking) "Looking" else if (looked > 0) "Still nothing. Try again" else "Try again", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
    if (paying) AlertDialog(onDismissRequest = { paying = false }, title = { Text("Use OpenRouter?") }, text = { Text("Your next messages go to OpenRouter and can cost money, within your daily limit. Your server is used again when you choose it.") },
        confirmButton = { TextButton({ paying = false; only(GoreeAiProvider.OpenRouter) { if (!automatic) chooseMode(routerMode) } }, Modifier.testTag("still-openrouter-yes")) { Text("Use OpenRouter") } }, dismissButton = { TextButton({ paying = false }) { Text("Cancel") } })
}

/** In the message box. Written words are safe, and nothing is sent by itself later. */
@Composable
internal fun ConnectedChatActivity.StillNote(inChat: Boolean, modifier: Modifier = Modifier) {
    val why = gone() ?: return
    if (why == Gone.SERVER && !inChat) return
    val blank = inChat && !privateChat && history.exchanges().isEmpty() && shown.phase == LocalTurnController.Phase.IDLE
    val words = when {
        prompt.isNotBlank() || attached.isNotEmpty() -> if (why == Gone.NET) "Not connected. Your words stay here until you can send them" else "Your server does not answer now. Your words stay here"
        blank -> "What you write stays here"
        why == Gone.NET -> "Not connected. What you write stays here"
        else -> "Your server does not answer now"
    }
    Row(modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("still-note").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Cut(22.dp, palette.glass.soft)
        Text(words, fontSize = 15.sp, lineHeight = 21.sp, color = palette.glass.soft, modifier = Modifier.weight(1f).padding(start = 12.dp))
    }
}

// ---------------------------------------------------------------- Something is on its way

/** One light for the whole page. It is still when the person turned movement off. */
@Composable
private fun light(): Float? {
    val context = LocalContext.current
    return if (!remember { motionAllowed(context) }) null else rememberInfiniteTransition(label = "loading").animateFloat(0f, 1f, infiniteRepeatable(tween(2_400, easing = CubicBezierEasing(0.4f, 0f, 0.5f, 1f))), label = "light").value
}
/** How bright the part at [at], from 0 at the top to 1 at the bottom, is right now. */
private fun glow(light: Float?, at: Float): Float { if (light == null) return 0.8f; val away = kotlin.math.abs(light * 1.4f - 0.1f - at); return 0.5f + 0.5f * (1f - away / 0.3f).coerceIn(0f, 1f) }

@Composable
private fun Bar(share: Float, height: Dp, bright: Float, modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth(share).height(height).alpha(bright).background(palette.tint, CircleShape))

/** Steps on the line of the app, before it is known what they say. */
@Composable
internal fun Spine(rows: Int, modifier: Modifier = Modifier, from: Float = 0f, to: Float = 1f) {
    val p = palette; val light = light()
    val first = floatArrayOf(0.52f, 0.64f, 0.46f, 0.57f, 0.5f, 0.61f); val second = floatArrayOf(0.7f, 0.58f, 0.74f, 0.49f, 0.66f, 0.54f)
    val line = p.quiet.copy(alpha = 0.35f)
    Column(modifier.fillMaxWidth().drawBehind {
        val x = 13.dp.toPx(); val top = 14.dp.toPx(); val end = size.height - 34.dp.toPx(); val w = 2.dp.toPx()
        drawLine(line, Offset(x, top), Offset(x, end), w)
        if (light != null) { val long = 70.dp.toPx(); val at = top - long + (end - top + long) * ((light * 1.4f - 0.1f - from) / (to - from)).coerceIn(0f, 1f)
            clipRect(0f, top, size.width, end) { drawRect(Brush.verticalGradient(listOf(p.action.copy(alpha = 0f), p.action), at, at + long), Offset(x - w / 2, at), Size(w, long)) } }
    }) {
        repeat(rows) { i ->
            val bright = glow(light, from + (to - from) * i / rows)
            Row(Modifier.fillMaxWidth().padding(bottom = 22.dp)) {
                Box(Modifier.size(28.dp).background(p.canvas, CircleShape), contentAlignment = Alignment.Center) { Box(Modifier.size(16.dp).rotate(45f).clip(RoundedCornerShape(5.dp)).alpha(bright).background(p.tint)) }
                Column(Modifier.weight(1f).padding(start = 14.dp, top = 7.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) { Bar(first[i % 6], 14.dp, bright); Bar(second[i % 6], 11.dp, bright) }
            }
        }
    }
}

/** A list that the person's server or a service is asked for. */
@Composable
internal fun ListBones(words: String, modifier: Modifier = Modifier, rows: Int = 6) = Column(modifier.fillMaxWidth().testTag("loading-list").semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
    Text(words, fontSize = 16.sp, lineHeight = 23.sp, color = palette.soft, modifier = Modifier.padding(bottom = 18.dp))
    Spine(rows)
}

/** Only when it takes long enough to be noticed: a short wait with a flash in it feels longer. */
@Composable
internal fun Lately(key: Any?, content: @Composable () -> Unit) {
    var late by remember(key) { mutableStateOf(false) }
    LaunchedEffect(key) { delay(180); late = true }
    if (late) content()
}

/** A chat that is being opened. Its name is known, so it is there from the start. */
@Composable
internal fun ChatBones(title: String) {
    val p = palette; val light = light()
    @Composable fun bubble(width: Dp, at: Float) = Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { Box(Modifier.size(width, 50.dp).alpha(glow(light, at)).background(p.tint, RoundedCornerShape(26.dp, 26.dp, 8.dp, 26.dp))) }
    Column(Modifier.fillMaxSize().background(p.canvas).clickable(enabled = false) { }.testTag("loading-chat").semantics { contentDescription = "Opening $title"; liveRegion = LiveRegionMode.Polite }.statusBarsPadding().then(pageSides)) {
        Text(title, style = rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 70.dp, end = 60.dp, top = 18.dp, bottom = 18.dp))
        Column(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp).clip(RoundedCornerShape(0.dp))) {
            bubble(236.dp, 0f)
            Row(Modifier.padding(top = 26.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Mark(26, Modifier.alpha(glow(light, 0.15f)))
                Text("GoreeCloud AI", fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(start = 12.dp))
            }
            Spine(3, from = 0.2f, to = 0.65f)
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) { listOf(1f, 0.94f, 0.97f, 0.61f).forEachIndexed { i, share -> Bar(share, 15.dp, glow(light, 0.68f + i * 0.05f)) } }
            Spacer(Modifier.height(32.dp)); bubble(172.dp, 0.95f)
        }
        // The message box is where it will be. It takes words as soon as the chat is here.
        Column(Modifier.fillMaxWidth().background(p.glass.dock.copy(alpha = 1f), RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)).navigationBarsPadding().heightIn(min = 132.dp)) {
            Text("Reply", fontSize = 18.sp, lineHeight = 26.sp, color = p.glass.soft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp))
        }
    }
}
