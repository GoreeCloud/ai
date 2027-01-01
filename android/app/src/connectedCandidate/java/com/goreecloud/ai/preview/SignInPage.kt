package com.goreecloud.ai.preview

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.min

/** One line, never lifted: a question, a page, a picture. It ends as the spark inside the mark. In the measure of the drawing, 390 wide. */
private const val WORK = "M -20 404 H 62 C 58 392 56 382 52 374 a26 26 0 0 1 -24 -26 V 312 a26 26 0 0 1 26 -26 h 64 a26 26 0 0 1 26 26 v 36 a26 26 0 0 1 -26 26 h -28 c -10 0 -18 14 -28 30 " +
    "H 160 C 176 404 178 396 178 382 V 306 a13 13 0 0 1 13 -13 h 36 l 27 27 v 71 a13 13 0 0 1 -13 13 h -34 c -22 0 -22 -25 0 -25 h 20 c 16 0 16 -24 0 -24 h -20 c -20 0 -18 -25 4 -25 " +
    "C 256 330 276 334 276 308 V 258 a15 15 0 0 1 15 -15 h 44 a15 15 0 0 1 15 15 v 46 a15 15 0 0 1 -15 15 h -53 l 21 -36 l 14 19 l 12 -14 l 21 24"
private const val HOME = " C 366 330 384 306 380 272 C 375 232 344 216 306 206 C 262 194 224 176 195 150"
/** Where the line ends while the server does not answer. */
private const val SHORT = " C 366 330 384 306 381 280"
private const val TURN = "M 350 312"
private val White = Color.White

private class Line {
    private fun path(d: String): Path = PathParser().parsePathString(d).toPath()
    private fun measure(of: Path) = PathMeasure().apply { setPath(of, false) }
    private val work = measure(path(WORK))
    private val home = measure(path(TURN + HOME))
    private val whole = measure(path(WORK + HOME))
    /** The page can be wider than the drawing. The line still comes in from its edge. */
    val edge = path("M -2000 404 H -20")
    /** Slimmer than the one in the small signs of the app, as in the drawing. */
    val spark = path("M54 43 C55 50.5 57.5 53 65 54 C57.5 55 55 57.5 54 65 C53 57.5 50.5 55 43 54 C50.5 53 53 50.5 54 43Z")
    /** The part of the way home that is still there without an answer. */
    val short = measure(path(TURN + SHORT)).length / home.length
    private fun part(of: PathMeasure, from: Float, to: Float) = Path().also { if (to > from) of.getSegment(from * of.length, to * of.length, it, true) }
    fun work(to: Float) = part(work, 0f, to)
    fun home(from: Float, to: Float) = part(home, from, to)
    fun light(at: Float) = part(whole, (at - .06f).coerceAtLeast(0f), at.coerceAtMost(1f))
}

private val Draws = CubicBezierEasing(.5f, .1f, .4f, 1f)
private val Lands = CubicBezierEasing(.3f, 0f, .3f, 1f)
private val Pops = CubicBezierEasing(.2f, 1.6f, .4f, 1f)
private const val DONE = 3.6f
private fun Easing.at(time: Float, from: Float, lasts: Float) = transform(((time - from) / lasts).coerceIn(0f, 1f))

/** Draws itself once when the page opens. While somebody waits, a light runs along the line. Without an answer the line is cut and the spark goes out. */
@Composable
private fun Drawing(lit: Boolean, waits: Boolean, wide: Boolean, modifier: Modifier) {
    val p = palette
    val moves = LocalContext.current.let { remember { motionAllowed(it) } }
    val line = remember { Line() }
    val time = remember { Animatable(if (moves) 0f else DONE) }
    LaunchedEffect(Unit) { time.animateTo(DONE, tween(((DONE - time.value) * 1_000).toInt(), easing = LinearEasing)) }
    val on by animateFloatAsState(if (lit) 1f else 0f, if (moves) tween(500) else snap(), label = "spark")
    val light = if (moves && waits) rememberInfiniteTransition("light").animateFloat(0f, 1.06f, infiniteRepeatable(tween(2_600, easing = LinearEasing)), "along") else null
    val rings = if (p.dark) listOf(Color(0xFF0F5740), Color(0xFF14644A)) else listOf(Color(0xFF126548), Color(0xFF17704F))
    Canvas(modifier.background(p.field).clipToBounds().clearAndSetSemantics { }) {
        // On a phone the drawing is as wide as the page. On a wide screen it has air around it, as in its own drawing.
        val (width, height, down) = if (wide) Triple(421f, 526f, 72f) else Triple(390f, 466f, 40f)
        val by = min(size.width / width, size.height / height)
        withTransform({ translate((size.width - width * by) / 2, (size.height - height * by) / 2 + down * by); scale(by, by, Offset.Zero) }) {
            draw(line, time.value, on, light?.value?.takeIf { time.value >= DONE }, p.field, rings, if (wide) floatArrayOf(196f, 142f) else floatArrayOf(150f, 108f))
        }
    }
}

private fun DrawScope.draw(line: Line, time: Float, on: Float, light: Float?, field: Color, rings: List<Color>, sizes: FloatArray) {
    val middle = Offset(195f, 150f)
    val pulse = ((time - 2.7f) / .9f).coerceIn(0f, 1f).let { if (time < 2.7f) 1f else if (it < .4f) .94f + .11f * (it / .4f) else 1.05f - .05f * ((it - .4f) / .6f) }
    rings.forEachIndexed { i, color -> val r = sizes[i] * pulse; rotate(45f, middle) { drawRoundRect(color, Offset(middle.x - r, middle.y - r), Size(2 * r, 2 * r), CornerRadius(r * .6f)) } }
    withTransform({ translate(middle.x, middle.y); scale(2.3f, 2.3f, Offset.Zero); translate(-54f, -54f) }) {
        val strand = Stroke(6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(markOne, White, style = strand); drawPath(markTwo, White, style = strand)
    }
    val pen = Stroke(5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val home = Lands.at(time, 2.05f, .8f) * (line.short + (1f - line.short) * on)
    // The mark opens a little where the line comes in.
    drawPath(line.home(.69f, min(home, .88f)), rings.last(), style = Stroke(17f, cap = StrokeCap.Butt, join = StrokeJoin.Round))
    val work = Draws.at(time, .25f, 1.9f)
    if (work > 0f) {
        drawPath(line.edge, White, style = pen)
        drawPath(line.work(work), White, style = pen)
    }
    if (home > 0f) drawPath(line.home(0f, home), Brush.linearGradient(listOf(White, Lime), Offset(370f, 280f), Offset(215f, 165f)), style = pen)
    if (light != null) drawPath(line.light(light), Lime, style = pen)
    val pop = Pops.at(time, 2.7f, .7f)
    withTransform({ translate(middle.x, middle.y); scale(2.875f * pop, 2.875f * pop, Offset.Zero); translate(-54f, -54f) }) { drawPath(line.spark, lerp(field, Lime, on)) }
}

@Composable
private fun AppIcon(size: Dp, corner: Dp) = Box(Modifier.size(size).clip(RoundedCornerShape(corner)).background(Color(0xFF172033)).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
    // The icon file has the room around it that a launcher cuts away.
    Image(painterResource(R.drawable.ic_ai_mark), null, Modifier.requiredSize(size * 1.5f))
}

/** What the page says at this moment. */
private class Says(val title: String, val text: String, val button: String, val icon: Int)

private fun said(locked: Boolean): Says = when (SigningIn.now) {
    SigningIn.Now.TROUBLE -> when (SigningIn.extra) {
        SigningIn.Extra.NO_BROWSER -> Says("This phone has no browser", "You sign in in a browser. Install one or turn one on, then try again.", "Try again", R.drawable.gcai_glyph_retry)
        SigningIn.Extra.OTHER_PERSON -> Says("That is somebody else", "This account belongs to ${SigningIn.name.ifEmpty { "another person" }}. Only the same person can open it again.", "Sign in again", R.drawable.gcai_glyph_fingerprint)
        SigningIn.Extra.ALREADY_HERE -> Says("You are already here", "This person’s account is on this phone as ${SigningIn.name}. You find it in your list of accounts.", "Sign in as somebody else", R.drawable.gcai_glyph_fingerprint)
        SigningIn.Extra.NOT_KEPT -> Says("This phone could not save it", "You were signed out again, so nothing is left open. Check that there is free space, then try again.", "Try again", R.drawable.gcai_glyph_retry)
        null -> when (SigningIn.why) {
            SignIn.Why.NONE -> Says("This server keeps no accounts", "Check the address. If it is right, ask the person who runs the server to turn accounts on.", "Try again", R.drawable.gcai_glyph_retry)
            SignIn.Why.NOT_ALLOWED -> Says("You have no access yet", "You may not use GoreeCloud AI on this server yet. Ask the person who runs it.", "Try again", R.drawable.gcai_glyph_retry)
            SignIn.Why.AGAIN -> Says("The sign-in ran out", "It has to be finished within 15 minutes. Nothing on this phone was changed.", "Sign in again", R.drawable.gcai_glyph_fingerprint)
            SignIn.Why.STOPPED -> Says("You did not sign in", "Nothing on this phone was changed.", "Sign in again", R.drawable.gcai_glyph_fingerprint)
            SignIn.Why.WRONG -> Says("This sign-in is not safe", "The answer did not fit, so the app stopped. Check the address. Nothing on this phone was changed.", "Try again", R.drawable.gcai_glyph_retry)
            else -> Says("No answer from your server", "Check that it is on and that this phone is in your private network. Nothing on this phone was changed.", "Try again", R.drawable.gcai_glyph_retry)
        }
    }
    SigningIn.Now.BROWSER -> Says("Finish it in your browser", "This page goes on by itself as soon as you are signed in at ${SigningIn.host}.", "Open the browser again", R.drawable.gcai_glyph_outside)
    SigningIn.Now.TAKING -> Says("Signing you in", "This takes a moment.", "", 0)
    else -> if (locked) Says("You are signed out", "Your work is safe on your server. The copy on this phone is locked until you sign in again.", "Sign in again", R.drawable.gcai_glyph_fingerprint)
        else Says("Your work, on every device", "Chats, projects and files are kept on your own server.", "Sign in", R.drawable.gcai_glyph_fingerprint)
}

/** The app's own page before the browser asks for the password. [locked] when the account on this phone waits for its person. */
@Composable
internal fun ConnectedChatActivity.SignInPage(locked: Boolean) {
    val p = palette
    val place = remember(account, locked) { if (locked) SignInStore(applicationContext) else null }
    var typed by remember { mutableStateOf(place?.who()?.server ?: SignInStore.address(ai?.state?.serverAddress.orEmpty()).orEmpty()) }
    var edits by remember { mutableStateOf(typed.isEmpty()) }
    var bad by remember { mutableStateOf(false) }
    val flow = SigningIn.now
    val works = flow == SigningIn.Now.ASKING || flow == SigningIn.Now.TAKING
    val here = flow != SigningIn.Now.BROWSER && flow != SigningIn.Now.TAKING
    fun go() {
        val server = SignInStore.address(typed)
        if (server == null) { bad = true; edits = true; return }
        typed = server; edits = false; bad = false
        SigningIn.begin(this, server, if (locked || movesHome) AccountSpace.of(this, account) else null, ::browse)
    }
    fun leave() { SigningIn.cancel(); if (locked) moveTaskToBack(true) else if (movesHome) { movesHome = false; accountStep = null } else accountStep = AccountStep.WHERE }
    BackHandler { if (flow != SigningIn.Now.READY) SigningIn.cancel() else leave() }
    val says = said(locked)
    BoxWithConstraints(Modifier.fillMaxSize().background(p.canvas).testTag(if (locked) "sign-in-locked" else "sign-in")) {
        val wide = maxWidth >= 600.dp
        val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
        // As tall as drawn where there is room. On a small phone or with large text it leaves the button in sight.
        val below = with(LocalDensity.current) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val tall = minOf(maxWidth * (466f / 390f), (maxHeight - below - 356.dp * text).coerceAtLeast(200.dp))
        val drawing: @Composable (Modifier) -> Unit = { Drawing(flow != SigningIn.Now.TROUBLE || SigningIn.extra != null || SigningIn.why == SignIn.Why.STOPPED, works || flow == SigningIn.Now.BROWSER, wide, it) }
        val body: @Composable ColumnScope.() -> Unit = {
            Text(says.title, fontSize = 29.sp, lineHeight = 35.sp, letterSpacing = (-.5).sp, fontWeight = FontWeight.Bold, color = p.text, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite }.testTag("sign-in-title"))
            Small(says.text, Modifier.padding(top = 8.dp))
            if (here) {
                Spacer(Modifier.height(16.dp))
                HorizontalDivider(color = p.line)
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(R.drawable.gcai_glyph_server, p.action, size = 26)
                    val look = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                    if (edits) BasicTextField(if (typed.startsWith("https://")) SignInStore.shown(typed) else typed, { if (it.length <= 300) { typed = it.trim(); bad = false } }, singleLine = true, textStyle = look, cursorBrush = SolidColor(p.action), enabled = !works,
                        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }),
                        modifier = Modifier.weight(1f).padding(start = 14.dp).semantics { contentDescription = "Address of your server" }.testTag("sign-in-address"),
                        decorationBox = { field -> Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { if (typed.isEmpty()) Text("Address of your server", style = look.copy(fontWeight = FontWeight.Medium, color = p.soft)); field() } })
                    else {
                        Text(SignInStore.shown(typed), style = look, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 14.dp).testTag("sign-in-server"))
                        TextButton({ SigningIn.cancel(); edits = true }, Modifier.heightIn(min = 48.dp).testTag("sign-in-change"), !works, contentPadding = PaddingValues(start = 12.dp)) { Text("Change", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (works) p.soft else p.action) }
                    }
                }
                HorizontalDivider(color = if (bad) p.danger else p.line)
                if (bad) Text("That is not the address of a server. It looks like ai.example.home.", fontSize = 15.sp, lineHeight = 21.sp, color = p.danger, modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("sign-in-bad"))
                Spacer(Modifier.height(18.dp))
            } else Spacer(Modifier.height(26.dp))
            if (flow != SigningIn.Now.TAKING) Main(if (flow == SigningIn.Now.ASKING) "Asking your server" else says.button, if (flow == SigningIn.Now.ASKING) null else says.icon, !works) { if (flow == SigningIn.Now.BROWSER) SigningIn.openAgain(::browse) else go() }
            when {
                !here || flow == SigningIn.Now.ASKING -> Below("Cancel", "sign-in-cancel") { SigningIn.cancel() }
                // The first account is the app itself. It can be signed in to again, or another one can be opened.
                locked && account == AccountSpace.FIRST -> { }
                locked -> Below("Remove it from this phone", "sign-in-remove") { removingLocked = true }
                flow == SigningIn.Now.TROUBLE -> Below("Use the app without it for now", "sign-in-without") { SigningIn.cancel(); movesHome = false; accountStep = null }
                else -> Small("Your browser opens for it. This app never sees your password. Accounts are made by the person who runs the server.", Modifier.padding(top = 12.dp))
            }
            Spacer(Modifier.height(20.dp))
        }
        if (wide) Row(Modifier.fillMaxSize()) {
            drawing(Modifier.weight(1f).fillMaxHeight())
            Box(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).systemBarsPadding().imePadding().heightIn(min = this@BoxWithConstraints.maxHeight - 48.dp), contentAlignment = Alignment.Center) {
                Column(Modifier.widthIn(max = 468.dp).padding(horizontal = 24.dp, vertical = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { AppIcon(56.dp, 16.dp); Spacer(Modifier.weight(1f)); if (locked) AccountButton() }
                    Text("GoreeCloud AI", fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(top = 14.dp, bottom = 26.dp))
                    body()
                }
            }
        } else Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(tall)) {
                drawing(Modifier.matchParentSize())
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 24.dp, end = 16.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(38.dp, 11.dp)
                    Text("GoreeCloud AI", fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, color = White, modifier = Modifier.weight(1f).padding(start = 12.dp))
                    // The way to the other accounts on this phone.
                    if (locked) AccountButton()
                }
            }
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 24.dp).navigationBarsPadding(), content = body)
        }
    }
    if (locked) { AccountsSheet(); RemoveLocked() }
}

@Composable
private fun Small(text: String, modifier: Modifier) = Text(text, fontSize = 15.sp, lineHeight = 22.sp, color = palette.soft, modifier = modifier)

@Composable
private fun Main(text: String, icon: Int?, enabled: Boolean, onClick: () -> Unit) {
    val p = palette
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 58.dp).testTag("sign-in-go"), enabled, shape = CircleShape,
        colors = ButtonDefaults.buttonColors(p.action, p.onAction, p.action.copy(alpha = .55f), p.onAction)) {
        if (icon != null) { Glyph(icon, p.onAction, size = 22); Spacer(Modifier.width(10.dp)) }
        Text(text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Below(text: String, tag: String, onClick: () -> Unit) =
    TextButton(onClick, Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(min = 48.dp).testTag(tag)) { Text(text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = palette.action) }

@Composable
private fun ConnectedChatActivity.RemoveLocked() {
    if (!removingLocked) return
    val now = Accounts.list(this).find(account)
    Sheet("sign-in-remove-sheet", { removingLocked = false }) {
        SheetTitle("Remove ${now.name} from this phone?")
        Text("The copy on this phone is deleted. What is on your server stays there, and you can sign in again at any time. Something that was not saved there yet is lost.",
            fontSize = 17.sp, lineHeight = 25.sp, color = palette.soft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 18.dp))
        Column(Modifier.padding(horizontal = 24.dp)) {
            GuideButton("Keep it", "sign-in-keep") { removingLocked = false }
            TextButton({ removingLocked = false; SigningIn.cancel(); removeAccount() }, Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp).testTag("sign-in-remove-now")) { Text("Remove it", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = palette.danger) }
        }
    }
}
