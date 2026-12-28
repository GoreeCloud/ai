package com.goreecloud.ai.preview

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.goreecloud.ui.material3.GoreeCloudExpressiveTheme
import kotlinx.coroutines.delay

/**
 * Evergreen and lime belong to the app itself. Inside a project its own color takes evergreen's place, so a
 * person can tell where they are at a glance. Everything else stays neutral: lime marks only where you are and,
 * in the dark, the one main action.
 */
@Immutable
internal class ChatPalette(
    val canvas: Color, val raised: Color, val well: Color, val line: Color,
    val text: Color, val soft: Color, val action: Color, val onAction: Color, val tint: Color,
    val model: Color, val danger: Color, val number: Color, val comment: Color,
    /** The colored area at the top of Home and of a project, and what is written on it. */
    val field: Color, val onField: Color, val onFieldSoft: Color, val watermark: Color, val fieldAccent: Color,
    val glass: ChatGlass, val dark: Boolean
) {
    /** Icons beside names. In the dark they stay neutral, so lime keeps its one meaning. */
    val quiet: Color get() = if (dark) glass.soft else action
    /** The same app inside a project: the project's color takes over everything that is not reading text. */
    fun inside(room: RoomColors) = ChatPalette(canvas, Color(room.raised), well, line, text, soft,
        Color(room.action), Color(room.onAction), Color(room.tint), model, danger, number, comment,
        Color(room.field), Color(room.onField), Color(room.onFieldSoft), Color(room.watermark), Color(room.onField), glass, dark)
}

/** Every frosted surface. The tints were chosen so [soft] words keep 4.5 to 1 over pure black and pure white. */
@Immutable
internal class ChatGlass(val dock: Color, val panel: Color, val rail: Color, val soft: Color, val rim: Color, val here: Color,
    /** Where an interactive answer sits in the page. Not glass: people read and set numbers there. */
    val band: Color, val track: Color)

internal val Lime = Color(0xFFCDF56A)
internal val Pine = Color(0xFF09281C)
internal val OnRail = Color(0xFFDDEDE4)
private const val DOCK = 0.80f

private val DarkPalette = ChatPalette(
    canvas = Color(0xFF0A1711), raised = Color(0xFF13281F), well = Color(0xFF07110C), line = Color(0xFF1F3A2E),
    text = Color(0xFFECF5F0), soft = Color(0xFFA3BAAF), action = Lime, onAction = Pine,
    tint = Color(0xFF173C2C), model = Color(0xFFC2D6CB), danger = Color(0xFFFFB4AB),
    number = Color(0xFFF3C98B), comment = Color(0xFF86A294),
    field = Color(0xFF0B4B34), onField = Color.White, onFieldSoft = Color(0xFFC6EBD8), watermark = Color(0xFF166146), fieldAccent = Lime,
    glass = ChatGlass(Color(0xFF13281F).copy(alpha = DOCK), Color(0xFF13281F).copy(alpha = 0.82f), Color(0xFF051A11).copy(alpha = 0.82f), Color(0xFFC2D6CB), Color(0x33FFFFFF), Color(0x26FFFFFF),
        Color(0xFF10231A), Color(0xFF2C4A3B)), dark = true)
/** The private chat's own ground: darker than the rest of the app, in light mode too, so it is never mistaken for a saved one. */
private val PrivatePalette = DarkPalette.run { ChatPalette(Color(0xFF050B08), Color(0xFF10211A), Color(0xFF030705), line, text, soft, action, onAction, tint,
    model, danger, number, comment, field, onField, onFieldSoft, watermark, fieldAccent, glass, dark) }
private val LightPalette = ChatPalette(
    canvas = Color(0xFFFFFFFF), raised = Color(0xFFEEF5F0), well = Color(0xFFF5F9F6), line = Color(0xFFDEE9E2),
    text = Color(0xFF0F241B), soft = Color(0xFF50655B), action = Color(0xFF0E5C40), onAction = Color.White,
    tint = Color(0xFFD8EDE1), model = Color(0xFF0E5C40), danger = Color(0xFFB3261E),
    number = Color(0xFF8A4B00), comment = Color(0xFF5A7065),
    field = Color(0xFF0E5C40), onField = Color.White, onFieldSoft = Color(0xFFE1F5EA), watermark = Color(0xFF1B7353), fieldAccent = Lime,
    glass = ChatGlass(Color(0xFFEEF5F0).copy(alpha = DOCK), Color.White.copy(alpha = 0.80f), Pine.copy(alpha = 0.86f), Color(0xFF3B4F45), Color(0xB3FFFFFF), Color(0x240E5C40),
        Color(0xFFF1F6F2), Color(0xFFCBDDD2)), dark = false)

private val LocalChatPalette = staticCompositionLocalOf { LightPalette }
internal val palette: ChatPalette @Composable get() = LocalChatPalette.current

/** GoreeCloud UI type, shape and components, with this product's own palette in every Material role. */
@Composable
internal fun ChatTheme(dark: Boolean, room: String? = null, hushed: Boolean = false, content: @Composable () -> Unit) {
    val p = remember(dark, room, hushed) {
        val base = if (hushed) PrivatePalette else if (dark) DarkPalette else LightPalette
        if (room == null) base else base.inside(RoomColors(RoomColors.parse(room), dark))
    }
    GoreeCloudExpressiveTheme(customAccent = p.action, darkTheme = dark, reduceMotion = true) {
        val scheme = MaterialTheme.colorScheme.copy(
            primary = p.action, onPrimary = p.onAction, primaryContainer = p.tint, onPrimaryContainer = p.text,
            secondary = p.model, onSecondary = p.canvas, secondaryContainer = p.tint, onSecondaryContainer = p.text,
            tertiary = p.model, onTertiary = p.canvas,
            background = p.canvas, onBackground = p.text, surface = p.canvas, onSurface = p.text,
            surfaceVariant = p.raised, onSurfaceVariant = p.soft,
            surfaceContainerLowest = p.well, surfaceContainerLow = p.raised, surfaceContainer = p.raised,
            surfaceContainerHigh = p.raised, surfaceContainerHighest = p.raised,
            surfaceBright = p.raised, surfaceDim = p.canvas,
            outline = p.soft, outlineVariant = p.line, error = p.danger, onError = p.canvas, surfaceTint = p.action)
        CompositionLocalProvider(LocalChatPalette provides p) {
            // Same GoreeCloud UI sizes and weights; Material's wide tracking is closed up for long reading.
            val type = MaterialTheme.typography.run { copy(
                bodyLarge = bodyLarge.copy(letterSpacing = 0.1.sp), bodyMedium = bodyMedium.copy(letterSpacing = 0.1.sp),
                bodySmall = bodySmall.copy(letterSpacing = 0.15.sp), labelLarge = labelLarge.copy(letterSpacing = 0.05.sp),
                labelMedium = labelMedium.copy(letterSpacing = 0.15.sp), labelSmall = labelSmall.copy(letterSpacing = 0.15.sp)) }
            MaterialTheme(colorScheme = scheme, typography = type, content = content)
        }
    }
}

/** Large names and headings. Same system typeface, drawn tighter as it grows. */
internal fun titleLine(size: Int) = TextStyle(fontSize = size.sp, lineHeight = (size * 1.18f).sp, fontWeight = FontWeight.Bold,
    letterSpacing = if (size >= 24) (-0.02 * size).sp else (-0.2).sp)

/** Disabled buttons stay in the product palette instead of turning gray. */
@Composable
internal fun quietButton() = ButtonDefaults.buttonColors(containerColor = palette.action, contentColor = palette.onAction,
    disabledContainerColor = palette.raised, disabledContentColor = palette.soft)

@Composable
internal fun Glyph(@DrawableRes id: Int, tint: Color, modifier: Modifier = Modifier, size: Int = 22) =
    Icon(painterResource(id), contentDescription = null, modifier = modifier.size(size.dp), tint = tint)

/** The app mark in one color of the palette, so it sits quietly on any page. */
@Composable
internal fun Mark(size: Int, modifier: Modifier = Modifier, onField: Boolean = false) {
    val p = palette
    // One color inside the app. The full icon keeps its own.
    val one = if (onField) p.onField else p.action
    val two = one
    val spark = one
    androidx.compose.foundation.Canvas(modifier.size(size.dp)) {
        // Same geometry as ic_ai_mark, cropped to its visible area.
        val unit = this.size.minDimension / 64f
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(width = 5.5f,
            cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        withTransform({ scale(unit, unit, androidx.compose.ui.geometry.Offset.Zero); translate(-22f, -22f) }) {
            drawPath(markOne, one, style = stroke)
            drawPath(markTwo, two, style = stroke)
            drawPath(markSpark, spark)
        }
    }
}

private fun svg(data: String) = androidx.compose.ui.graphics.vector.PathParser().parsePathString(data).toPath()
internal val markOne by lazy { svg("M42,72 L31,61 Q24,54 31,47 L46,32 Q54,24 62,32 L68,38") }
internal val markTwo by lazy { svg("M66,36 L77,47 Q84,54 77,61 L62,76 Q54,84 46,76 L40,70") }
internal val markSpark by lazy { svg("M54,39 L58,50 L69,54 L58,58 L54,69 L50,58 L39,54 L50,50 Z") }

/** False when the person turned system animations off. */
internal fun motionAllowed(context: Context) =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f

/** Copies exact text. The icon confirms it, because older Android versions show nothing themselves. */
@Composable
internal fun CopyButton(label: String, text: String, tag: String, showLabel: Boolean = false) {
    val context = LocalContext.current
    var copied by remember(text) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1_600); copied = false } }
    val copy = {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("GoreeCloud AI", text))
        copied = true
    }
    val icon = if (copied) R.drawable.gcai_glyph_check else R.drawable.gcai_glyph_copy
    val tint = if (copied) palette.model else palette.soft
    if (showLabel) TextButton(onClick = copy, modifier = Modifier.testTag(tag),
        contentPadding = PaddingValues(horizontal = 12.dp)) {
        Glyph(icon, tint, size = 16)
        Spacer(Modifier.width(6.dp))
        Text(if (copied) "Copied" else label, style = MaterialTheme.typography.labelMedium, color = tint)
    } else GlyphButton(icon, if (copied) "Copied" else label, tag, tint = tint, onClick = copy)
}

/** 48 dp target around a smaller icon, always with an accessible name. */
@Composable
internal fun GlyphButton(@DrawableRes id: Int, name: String, tag: String, modifier: Modifier = Modifier,
    enabled: Boolean = true, tint: Color = palette.soft, size: Int = 20, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(48.dp).testTag(tag)) {
        Icon(painterResource(id), contentDescription = name, modifier = Modifier.size(size.dp),
            tint = if (enabled) tint else tint.copy(alpha = 0.45f))
    }
}

@Composable
private fun inline(text: String): AnnotatedString {
    val p = palette
    return remember(text, p) {
        buildAnnotatedString {
            for (span in InlineMarks.parse(text)) withStyle(SpanStyle(
                fontWeight = if (span.bold) FontWeight.SemiBold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                fontFamily = if (span.code) FontFamily.Monospace else null,
                fontSize = if (span.code) 14.5.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
                background = if (span.code) p.raised else Color.Unspecified,
                color = if (span.muted) p.soft else Color.Unspecified)) { append(span.text) }
        }
    }
}

/** A formatted reply on the open canvas. The exact original stays available through [raw]. */
@Composable
internal fun ReplyBody(message: String, streaming: Boolean, raw: Boolean, modifier: Modifier = Modifier) {
    val body = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 27.sp)
    if (raw) {
        SelectionContainer(modifier) {
            Text(message, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
        }
        return
    }
    // Blank lines between blocks are spacing here, not empty paragraphs. The original keeps them.
    val blocks = remember(message, streaming) { ResponseBlocks.parse(message, streaming)
        .filter { it.kind != ResponseBlocks.Kind.TEXT || it.text.isNotBlank() } }
    SelectionContainer(modifier) {
        Column(Modifier.fillMaxWidth()) {
            blocks.forEachIndexed { index, block ->
                val previous = blocks.getOrNull(index - 1)?.kind
                val gap = when {
                    previous == null -> 0.dp
                    block.kind == ResponseBlocks.Kind.HEADING -> 22.dp
                    block.kind == ResponseBlocks.Kind.LIST && previous == ResponseBlocks.Kind.LIST -> 6.dp
                    previous == ResponseBlocks.Kind.HEADING -> 8.dp
                    else -> 14.dp
                }
                Box(Modifier.padding(top = gap)) { ReplyBlock(block, body) }
            }
        }
    }
}

@Composable
private fun ReplyBlock(block: ResponseBlocks.Block, body: TextStyle) {
    val p = palette
    when (block.kind) {
        ResponseBlocks.Kind.HEADING -> Text(inline(block.text), modifier = Modifier.semantics { heading() },
            style = if (block.level <= 2) MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp)
                else MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp))
        ResponseBlocks.Kind.LIST -> Row(Modifier.padding(start = (block.level * 20).dp)) {
            if (block.language.isEmpty()) Box(Modifier.width(22.dp).height(27.dp), contentAlignment = Alignment.CenterStart) {
                Box(Modifier.padding(start = 4.dp).size(5.dp).background(p.model, RoundedCornerShape(50)))
            } else Text(block.language, style = body, color = p.model, fontWeight = FontWeight.Medium,
                modifier = Modifier.widthIn(min = 28.dp).padding(end = 6.dp))
            Text(inline(block.text), style = body, modifier = Modifier.weight(1f))
        }
        ResponseBlocks.Kind.QUOTE -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(p.line, RoundedCornerShape(50)))
            Text(inline(block.text), style = body, color = p.soft, modifier = Modifier.padding(start = 14.dp))
        }
        ResponseBlocks.Kind.RULE -> HorizontalDivider(color = p.line)
        // Bars where a reply says how full things are. The next questions stand below the reply, not in it.
        ResponseBlocks.Kind.CODE -> if (block.language == "levels") { val levels = remember(block.text) { Levels.read(block.text) }; if (levels == null) CodeBlock(block) else LevelBars(levels) }
            else if (block.language != "next" && block.language != "remember") CodeBlock(block)
        ResponseBlocks.Kind.TABLE -> TableBlock(block)
        else -> Text(inline(remember(block.text) { block.text.trim('\n').lines().joinToString("\n") { it.trimStart() } }), style = body)
    }
}

@Composable
private fun LevelBars(levels: List<Levels.Level>) {
    val p = palette
    Column(Modifier.fillMaxWidth().testTag("levels")) {
        levels.forEach { one ->
            Column(Modifier.fillMaxWidth().padding(top = 13.dp).semantics(mergeDescendants = true) { stateDescription = Levels.percent(one) + " full" + if (one.low) ", needs attention" else "" }) {
                Row {
                    Text(one.name, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.weight(1f).padding(end = 12.dp))
                    Text(one.said, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = if (one.low) p.danger else p.text)
                }
                Box(Modifier.padding(top = 9.dp, bottom = 13.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(p.glass.track)) {
                    if (one.full > 0) Box(Modifier.fillMaxHeight().fillMaxWidth((one.full / 100).coerceIn(.02f, 1f)).background(if (one.low) p.danger else p.action, RoundedCornerShape(4.dp))) }
                HorizontalDivider(color = p.line)
            }
        }
    }
}

@Composable
private fun CodeBlock(block: ResponseBlocks.Block) {
    val p = palette
    val colored = remember(block.text, block.language, p) {
        buildAnnotatedString {
            append(block.text.trimEnd('\n'))
            for (span in CodeTones.of(block.text, block.language)) addStyle(SpanStyle(color = when (span.tone) {
                CodeTones.Tone.KEYWORD -> p.action
                CodeTones.Tone.STRING -> p.model
                CodeTones.Tone.NUMBER -> p.number
                else -> p.comment
            }), span.start, minOf(span.end, length))
        }
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.well)) {
        Row(Modifier.fillMaxWidth().background(p.raised).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(block.language.ifEmpty { "Code" }, style = MaterialTheme.typography.labelMedium, color = p.soft,
                modifier = Modifier.weight(1f))
            CopyButton("Copy code", block.text, "connected-copy-code", showLabel = true)
        }
        Text(colored, fontFamily = FontFamily.Monospace, softWrap = false,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, lineHeight = 20.sp),
            modifier = Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp))
    }
}

/** Columns fit their content and scroll sideways; rows share one height. No boxes, only row rules. */
@Composable
private fun TableBlock(block: ResponseBlocks.Block) {
    val p = palette
    val rows = remember(block.text) { block.text.split('\n').map { ResponseBlocks.cells(it) } }
    val columns = rows.first().size
    if (columns > 12 || rows.size > 60) {
        Text(block.text, fontFamily = FontFamily.Monospace, softWrap = false, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.horizontalScroll(rememberScrollState()))
        return
    }
    Layout(modifier = Modifier.horizontalScroll(rememberScrollState()), content = {
        rows.forEachIndexed { r, row ->
            for (c in 0 until columns) Text(inline(row.getOrElse(c) { "" }),
                style = MaterialTheme.typography.bodyMedium,
                color = if (r == 0) p.soft else p.text,
                fontWeight = if (r == 0) FontWeight.Medium else null,
                modifier = Modifier.padding(end = 20.dp, top = 9.dp, bottom = 9.dp))
        }
        repeat(rows.size - 1) { Box(Modifier.background(p.line)) }
    }) { measurables, _ ->
        val cells = measurables.take(rows.size * columns).map { it.measure(Constraints(maxWidth = 230.dp.roundToPx())) }
        val widths = IntArray(columns) { c -> rows.indices.maxOf { cells[it * columns + c].width } }
        val heights = IntArray(rows.size) { r -> (0 until columns).maxOf { cells[r * columns + it].height } }
        val total = widths.sum()
        val rules = measurables.drop(rows.size * columns).map { it.measure(Constraints.fixed(total, 1.dp.roundToPx())) }
        layout(total, heights.sum()) {
            var y = 0
            for (r in rows.indices) {
                var x = 0
                for (c in 0 until columns) { cells[r * columns + c].place(x, y); x += widths[c] }
                y += heights[r]
                if (r < rules.size) rules[r].place(0, y)
            }
        }
    }
}

/** Rounded everywhere except the corner that points back to the person. */
@Composable
internal fun UserMessage(message: String) {
    Box(Modifier.fillMaxWidth().padding(start = 48.dp), contentAlignment = Alignment.CenterEnd) {
        SelectionContainer {
            Text(message, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 25.sp), color = palette.text,
                modifier = Modifier.background(palette.tint, RoundedCornerShape(26.dp, 26.dp, 8.dp, 26.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp))
        }
    }
}

/** Who answered. */
@Composable
internal fun ModelLine(name: String, modifier: Modifier = Modifier, status: String = "", @DrawableRes icon: Int? = null) {
    Row(modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon == null) Mark(20) else Glyph(icon, palette.model, size = 20)
        Spacer(Modifier.width(8.dp))
        Text(name, style = MaterialTheme.typography.labelLarge, color = palette.model, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.labelMedium, color = palette.soft,
            maxLines = 1, modifier = Modifier.padding(start = 10.dp))
    }
}

/** Copy, ask again, details, and quietly who answered and how long it took. */
@Composable
internal fun ReplyFooter(exchange: OpenRouterHistory.Exchange, latest: Boolean, whole: String = exchange.reply, canRetry: Boolean, raw: Boolean, onWhy: (() -> Unit)? = null,
    onRaw: () -> Unit, onRetry: () -> Unit, onKeep: (() -> Unit)? = null, onRead: (() -> Unit)? = null, reading: Boolean = false) {
    var open by remember(exchange.id) { mutableStateOf(false) }
    val run = exchange.run
    val p = palette
    val details = remember { BringIntoViewRequester() }
    LaunchedEffect(open) { if (open) { withFrameNanos {}; details.bringIntoView() } }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.offset(x = (-14).dp)) {
            CopyButton("Copy reply", if (raw) whole else remember(whole) { Levels.words(whole) }, "connected-copy-reply")
            if (onRead != null) GlyphButton(if (reading) R.drawable.gcai_glyph_stop else R.drawable.gcai_glyph_speaker, if (reading) "Stop reading" else "Read aloud", "connected-read", onClick = onRead)
            if (latest) GlyphButton(R.drawable.gcai_glyph_retry, "Ask again", "connected-retry", enabled = canRetry, onClick = onRetry)
            if (onKeep != null) GlyphButton(R.drawable.gcai_glyph_save, "Save as document", "connected-keep-document", onClick = onKeep)
            GlyphButton(if (open) R.drawable.gcai_glyph_close else R.drawable.gcai_glyph_details,
                if (open) "Hide reply details" else "Show reply details", "connected-run") { open = !open }
        }
        val facts = listOfNotNull(if (run?.mayKeep == true) "May keep data" else run?.shortModel(), run?.time()).filter { it.isNotEmpty() }.joinToString(", ")
        Text(facts, style = MaterialTheme.typography.bodyMedium, color = p.soft, maxLines = 1, textAlign = androidx.compose.ui.text.style.TextAlign.End,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f).then(if (onWhy == null) Modifier else Modifier
                .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Why this model", onClick = onWhy).padding(vertical = 14.dp)).testTag("connected-answered-by"))
    }
    if (open) Column(Modifier.fillMaxWidth().padding(top = 2.dp).bringIntoViewRequester(details).testTag("connected-run-details"),
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (run == null) Text("This reply was saved before run details were recorded.",
            style = MaterialTheme.typography.bodySmall, color = p.soft)
        else {
            Fact("Model", run.model.ifEmpty { "Not reported" })
            if (run.mayKeep) Fact("Data", "The provider may keep what you sent, or train on it")
            if (run.time().isNotEmpty()) Fact("Time", run.time())
            if (run.inputTokens >= 0) Fact("Tokens read", "%,d".format(run.inputTokens))
            if (run.outputTokens >= 0) Fact("Tokens written", "%,d".format(run.outputTokens))
            if (run.price().isNotEmpty()) Fact("Cost reported", run.price())
        }
        TextButton(onClick = onRaw, contentPadding = PaddingValues(horizontal = 0.dp),
            modifier = Modifier.testTag("connected-response-source")) {
            Text(if (raw) "Show formatted reply" else "Show original text", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun Fact(name: String, value: String) = Row(Modifier.fillMaxWidth()) {
    Text(name, style = MaterialTheme.typography.bodySmall, color = palette.soft, modifier = Modifier.width(112.dp))
    SelectionContainer { Text(value, style = MaterialTheme.typography.bodySmall, color = palette.text) }
}

/** A short notice in the flow of the page. */
@Composable
internal fun Notice(text: String, modifier: Modifier = Modifier, problem: Boolean = true, action: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(R.drawable.gcai_glyph_info, if (problem) palette.danger else palette.soft, size = 18)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (problem) palette.danger else palette.soft,
            modifier = Modifier.weight(1f).padding(start = 10.dp))
        action?.invoke()
    }
}
