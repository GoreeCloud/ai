package com.goreecloud.ai.preview

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goreecloud.ui.material3.GoreeAi
import com.goreecloud.ui.material3.GoreeAiCheck
import com.goreecloud.ui.material3.GoreeAiProvider
import kotlinx.coroutines.launch

/** The first minutes with the app. Every step can be left for later, and going through it again changes nothing by itself. */
internal enum class GuideStep { WELCOME, WHO, SERVER, ROUTER, AWAY, READY }
/** Who should answer. Nothing is asked until it is connected as well. */
internal enum class GuideWants { BOTH, SERVER, ROUTER }

internal fun ConnectedChatActivity.guideSteps(): List<GuideStep> = when (guideWants) {
    GuideWants.BOTH -> listOf(GuideStep.WHO, GuideStep.SERVER, GuideStep.ROUTER, GuideStep.AWAY)
    GuideWants.SERVER -> listOf(GuideStep.WHO, GuideStep.SERVER, GuideStep.AWAY)
    GuideWants.ROUTER -> listOf(GuideStep.WHO, GuideStep.ROUTER, GuideStep.AWAY)
}

private val Mint = Color(0xFF8FCFB0)
private val Waiting = Color(0xFF2C8261)

/** The two strands of the app's own icon. Apart at the beginning, woven together at the end. */
@Composable
private fun Weave(gap: Float, spark: Color, size: Dp, modifier: Modifier = Modifier) {
    val moves = LocalContext.current.let { remember { motionAllowed(it) } }
    val now by animateFloatAsState(gap, if (moves) spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow) else snap(), label = "weave")
    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        val unit = this.size.minDimension / 64f
        val line = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        withTransform({ scale(unit, unit, Offset.Zero); translate(-22f, -22f) }) {
            translate(-now, -now * .55f) { drawPath(markOne, Color.White, style = line) }
            translate(now, now * .55f) { drawPath(markTwo, Mint, style = line) }
            drawPath(markSpark, spark)
        }
    }
}

/** The icon's outline again and again, as quiet as the watermark on Home. */
private fun DrawScope.echoes(color: Color, at: Offset, sizes: List<Dp>) = rotate(45f, at) {
    sizes.forEach { size ->
        val side = size.toPx() * .7f
        drawRoundRect(color, Offset(at.x - side / 2, at.y - side / 2), Size(side, side), CornerRadius(side * .3f), Stroke(2.dp.toPx()))
    }
}

@Composable
internal fun GuideButton(text: String, tag: String, bright: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val p = palette
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 58.dp).testTag(tag), enabled, shape = CircleShape,
        colors = if (bright) ButtonDefaults.buttonColors(containerColor = Lime, contentColor = Pine) else quietButton()) { Text(text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = if (!enabled) p.soft else Color.Unspecified) }
}

@Composable
private fun Later(text: String, color: Color, tag: String, onClick: () -> Unit) =
    TextButton(onClick, Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp).testTag(tag)) { Text(text, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = color) }

@Composable
internal fun ConnectedChatActivity.GuidePage() {
    val step = guide ?: return
    when (step) {
        GuideStep.WELCOME -> Whole(gap = 11f, spark = Waiting) {
            Text("Ask anything.\nYou choose who answers.", style = titleLine(40), color = palette.onField, modifier = Modifier.semantics { heading() }.testTag("guide-welcome"))
            Text("Your own server at home, or models online. Your chats stay encrypted on this phone.", fontSize = 18.sp, lineHeight = 27.sp, color = palette.onFieldSoft, modifier = Modifier.padding(top = 14.dp, bottom = 26.dp))
            GuideButton("Set it up", "guide-start", bright = true) { guideTo(GuideStep.WHO) }
            Later("Look around first", palette.onField, "guide-later") { endGuide() }
        }
        GuideStep.READY -> Whole(gap = 0f, spark = Lime) {
            Text(if (hasAi()) "Ready.\nWhat comes first?" else "Ready.", style = titleLine(40), color = palette.onField, modifier = Modifier.semantics { heading() }.testTag("guide-ready"))
            Text(when {
                mixed() -> "Your server answers when it is good enough, OpenRouter when it is not."
                own() -> "Your server answers."
                hasAi() -> "OpenRouter answers."
                else -> "AI is off until you connect your own. Everything else works."
            }, fontSize = 18.sp, lineHeight = 26.sp, color = palette.onFieldSoft, modifier = Modifier.padding(top = 12.dp, bottom = 20.dp))
            if (hasAi()) {
                First(R.drawable.gcai_glyph_dinner, "Plan dinners for this week", "Plan dinners for this week. We are ") { endGuide(it) }
                First(R.drawable.gcai_glyph_mail, "Explain a letter I got", "Explain this letter in plain words:\n") { endGuide(it) }
                First(R.drawable.gcai_glyph_browser, "Make a small website", "Build a website for ") { endGuide(it) }
                HorizontalDivider(Modifier.padding(bottom = 18.dp), color = palette.watermark)
            }
            GuideButton(if (hasAi()) "Ask something else" else "Look around", "guide-done", bright = true) { endGuide() }
        }
        GuideStep.WHO -> Step("Who should\nanswer?", 8f, body = {
            Column(Modifier.selectableGroup()) {
                Who(GuideWants.BOTH, R.drawable.gcai_glyph_sparkle, "Pick for me", "Your server when it is good enough, OpenRouter when it is not.")
                Who(GuideWants.SERVER, R.drawable.gcai_glyph_server, "Only my server", "Runs at home. Answers cost nothing and nothing leaves it.")
                Who(GuideWants.ROUTER, R.drawable.gcai_glyph_cloud, "Only OpenRouter", "Many models online. You pay for what you use.")
            }
            Small("Every answer says who gave it and why.", Modifier.padding(top = 16.dp))
        }) {
            GuideButton("Continue", "guide-next") { guideTo(if (guideWants == GuideWants.ROUTER) GuideStep.ROUTER else GuideStep.SERVER) }
            Later("Decide later", palette.action, "guide-skip") { guideTo(GuideStep.AWAY) }
        }
        GuideStep.SERVER -> Connect(server = true)
        GuideStep.ROUTER -> Connect(server = false)
        GuideStep.AWAY -> Step("Leave while\nit writes", 0f, body = {
            Turn("Tell me when it is done", "A notification says that an answer is ready. It does not show the answer.", guideTells, "guide-tell") { guideTells = it }
            Turn("Keep writing when I leave", "Finishes an answer after you switch to another app.", finishAway, "guide-away") { keepFinishAway(it) }
            if (guideTells && android.os.Build.VERSION.SDK_INT >= 33 && !canNotify) Small("Android asks you once to allow notifications.", Modifier.padding(top = 18.dp))
        }) {
            GuideButton("Continue", "guide-next") { tellMe(guideTells); guideTo(GuideStep.READY) }
        }
    }
}

/** A page of color from edge to edge, for the beginning and the end. */
@Composable
private fun Whole(gap: Float, spark: Color, words: @Composable ColumnScope.() -> Unit) {
    val p = palette
    // The words and buttons come first. The picture takes the room they leave, and none on a low screen or with very large text.
    Column(Modifier.fillMaxSize().background(p.field).clipToBounds().then(pageSides), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().statusBarsPadding(), contentAlignment = Alignment.Center) {
            val art = minOf(236.dp, maxHeight * .72f, maxWidth * .72f)
            if (art >= 64.dp) Box(Modifier.fillMaxSize().drawEchoes(p.watermark, listOf(art * 1.4f, art * 1.86f, art * 2.37f, art * 2.97f)), contentAlignment = Alignment.Center) { Weave(gap, spark, art) }
        }
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 14.dp), content = words)
    }
}

private fun Modifier.drawEchoes(color: Color, sizes: List<Dp>, at: DrawScope.(Size) -> Offset = { Offset(it.width / 2, it.height / 2) }) =
    drawBehind { echoes(color, at(size), sizes) }

/** One step: where you are, one question, what to do about it. */
@Composable
private fun ConnectedChatActivity.Step(title: String, gap: Float, body: @Composable ColumnScope.() -> Unit, foot: @Composable ColumnScope.() -> Unit) {
    val p = palette
    val steps = guideSteps()
    val large = LocalDensity.current.fontScale > 1.25f
    BoxWithConstraints(Modifier.fillMaxSize().background(p.canvas)) {
        // Very large text and low screens scroll as a whole, so that nothing hides under the button.
        val together = large || maxHeight < 600.dp
        val low = maxHeight < 780.dp
        val moves = rememberScrollState()
        Column(Modifier.fillMaxSize().then(if (together) Modifier.verticalScroll(rememberScrollState()) else Modifier)) {
            Box(Modifier.fillMaxWidth().background(p.field).clipToBounds().drawEchoes(p.watermark, listOf(300.dp, 400.dp, 510.dp)) { Offset(it.width - 89.dp.toPx(), it.height - 99.dp.toPx()) }.statusBarsPadding().then(pageSides)) {
                Weave(gap, Waiting, if (large) 72.dp else 146.dp, Modifier.align(Alignment.TopEnd).padding(top = if (large || low) 14.dp else 30.dp).offset(x = (-16).dp))
                Column(Modifier.fillMaxWidth().padding(bottom = 26.dp)) {
                    Row(Modifier.heightIn(min = 56.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        GlyphButton(R.drawable.gcai_glyph_back, "Back", "guide-back", tint = p.onField, size = 24) { guideBack() }
                        Text("Step ${steps.indexOf(guide) + 1} of ${steps.size}", fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = p.onFieldSoft, modifier = Modifier.testTag("guide-step"))
                    }
                    Text(title, style = titleLine(32), color = p.onField, modifier = Modifier.padding(start = 24.dp, top = if (large) 24.dp else if (low) 26.dp else 58.dp, end = if (large) 24.dp else 160.dp).semantics { heading() }.testTag("guide-title"))
                }
            }
            Column((if (together) Modifier else Modifier.weight(1f).verticalScroll(moves)).fillMaxWidth().wrapContentWidth().widthIn(max = 640.dp).then(pageSides).padding(bottom = 16.dp), content = body)
            // A line above the button says that there is more to see.
            if (!together && moves.canScrollForward) HorizontalDivider(color = p.line)
            Column(Modifier.fillMaxWidth().wrapContentWidth().widthIn(max = 560.dp).then(pageSides).navigationBarsPadding().imePadding().padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 14.dp), content = foot)
        }
    }
}

@Composable
private fun Small(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 16.sp, lineHeight = 23.sp, color = palette.soft, modifier = modifier.padding(horizontal = 24.dp))

@Composable
private fun ConnectedChatActivity.Who(one: GuideWants, icon: Int, title: String, detail: String) {
    val p = palette
    val on = guideWants == one
    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { guideWants = one }.semantics { selected = on }.testTag("guide-" + one.name.lowercase()).padding(horizontal = 24.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, if (on) p.action else p.soft, size = 30)
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, color = p.text)
            Text(detail, fontSize = 16.sp, lineHeight = 23.sp, color = p.soft, modifier = Modifier.padding(top = 3.dp))
        }
        Dot(on)
    }
    HorizontalDivider(color = p.line)
}

@Composable
private fun Dot(on: Boolean) {
    val p = palette
    Canvas(Modifier.size(24.dp)) { val line = (if (on) 7.dp else 2.dp).toPx(); drawCircle(if (on) p.action else p.soft, (size.minDimension - line) / 2, style = Stroke(line)) }
}

@Composable
private fun Turn(title: String, detail: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).testTag(tag).padding(horizontal = 24.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 18.dp)) {
            Text(title, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, color = p.text)
            Text(detail, fontSize = 16.sp, lineHeight = 23.sp, color = p.soft, modifier = Modifier.padding(top = 3.dp))
        }
        Switch(checked = on, onCheckedChange = null)
    }
    HorizontalDivider(color = p.line)
}

@Composable
private fun First(icon: Int, text: String, words: String, start: (String) -> Unit) {
    val p = palette
    HorizontalDivider(color = p.watermark)
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { start(words) }.testTag("guide-first").heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, p.onFieldSoft, size = 24)
        Text(text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium, color = p.onField, modifier = Modifier.weight(1f).padding(horizontal = 16.dp))
        Glyph(R.drawable.gcai_glyph_forward, p.onFieldSoft, size = 20)
    }
}

/** What came of trying to connect. The first line is the short one. */
private class Said(val good: Boolean, val title: String, val detail: String)

private fun said(check: GoreeAiCheck?, server: Boolean): Said? = when (check) {
    is GoreeAiCheck.Works -> null
    null -> Said(false, "Check the address", "It has to start with https:// and point to your server.")
    GoreeAiCheck.Refused -> if (server) Said(false, "Your server refused this token", "Copy the whole access token again, or make a new one on the server.")
        else Said(false, "OpenRouter refused this key", "Copy the whole key again. It starts with sk-or-.")
    GoreeAiCheck.ManagesAccount -> Said(false, "That key manages your account", "Make an ordinary key for this app, so that it can only ask questions.")
    GoreeAiCheck.NoConnection -> if (server) Said(false, "Your server did not answer", "Check that it is on, and that this phone is on the same network. What you typed is kept.")
        else Said(false, "OpenRouter did not answer", "Check your internet connection. What you typed is kept.")
    GoreeAiCheck.NotTrusted -> Said(false, "This phone does not trust that server", "Its certificate is not one that Android knows, so nothing was sent.")
    GoreeAiCheck.NotGoreeCloudAi -> Said(false, "That is not a GoreeCloud AI server", "Something else answered at this address. Check it once more.")
    GoreeAiCheck.TryLater -> Said(false, if (server) "Your server is busy" else "OpenRouter is busy", "Try again in a moment. What you typed is kept.")
}

@Composable
private fun ConnectedChatActivity.Connect(server: Boolean) {
    val ai = ai ?: return
    val p = palette
    val provider = if (server) GoreeAiProvider.GoreeCloudAi else GoreeAiProvider.OpenRouter
    val scope = rememberCoroutineScope()
    val saved = provider in ai.state.saved
    val address = remember { TextFieldState(ai.state.serverAddress.orEmpty()) }
    // Only in memory, never in a saved state.
    val secret = remember { TextFieldState() }
    DisposableEffect(Unit) { onDispose { secret.setTextAndPlaceCursorAtEnd("") } }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Said?>(null) }
    var help by remember { mutableStateOf(false) }
    val typed = secret.text.isNotEmpty() || server && address.text.trim().toString() != ai.state.serverAddress.orEmpty()
    val done = saved && !typed
    LaunchedEffect(address.text.toString(), secret.text.length) { if (result?.good == false) result = null }
    val after = { guideTo(if (server && guideWants == GuideWants.BOTH) GuideStep.ROUTER else GuideStep.AWAY) }
    fun connect() {
        busy = true; result = null
        scope.launch {
            val place = address.text.trim().toString(); val key = secret.text.trim().toString()
            val check = if (server) ai.checkServer(place, key) else ai.checkOpenRouter(key)
            var now = said(check, server)
            if (now == null) {
                val kept = if (server) ai.saveServer(place, key) else ai.saveOpenRouter(key)
                now = if (!kept) Said(false, "This phone could not save it", "Try again. Nothing was sent.") else {
                    secret.setTextAndPlaceCursorAtEnd("")
                    if (server) ai.state.serverAddress?.let { address.setTextAndPlaceCursorAtEnd(it) }
                    good(ai, server)
                }
            }
            result = now; busy = false
        }
    }
    LaunchedEffect(Unit) { if (saved) result = good(ai, server) }
    Step(if (server) "Connect your\nserver" else "Connect\nOpenRouter", if (result?.good == false) 7f else if (done) 1.5f else 3.5f, body = {
        if (server) Field("Address", result?.good == false, { address.setTextAndPlaceCursorAtEnd(it) }) {
            BasicTextField(address, Modifier.fillMaxWidth().testTag("guide-address"), enabled = !busy, textStyle = fieldWords(p), cursorBrush = SolidColor(p.action), lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri), decorator = { inner -> Hint(address.text.isEmpty(), "https://", inner) })
        }
        Field(if (server) "Access token" else "OpenRouter key", false, { secret.setTextAndPlaceCursorAtEnd(it) }) {
            BasicSecureTextField(secret, Modifier.fillMaxWidth().testTag("guide-secret"), enabled = !busy, textStyle = fieldWords(p), cursorBrush = SolidColor(p.action),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password), decorator = { inner -> Hint(secret.text.isEmpty(), if (saved) "Saved" else "", inner) })
        }
        result?.let { one ->
            Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }.testTag(if (one.good) "guide-connected" else "guide-problem")) {
                Glyph(if (one.good) R.drawable.gcai_glyph_done else R.drawable.gcai_glyph_warning, if (one.good) p.action else p.danger, size = 26)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(one.title, fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                    Text(one.detail, fontSize = 16.sp, lineHeight = 24.sp, color = p.soft)
                }
            }
        }
        if (!done) {
            TextButton({ help = !help }, Modifier.padding(start = 12.dp, top = 12.dp).heightIn(min = 48.dp).testTag("guide-where")) { Text(if (server) "Where do I find these?" else "Where do I get a key?", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            if (help) Small(if (server) "Whoever runs your server makes an access token for this phone, on the computer where the server runs. The address is the one it is reached at, and it starts with https://."
                else "Sign in at openrouter.ai and open Keys. Make a key for this app only. You can give it a limit of its own there.")
        }
        if (!server && done) Column(Modifier.padding(top = 18.dp)) {
            Choice("At most this much a day", listOf(25 to "25¢", 50 to "50¢", 100 to "$1", 300 to "$3", 0 to "None"), dayLimit, true, "guide-limit") { chooseDayLimit(it) }
            Small("After that, it asks free models first. Free messages do not count.")
        }
    }) {
        if (done) GuideButton("Continue", "guide-next") { after() }
        else {
            GuideButton(if (busy) "Connecting" else if (result?.good == false) "Try again" else "Connect", "guide-connect", enabled = !busy && secret.text.isNotBlank() && (!server || address.text.isNotBlank())) { connect() }
            Later("Connect it later", p.action, "guide-skip") { after() }
        }
    }
}

private suspend fun ConnectedChatActivity.good(ai: GoreeAi, server: Boolean): Said {
    if (!server) return Said(true, "The key works", "It is encrypted on this phone. The app picks a fitting model for each message.")
    val models = if (ai.state.chosen == GoreeAiProvider.GoreeCloudAi || mixed()) OwnAi.models(ai).orEmpty() else emptyList()
    val name = models.firstOrNull()?.let { ServerModels.said(it.id) }
    return Said(true, "Connected", when (models.size) {
        0 -> "Your server is saved on this phone."
        1 -> "Its model is $name."
        else -> "It has ${models.size} models. $name answers first, and you can change that any time."
    })
}

private fun fieldWords(p: ChatPalette) = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium, color = p.text)

@Composable
private fun Hint(empty: Boolean, text: String, field: @Composable () -> Unit) = Box { if (empty) Text(text, style = fieldWords(palette), color = palette.soft); field() }

/** A line to write on, with Paste beside it, because nobody types a key by hand. */
@Composable
private fun Field(label: String, wrong: Boolean, paste: (String) -> Unit, field: @Composable () -> Unit) {
    val p = palette
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 24.dp).padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(label, fontSize = 15.sp, lineHeight = 20.sp, color = p.soft)
                Box(Modifier.semantics { contentDescription = label }) { field() }
            }
            TextButton({ pasted(context)?.let(paste) }, Modifier.heightIn(min = 48.dp).testTag("guide-paste").semantics { contentDescription = "Paste, $label" }) { Text("Paste", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        }
        HorizontalDivider(thickness = 2.dp, color = if (wrong) p.danger else p.glass.track)
    }
}

private fun pasted(context: Context): String? = context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)
    ?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.take(4_096)
