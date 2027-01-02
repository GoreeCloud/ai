package com.goreecloud.ai.preview

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import com.goreecloud.ui.material3.GoreeAiProvider

/** The rounded diamond of the app icon, behind a control or a picture. */
internal fun Modifier.diamond(color: Color, inset: Float = 0.13f) = drawBehind {
    val side = size.minDimension
    val at = Offset((size.width - side) / 2 + side * inset, (size.height - side) / 2 + side * inset)
    rotate(45f) { drawRoundRect(color, at, Size(side * (1 - inset * 2), side * (1 - inset * 2)), CornerRadius(side * 0.23f)) }
}

/** A page with the message box resting on its lower edge. The page scrolls beneath the glass. */
@Composable
internal fun Docked(dock: @Composable (Backdrop) -> Unit, top: (@Composable (Backdrop) -> Unit)? = null, content: @Composable (PaddingValues) -> Unit) {
    val backdrop = rememberBackdrop()
    val density = LocalDensity.current
    var below by remember { mutableStateOf(150.dp) }
    var above by remember { mutableStateOf(if (top == null) 0.dp else 100.dp) }
    Box(Modifier.fillMaxSize().imePadding()) {
        Box(Modifier.fillMaxSize().behindGlass(backdrop).background(palette.canvas)) { content(PaddingValues(top = above, bottom = below)) }
        if (top != null) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().onSizeChanged { above = with(density) { it.height.toDp() } }) { top(backdrop) }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onSizeChanged { below = with(density) { it.height.toDp() } }) { dock(backdrop) }
    }
}

private enum class Tray { CLOSED, ADD, PROMPTS }

/**
 * The one message box, on Home, in projects and in a chat. [target] is the project a new chat would join,
 * or null when it continues the open chat.
 */
@Composable
internal fun ConnectedChatActivity.Composer(hint: String, target: Long?, backdrop: Backdrop, rest: () -> Unit) {
    val p = palette
    val soft = p.glass.soft
    val running = shown.phase == LocalTurnController.Phase.RUNNING
    val inChat = target == null
    val adding = inChat && running && canAdd()
    val offer = !running && remember(draft.text, attached, wantImage, wantInteractive, routerMode, automatic, dayLimit) { offersPicture() }
    val configured = automatic || (model.isNotBlank() && provider.isNotBlank())
    val ready = hasAi() && foreground && !diskBusy && !catalogLoading && !running && configured && (prompt.isNotBlank() || attached.isNotEmpty()) && !(inChat && historyFull)
    val room = if (inChat) chatRoom() else null
    if (inChat) LaunchedEffect(chatProject, history) { weighProject() }
    var tray by remember { mutableStateOf(Tray.CLOSED) }
    val moves = remember { motionAllowed(applicationContext) }
    BackHandler(tray != Tray.CLOSED) { tray = if (tray == Tray.PROMPTS) Tray.ADD else Tray.CLOSED }
    Column(Modifier.fillMaxWidth().frosted(backdrop, RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp), p.glass.dock, p.glass.dock.copy(alpha = 1f), p.glass.rim)
        .then(pageSides).navigationBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().widthIn(max = 720.dp).padding(top = 14.dp, bottom = 8.dp)) {
            StatusLines(Modifier.padding(horizontal = 24.dp))
            StillNote(inChat, Modifier.padding(horizontal = 24.dp))
            if (inChat) MemoryNotice(Modifier.padding(horizontal = 24.dp))
            if (inChat) RoomNotice(room, Modifier.padding(horizontal = 24.dp))
            AnimatedVisibility(tray != Tray.CLOSED, enter = if (moves) expandVertically(tween(190)) else EnterTransition.None,
                exit = if (moves) shrinkVertically(tween(150)) else ExitTransition.None) {
                Column(Modifier.heightIn(max = if (makesPicture() && tray == Tray.ADD) 500.dp else 380.dp).verticalScroll(rememberScrollState()).testTag("composer-tray")) {
                    if (tray == Tray.PROMPTS) PromptTray { tray = Tray.CLOSED } else AddTray({ tray = Tray.CLOSED }) { tray = Tray.PROMPTS }
                    HorizontalDivider(Modifier.padding(horizontal = 12.dp).padding(top = 14.dp, bottom = 6.dp), color = soft.copy(alpha = 0.18f))
                }
            }
            if (attached.isNotEmpty()) LazyRow(Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("attached"), contentPadding = PaddingValues(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Bottom) {
                // The pages of a PDF stand together behind the first one.
                items(attached.filter { one -> pdfs.none { one.id in it.ids.drop(1) } }, key = { it.id }) { one -> Attached(one, !running && !diskBusy, page = pdfs.any { !it.words && one.id in it.ids }) } }
            pdfs.forEach { pdf -> PdfLine(pdf, !running && !diskBusy) }
            if (inChat && !automatic && history.exchanges().isNotEmpty() && !historyFull) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = includeHistory, enabled = !running, onCheckedChange = { includeHistory = it }, modifier = Modifier.testTag("connected-include-history"))
                Text("Include ${history.recentFor(prompt).exchanges().size} earlier messages and replies", style = MaterialTheme.typography.bodyMedium, color = p.text)
            }
            if (ear.open && talking == null) { SpeakingBox(target); return@Column }
            val writing = TextStyle(fontSize = 18.sp, lineHeight = 26.sp, color = p.text)
            BasicTextField(draft, { if (it.text.length <= OpenRouterRequest.MAX_PROMPT_BYTES) { draft = it; if (it.text.isBlank()) wordsInstead = false } }, enabled = !diskBusy, maxLines = 6,
                textStyle = writing, cursorBrush = SolidColor(p.action),
                modifier = Modifier.fillMaxWidth().focusRequester(composerFocus).onFocusChanged { if (it.isFocused) tray = Tray.CLOSED }.testTag("connected-prompt"),
                decorationBox = { field ->
                    Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                        if (draft.text.isEmpty()) Text(hint, style = writing, color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                // While an answer is being written, the box takes more for the same answer, and Stop moves to the left.
                if (adding) { Choice(R.drawable.gcai_glyph_stop, "Stop", "Stop writing", "connected-stop", p.text, true) { stopTurn() }; Spacer(Modifier.weight(1f)) }
                else GlyphButton(if (tray == Tray.CLOSED) R.drawable.gcai_glyph_plus else R.drawable.gcai_glyph_close, if (tray == Tray.CLOSED) "Add" else "Close", "connected-add", Modifier.tipped(this@Composer, Tip.ADD),
                    enabled = !running && !diskBusy, tint = p.text, size = 26) { rest(); tray = if (tray == Tray.CLOSED) Tray.ADD else Tray.CLOSED }
                if (adding) Unit
                else if (routerMode == RouterMode.IMAGE && canDraw()) Unit
                else if (wantImage && canDraw()) Choice(R.drawable.gcai_glyph_paint, "Picture", "Answer in words instead", "composer-picture", p.action, !running) { wantImage = false }
                else if (offer && !wordsInstead) Choice(R.drawable.gcai_glyph_paint, "Picture", "Answer in words instead", "composer-picture-picked", p.action, !running) { wordsInstead = true }
                else if (canDraw() && !running && !wantInteractive && remember(draft.text) { ImageRequest.wanted(draft.text) })
                    Choice(R.drawable.gcai_glyph_paint, "Make a picture", "Answer with a picture", "composer-picture-offer", p.action, true) { if (offer) wordsInstead = false else wantImage = true }
                if (wantInteractive && canInteract()) Choice(R.drawable.gcai_glyph_interactive, "Interactive", "Answer in the usual way", "composer-interactive", p.action, !running) { wantInteractive = false }
                if (!adding) Box(Modifier.weight(1f)) {
                    Box(Modifier.tipped(this@Composer, Tip.WHO)) {
                    if (!running && !(wantImage && canDraw()) && !(offer && !wordsInstead)) Choice(if (own()) R.drawable.gcai_glyph_server else if (automatic) routerMode.icon else R.drawable.gcai_glyph_router, if (!hasAi()) "AI is off" else if (own()) "Home" else if (automatic) routerMode.short else model.substringAfter('/').ifBlank { "Choose" }, if (GoreeAiProvider.GoreeCloudAi in ai?.state?.saved.orEmpty()) "Choose who answers" else "Change Router Mode", "connected-model-choice", soft, true) {
                        rest(); if (hasAi() || ai?.state?.saved.orEmpty().isNotEmpty()) choosingMode = true else openPage(ConnectedChatActivity.Page.AI) }
                    }
                }
                // A choice for this one message needs the space more.
                if (room != null && (adding || !wantInteractive && !offer && !(canDraw() && remember(draft.text) { ImageRequest.wanted(draft.text) }))) Box(Modifier.tipped(this@Composer, Tip.ROOM)) { RoomRing(room, rest) }
                if (adding) SendDiamond(R.drawable.gcai_glyph_send, "Add to this answer", "connected-add-now", prompt.isNotBlank() && !diskBusy) { rest(); addNow() }
                else if (running && inChat) SendDiamond(R.drawable.gcai_glyph_stop, "Stop", "connected-stop", true) { stopTurn() }
                else {
                    if (!running && !(inChat && historyFull)) GlyphButton(R.drawable.gcai_glyph_mic, "Speak", "connected-speak", enabled = hasAi() && foreground && !diskBusy, tint = p.text, size = 25) { rest(); tray = Tray.CLOSED; speak() }
                    val talks = automatic && !running && prompt.isBlank() && attached.isEmpty() && (own() || routerMode != RouterMode.IMAGE) && !wantImage && !wantInteractive && !(inChat && historyFull)
                    if (talks) SendDiamond(R.drawable.gcai_glyph_wave, "Talk", "connected-talk", hasAi() && foreground && !diskBusy && !catalogLoading) { rest(); tray = Tray.CLOSED; startTalk(target) }
                    else SendDiamond(R.drawable.gcai_glyph_send, if (ready && gone() == Gone.NET) "Send when connected" else if (automatic) "Send" else "Review before sending", "connected-send", ready && gone() != Gone.NET) {
                    rest(); tray = Tray.CLOSED; if (target == null) submit() else startIn(target) }
                }
            }
            if (inChat) Text(if (privateChat) if (own()) "Not saved on this phone. Your server still reads it." else "Not saved on this phone. OpenRouter and the model still read it." else if (own()) "Goes only to your server. Replies can be wrong." else "Replies can be wrong. Keep private details out.",
                style = MaterialTheme.typography.labelMedium, color = soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 6.dp))
        }
    }
}

@Composable
private fun Choice(icon: Int, label: String, does: String, tag: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClickLabel = does, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, color, size = 22)
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 150.dp).padding(start = 8.dp))
    }
}

@Composable
private fun SendDiamond(icon: Int, name: String, tag: String, enabled: Boolean, onClick: () -> Unit) {
    val p = palette
    val ground = if (enabled) p.action else p.glass.soft.copy(alpha = 0.16f)
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(58.dp).diamond(ground).testTag(tag)) {
        Icon(androidx.compose.ui.res.painterResource(icon), contentDescription = name, tint = if (enabled) p.onAction else p.glass.soft, modifier = Modifier.size(24.dp))
    }
}

@Composable
private fun TrayTitle(text: String) = Text(text, style = titleLine(19), color = palette.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 8.dp).semantics { heading() })

@Composable
private fun ConnectedChatActivity.AddTray(close: () -> Unit, prompts: () -> Unit) {
    TrayTitle("Add to this message")
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
        // What the person's own server cannot read comes last and cannot be tapped.
        if (!own()) TrayItem(R.drawable.gcai_glyph_image, "Gallery", "add-photos") { close(); choosePhotos() }
        if (!own()) TrayItem(R.drawable.gcai_glyph_camera, "Camera", "add-camera") { close(); takePhoto() }
        TrayItem(R.drawable.gcai_glyph_file, "Files", "add-files") { close(); chooseMessageFiles() }
        TrayItem(R.drawable.gcai_glyph_prompts, "Prompt", "add-prompt", prompts)
        if (own()) { TrayItem(R.drawable.gcai_glyph_image, "Gallery", "add-photos", null, false) {}; TrayItem(R.drawable.gcai_glyph_camera, "Camera", "add-camera", null, false) {} }
    }
    if (own()) WordsOnly()
    if (canInteract()) {
        TrayTitle("Get back")
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
            TrayItem(R.drawable.gcai_glyph_sparkle, "Automatic", "answer-automatic", on = !wantInteractive && !makesPicture()) { wordsInstead = offersPicture() || wantImage && ImageRequest.wanted(prompt); wantInteractive = false; wantImage = false; if (routerMode == RouterMode.IMAGE) chooseMode(RouterMode.PICK); close() }
            TrayItem(R.drawable.gcai_glyph_interactive, "Interactive", "answer-interactive", on = wantInteractive) { wantInteractive = true; wantImage = false; close() }
            if (canDraw()) TrayItem(R.drawable.gcai_glyph_paint, "Picture", "answer-picture", on = makesPicture()) { wantImage = true; wantInteractive = false }
            Spacer(Modifier.weight(if (canDraw()) 1f else 2f))
        }
        if (makesPicture()) PictureTray()
    }
}

/** How the picture is made. The amounts are what one picture costs, more or less. */
@Composable
private fun ConnectedChatActivity.PictureTray() {
    val p = palette
    @Composable fun <T> Line(choices: List<T>, now: T, name: (T) -> String, tag: (T) -> String, choose: (T) -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { one ->
            val on = one == now
            Text(name(one), style = MaterialTheme.typography.bodyLarge, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) p.onAction else p.text, maxLines = 1, textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f).clip(CircleShape).background(if (on) p.action else p.text.copy(alpha = 0.07f)).clickable(role = Role.RadioButton) { choose(one) }.semantics { selected = on }.testTag(tag(one)).heightIn(min = 44.dp).padding(horizontal = 6.dp, vertical = 11.dp))
        }
    }
    TrayTitle("Quality")
    Line(ImageRequest.Quality.entries, imageQuality, { it.label }, { "picture-" + it.name.lowercase() }) { chooseQuality(it) }
    Text("One picture costs " + imageQuality.price + (if (dataRule.lets(privateChat, false)) ". The provider may keep it." else ". Only providers that keep no data are asked."), style = MaterialTheme.typography.bodyMedium, color = p.glass.soft, modifier = Modifier.padding(horizontal = 24.dp).padding(top = 8.dp))
    TrayTitle("Shape")
    Line(ImageRequest.Shape.entries, imageShape, { it.label }, { "picture-" + it.name.lowercase() }) { chooseShape(it) }
}

/** Pictures made for a reply, as large as the page allows. */
@Composable
internal fun ConnectedChatActivity.Drawn(chat: String?, drawn: List<Attachment>) = drawn.forEach { one ->
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Picture(chat, one, Modifier.fillMaxWidth().aspectRatio(one.width.toFloat() / one.height).clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClickLabel = "Open picture") { viewing = chat to one }.testTag("drawn-picture"), large = true)
        TextButton(onClick = { changePicture(one) }, contentPadding = PaddingValues(horizontal = 0.dp), modifier = Modifier.testTag("drawn-change")) { Text("Change this picture") }
    }
}

/** One quiet style for every choice. Only the chosen one is filled. */
@Composable
private fun RowScope.TrayItem(icon: Int, label: String, tag: String, onClick: () -> Unit) = TrayItem(icon, label, tag, null, onClick = onClick)

@Composable
private fun RowScope.TrayItem(icon: Int, label: String, tag: String, on: Boolean?, able: Boolean = true, onClick: () -> Unit) {
    val p = palette
    Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).clickable(enabled = able, role = if (on == null) Role.Button else Role.RadioButton, onClick = onClick)
        .semantics { if (on != null) selected = on }.testTag(tag).padding(vertical = 6.dp).alpha(if (able) 1f else 0.45f), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(58.dp).diamond(if (on == true) p.action else if (p.dark) Color(0x1FFFFFFF) else Color.White), contentAlignment = Alignment.Center) {
            Glyph(icon, if (on == true) p.onAction else p.quiet, size = 26) }
        Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Says why pictures cannot be added, and offers the AI that reads them. Tapping it is the person's own choice. */
@Composable
private fun ConnectedChatActivity.WordsOnly() = Text(buildAnnotatedString {
        append("Your server reads words only. For photos, sound, video or a new picture, ")
        withLink(LinkAnnotation.Clickable("openrouter", TextLinkStyles(SpanStyle(color = palette.action, fontWeight = FontWeight.SemiBold))) {
            if (GoreeAiProvider.OpenRouter in ai?.state?.saved.orEmpty()) use(GoreeAiProvider.OpenRouter) else openPage(ConnectedChatActivity.Page.AI) }) { append("choose OpenRouter") }
    }, style = MaterialTheme.typography.bodyMedium, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).testTag("server-words-only"))

/** Puts a prompt's words into this message. Nothing is sent. */
@Composable
private fun ConnectedChatActivity.PromptTray(close: () -> Unit) {
    TrayTitle("Add a prompt")
    prompts.sortedByDescending { it.pinned }.forEach { one ->
        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { close(); addPrompt(one) }.testTag("tray-prompt").padding(horizontal = 24.dp, vertical = 8.dp)) {
            Text(one.title, style = rowTitle, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(one.words.replace('\n', ' '), style = rowDetail, color = palette.glass.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { close(); openWorkspace(drafts = true) }.heightIn(min = 52.dp).padding(horizontal = 24.dp).testTag("tray-drafts"), verticalAlignment = Alignment.CenterVertically) {
        Glyph(R.drawable.gcai_glyph_words, palette.quiet, size = 22)
        Text("Use a saved draft", style = rowTitle, color = palette.text, modifier = Modifier.padding(start = 14.dp))
    }
}

/** What becomes of a PDF, and the other way. */
@Composable
private fun ConnectedChatActivity.PdfLine(pdf: ConnectedChatActivity.Pdf, enabled: Boolean) = FlowRow(Modifier.fillMaxWidth().padding(horizontal = 24.dp).testTag("pdf-line"), itemVerticalAlignment = Alignment.CenterVertically) {
    val count = if (pdf.words) pdf.pages else pdf.ids.size
    Text(pdf.name + ": " + (if (pdf.words) "words only." else if (count == 1) "1 page as a picture." else "$count pages as pictures."), style = rowDetail, color = palette.glass.soft)
    // Longer files only fit as words.
    if (!pdf.words || pdf.pages <= Attachment.MAX && !own()) Text(if (!pdf.words) "Words only" else if (pdf.pages == 1) "As a picture" else "As pictures", style = rowDetail, fontWeight = FontWeight.SemiBold, color = palette.action,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button) { turnPdf(pdf) }.padding(horizontal = 5.dp, vertical = 12.dp).testTag("pdf-turn"))
}

/** Something waiting to be sent. */
@Composable
private fun ConnectedChatActivity.Attached(what: Attachment, enabled: Boolean, page: Boolean) {
    val p = palette
    val shape = RoundedCornerShape(18.dp)
    Box(Modifier.padding(top = 4.dp)) {
        if (page) PageTile(what)
        else if (what.isVideo) VideoTile(what)
        else if (what.isSound) SoundTile(what)
        else if (what.isPicture) Picture(null, what, Modifier.size(84.dp).clip(shape), large = false)
        else Row(Modifier.height(84.dp).widthIn(max = 230.dp).clip(shape).background(if (p.dark) Color(0x1FFFFFFF) else Color.White).padding(start = 16.dp, end = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(kindIcon(what.kind), p.quiet, size = 28)
            Column(Modifier.padding(start = 12.dp)) {
                Text(what.name, style = rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(what.size(), style = rowDetail, color = p.glass.soft)
            }
        }
        Box(Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-10).dp).size(44.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button) { removeAttached(what) }
            .semantics { contentDescription = "Remove " + what.name }.testTag("attached-remove"), contentAlignment = Alignment.Center) {
            Box(Modifier.size(24.dp).background(p.action, CircleShape), contentAlignment = Alignment.Center) { Glyph(R.drawable.gcai_glyph_close, p.onAction, size = 14) }
        }
    }
}

/** A picture kept with a chat, read and decoded only when it is on screen. */
@Composable
internal fun ConnectedChatActivity.Picture(chat: String?, what: Attachment, modifier: Modifier, large: Boolean, fit: Boolean = false) {
    val key = pictureKey(what, large)
    LaunchedEffect(key) { loadPicture(chat, what, large) }
    val image = pictures[key]
    if (image != null) Image(image, contentDescription = what.name, contentScale = if (fit) ContentScale.Fit else ContentScale.Crop, modifier = modifier)
    else Box(modifier.background(palette.raised), contentAlignment = Alignment.Center) {
        if (missing.contains(what.id)) Text("Not on this phone", style = MaterialTheme.typography.bodySmall, color = palette.soft, textAlign = TextAlign.Center, modifier = Modifier.padding(6.dp))
        else Glyph(R.drawable.gcai_glyph_image, palette.soft, size = 24)
    }
}

/** What the person gave with one message, above their words. */
@Composable
internal fun ConnectedChatActivity.GivenWith(chat: String?, given: List<Attachment>) {
    if (given.isEmpty()) return
    val p = palette
    val images = given.filter { it.isPicture }
    val papers = given.filter { it.isWords }
    Column(Modifier.fillMaxWidth().padding(start = 48.dp, bottom = 6.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val alone = images.size == 1
        images.chunked(2).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                line.forEach { one ->
                    val wide: Dp = if (alone) 244.dp else 130.dp
                    // Upright ones beside each other, such as pages, keep their height so that nothing written on them is cut off.
                    val tall: Dp = if (alone) (244f * one.height / one.width).coerceIn(120f, 320f).dp else if (line.all { it.height > it.width }) 172.dp else 130.dp
                    Box(Modifier.clip(RoundedCornerShape(24.dp)).border(1.dp, p.line, RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClickLabel = "Open picture") { viewing = chat to one }.testTag("given-picture")) {
                        Picture(chat, one, Modifier.size(wide, tall), large = true) }
                }
            }
        }
        given.filter { it.isVideo }.forEach { VideoInChat(chat, it) }
        given.filter { it.isSound }.forEach { SoundBubble(chat, it) }
        papers.forEach { one ->
            Row(Modifier.clip(RoundedCornerShape(20.dp)).background(p.tint).padding(horizontal = 16.dp, vertical = 11.dp).testTag("given-file"), verticalAlignment = Alignment.CenterVertically) {
                Glyph(kindIcon(one.kind), p.text, size = 24)
                Text(one.name, style = rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(start = 10.dp))
                Text(one.size(), style = rowDetail, color = p.soft, modifier = Modifier.padding(start = 10.dp))
            }
        }
    }
}
