package com.goreecloud.ai.preview

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Three things that are easy to miss. Each is said once, beside the real button, and never in the way of it. */
internal enum class Tip(val title: String, val words: String) {
    WHO("Pick who answers", "Tap here to use your own server, OpenRouter or one exact model, or to leave the choice to the app."),
    ADD("Add more than words", "Photos, files, sound, a video or a saved prompt. You see what goes along before you send."),
    ROOM("See how full a chat is", "The ring closes as the chat grows. Tap it to see what fills it, or start a new chat in time.")
}

/** Where a button is right now, so that its tip can point at it. */
@Composable
internal fun Modifier.tipped(app: ConnectedChatActivity, tip: Tip): Modifier {
    DisposableEffect(tip) { onDispose { app.tipSpots.remove(tip) } }
    return if (app.tip == null) this else onGloballyPositioned { app.tipSpots[tip] = it.boundsInRoot() }
}

/** The tip whose turn it is, once its button is there and nothing else is going on. */
@Composable
internal fun ConnectedChatActivity.Tips(calm: Boolean) {
    val tip = tip ?: return
    val spot = tipSpots[tip] ?: return
    if (!calm || spot.isEmpty) return
    val p = palette
    val ground = if (p.dark) Color(0xFFECF5F0) else Color(0xFF0B3325)
    val words = if (p.dark) Color(0xFF0F241B) else Color.White
    val soft = if (p.dark) Color(0xFF3B4F45) else Color(0xFFD5EADF)
    val bright = if (p.dark) Color(0xFF0E5C40) else Lime
    val edge = with(LocalDensity.current) { 14.dp.toPx() }
    val gap = with(LocalDensity.current) { 14.dp.toPx() }
    var high by remember(tip) { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val room = constraints.maxWidth
        val wide = with(LocalDensity.current) { minOf(room - 2 * edge, 330.dp.toPx()) }
        val left = (spot.center.x - wide / 2).coerceIn(edge, room - wide - edge)
        val density = LocalDensity.current
        // The button keeps working. The ring only says which one is meant.
        val ring = with(density) { 3.dp.toPx() }
        Box(Modifier.offset { IntOffset((spot.left - ring).roundToInt(), (spot.top + ring).roundToInt()) }.size(with(density) { (spot.width + 2 * ring).toDp() }, with(density) { (spot.height - 2 * ring).toDp() })
            .border(3.dp, if (p.dark) Lime else p.action, CircleShape).clearAndSetSemantics { })
        val tail = (spot.center.x - left).coerceIn(30f, wide - 30f)
        Column(Modifier.offset { IntOffset(left.roundToInt(), (spot.top - high - gap).roundToInt().coerceAtLeast(0)) }.width(with(density) { wide.toDp() }).onSizeChanged { high = it.height }
            .drawBehind { val side = 20.dp.toPx(); rotate(45f, Offset(tail, size.height - 2.dp.toPx())) { drawRoundRect(ground, Offset(tail - side / 2, size.height - 2.dp.toPx() - side / 2), Size(side, side), CornerRadius(4.dp.toPx())) } }
            .shadow(14.dp, RoundedCornerShape(26.dp)).background(ground, RoundedCornerShape(26.dp)).padding(start = 20.dp, end = 12.dp, top = 18.dp, bottom = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite; paneTitle = "Tip" }.testTag("tip-" + tip.name.lowercase())) {
            Text(tip.title, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, color = words, modifier = Modifier.padding(end = 8.dp).semantics { heading() })
            Text(tip.words, fontSize = 16.sp, lineHeight = 23.sp, color = soft, modifier = Modifier.padding(top = 5.dp, end = 8.dp))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("${tip.ordinal + 1} of ${Tip.entries.size}", fontSize = 15.sp, lineHeight = 20.sp, color = soft)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val last = tip == Tip.entries.last()
                    if (!last) TextButton({ endTips() }, Modifier.heightIn(min = 48.dp).testTag("tip-skip")) { Text("Skip tips", fontSize = 16.sp, color = words) }
                    TextButton({ nextTip() }, Modifier.heightIn(min = 48.dp).testTag("tip-next")) { Text(if (last) "Done" else "Next", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = bright) }
                }
            }
        }
    }
}

/** Setup, tips, widgets, reporting a problem, and what this app is. */
@Composable
internal fun ConnectedChatActivity.HelpPage(modifier: Modifier) {
    val version = ReportDraft.version()
    Column(modifier.verticalScroll(rememberScrollState())) {
        HelpLine(R.drawable.gcai_glyph_compass, "Go through setup again", "Your connections, chats and settings stay as they are", "help-setup") { startGuide() }
        HelpLine(R.drawable.gcai_glyph_tip, "Show the tips again", "Three tips, at the buttons they explain", "help-tips") { startTips() }
        HelpLine(R.drawable.gcai_glyph_widgets, "Home screen widgets", "Ask, Latest answer and Today", "help-widgets", last = true) { choosingWidget = true }
        HelpGroup("Something is wrong")
        HelpLine(R.drawable.gcai_glyph_bug, "Report a problem", if (report.empty()) "You see everything before it leaves the phone" else "Yours is still here, not deleted", "help-report") { reportProblem = null; openPage(ConnectedChatActivity.Page.REPORT) }
        HelpLine(R.drawable.gcai_glyph_shield_warning, "Report a security problem", "Only GoreeCloud sees it, not the public. Needs a GitHub account", "help-security", last = true) { openOutside(ProblemReport.SECURITY) }
        reportProblem?.let { Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = palette.danger, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
        HelpGroup("About")
        val build = "Build " + BuildConfig.VERSION_CODE + ", on Android " + android.os.Build.VERSION.RELEASE
        HelpLine(R.drawable.gcai_glyph_info, "Version $version", build, "help-version", tail = { CopyButton("Copy version", "GoreeCloud AI $version, $build", "help-version-copy") })
        HelpLine(R.drawable.gcai_glyph_code, "Source code", "GoreeCloud/ai on GitHub", "help-source", last = true) { openOutside(ProblemReport.SOURCE) }
    }
}

@Composable
private fun HelpGroup(text: String) = Text(text, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = palette.soft,
    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 26.dp, bottom = 4.dp).semantics { heading() })

@Composable
private fun HelpLine(icon: Int, title: String, detail: String, tag: String, last: Boolean = false, tail: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null) {
    val p = palette
    Row(Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)).testTag(tag).heightIn(min = 72.dp).padding(start = 24.dp, end = if (tail == null) 20.dp else 6.dp, top = 13.dp, bottom = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, p.quiet, size = 26)
        Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium, color = p.text)
            Text(detail, fontSize = 15.sp, lineHeight = 21.sp, color = p.soft)
        }
        if (tail != null) tail() else Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18)
    }
    if (!last) HorizontalDivider(color = p.line)
}
