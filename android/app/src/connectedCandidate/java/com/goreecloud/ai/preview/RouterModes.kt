package com.goreecloud.ai.preview

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.SecureFlagPolicy

internal val RouterMode.icon: Int get() = when (this) {
    RouterMode.PICK -> R.drawable.gcai_glyph_sparkle
    RouterMode.SMART -> R.drawable.gcai_glyph_router
    RouterMode.CODE -> R.drawable.gcai_glyph_code
    RouterMode.FREE -> R.drawable.gcai_glyph_gift
    RouterMode.IMAGE -> R.drawable.gcai_glyph_paint
}
/** One word for the message box. */
internal val RouterMode.short: String get() = if (this == RouterMode.PICK) "Auto" else label.substringBefore(' ')

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun Sheet(tag: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = palette.canvas,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), modifier = Modifier.semantics { testTagsAsResourceId = true },
        // A sheet is a window of its own. It must follow a new choice while it is still open.
        properties = ModalBottomSheetProperties(securePolicy = if (Screens.rule == Screens.Rule.BLOCK) SecureFlagPolicy.SecureOn else SecureFlagPolicy.SecureOff)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 26.dp).testTag(tag), content = content)
    }

@Composable
internal fun SheetTitle(text: String) = Text(text, style = titleLine(24), color = palette.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp).semantics { heading() })

/** One answer out of several, with a mark at its end. */
@Composable
private fun Pick(title: String, detail: String, on: Boolean, tag: String, icon: Int? = null, onClick: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton, onClick = onClick).semantics { selected = on }.testTag(tag).heightIn(min = 60.dp).padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Glyph(icon, if (on) p.action else p.soft, Modifier.padding(end = 15.dp), size = 26)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
            Text(detail, fontSize = 15.sp, lineHeight = 20.sp, color = p.soft)
        }
        Box(Modifier.padding(start = 14.dp).size(22.dp).border(if (on) 7.dp else 2.dp, if (on) p.action else p.soft, CircleShape))
    }
}

/** The four routers, and the choice to let the app pick one of them for each message. */
@Composable
internal fun ConnectedChatActivity.ModeSheet() {
    if (!choosingMode) return
    val p = palette
    val close = { choosingMode = false }
    Sheet("mode-sheet", close) {
        SheetTitle("Router Mode")
        Column(Modifier.selectableGroup()) {
            RouterMode.entries.forEach { mode ->
                Pick(mode.label, mode.does, automatic && routerMode == mode, "mode-" + mode.name.lowercase(), mode.icon) { chooseMode(mode); close() }
                if (mode == RouterMode.PICK) HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 6.dp), color = p.line)
            }
        }
        HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = p.line)
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { close(); automatic = false; openPage(ConnectedChatActivity.Page.MODEL) }.heightIn(min = 52.dp).padding(horizontal = 24.dp).testTag("mode-exact"),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (automatic) "One exact model" else "One exact model, in use now", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = p.text, modifier = Modifier.weight(1f))
            Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 16)
        }
        Text("One OpenRouter key works for every mode. " + spentLine() + ".", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).testTag("mode-spent"))
    }
}

// ---------------------------------------------------------------- Any color

/** Two sliders and the result, worn by the project's own badge. */
@Composable
internal fun OwnColorSheet(edit: ProjectEdit, close: () -> Unit) {
    val p = palette
    val start = remember { RoomColors.sliders(edit.color) }
    var hue by remember { mutableFloatStateOf(start[0].toFloat()) }
    var light by remember { mutableFloatStateOf(start[1].toFloat()) }
    var touched by remember { mutableStateOf(false) }
    val color = if (touched) RoomColors.mixed(hue.toDouble(), light.toDouble()) else edit.color
    Sheet("own-color", close) {
        Row(Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Emblem(edit.glyph, color, 64.dp)
            Text("Your own color", style = titleLine(24), color = p.text, modifier = Modifier.padding(start = 14.dp).semantics { heading() })
        }
        Strip("Color", hue, color, remember { (0..12).map { shade(it / 12.0, 0.5) } }, "own-color-hue") { hue = it; touched = true }
        Strip("Dark to light", light, color, remember(hue) { (0..8).map { shade(hue.toDouble(), it / 8.0) } }, "own-color-light") { light = it; touched = true }
        Text("Words and buttons adjust so they stay easy to read.", fontSize = 15.sp, lineHeight = 22.sp, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        Button(onClick = { edit.color = color; close() }, colors = quietButton(), modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 8.dp).heightIn(min = 54.dp).testTag("own-color-use")) {
            Text("Use this color", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun shade(hue: Double, light: Double) = Color(RoomColors.parse(RoomColors.mixed(hue, light)))

/** A slider whose track shows what each place on it gives. Tapping and dragging both work, and so does a screen reader. */
@Composable
private fun Strip(title: String, value: Float, color: String, shades: List<Color>, tag: String, onChange: (Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = palette.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp))
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(48.dp).testTag(tag)
        .semantics { contentDescription = title; progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f); setProgress { change(it.coerceIn(0f, 1f)); true } }
        .pointerInput(Unit) { detectTapGestures { change((it.x / size.width).coerceIn(0f, 1f)) } }
        .pointerInput(Unit) { detectHorizontalDragGestures { event, _ -> event.consume(); change((event.position.x / size.width).coerceIn(0f, 1f)) } }, contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(26.dp).background(Brush.horizontalGradient(shades), CircleShape))
        Box(Modifier.offset(x = (maxWidth - 36.dp) * value).size(36.dp).shadow(3.dp, CircleShape).background(Color.White, CircleShape).padding(4.dp).background(Color(RoomColors.parse(color)), CircleShape))
    }
}

// ---------------------------------------------------------------- Small controls

/** A number with a button on each side of it. */
@Composable
internal fun Stepper(value: Int, range: IntRange, name: String, tag: String, onChange: (Int) -> Unit) {
    val p = palette
    @Composable fun Side(icon: Int, label: String, to: Int, end: String) = Box(Modifier.size(48.dp).clip(CircleShape).background(p.raised).clickable(enabled = to in range, role = Role.Button) { onChange(to) }
        .semantics { contentDescription = label }.testTag("$tag-$end"), contentAlignment = Alignment.Center) { Glyph(icon, if (to in range) p.text else p.soft.copy(alpha = 0.4f), size = 20) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Side(R.drawable.gcai_glyph_minus, "Fewer $name", value - 1, "less")
        Text(value.toString(), fontSize = 19.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, color = p.text, modifier = Modifier.width(40.dp).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })
        Side(R.drawable.gcai_glyph_plus, "More $name", value + 1, "more")
    }
}

/** Under words that joined an answer while it was being written. */
@Composable
internal fun AddedNote(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, color = palette.soft, textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth().padding(top = 4.dp).testTag("added-note"))

// ---------------------------------------------------------------- Screenshots

/** What the person decided about pictures of the screen. It covers screen recording and sharing too, because Android treats them alike. */
internal object Screens {
    enum class Rule(val label: String, val detail: String) {
        ALWAYS("Always allow", "You can capture any chat or page"),
        VISIT("Allow until I leave the app", "Blocked again as soon as you go somewhere else"),
        BLOCK("Block", "Captures of this app stay black")
    }
    var rule by mutableStateOf(Rule.ALWAYS); private set
    /** Pages where a key or passphrase is typed. */
    var keys by mutableStateOf(false); private set
    var recents by mutableStateOf(false); private set
    private var watching = false

    private fun kept(context: Context) = context.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE)

    /** Reads the choice once and applies it to every screen of the app, each time one comes up. */
    fun watch(app: Application) {
        if (watching) return
        watching = true
        val kept = kept(app)
        rule = if (kept.getBoolean("screens_blocked", false)) Rule.BLOCK else Rule.ALWAYS
        keys = kept.getBoolean("screens_keys", false)
        recents = kept.getBoolean("screens_recents", false)
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var here = 0
            override fun onActivityCreated(activity: Activity, state: Bundle?) { if (activity !is ConnectedChatActivity) apply(activity, activity is McpInventoryActivity) }
            override fun onActivityStarted(activity: Activity) { here++; if (activity !is ConnectedChatActivity) apply(activity, activity is McpInventoryActivity) }
            override fun onActivityStopped(activity: Activity) { if (--here <= 0 && !activity.isChangingConfigurations && rule == Rule.VISIT) rule = Rule.BLOCK }
            override fun onActivityResumed(activity: Activity) { }
            override fun onActivityPaused(activity: Activity) { }
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) { }
            override fun onActivityDestroyed(activity: Activity) { }
        })
    }

    /** Works at once. [typing] is true where a key or passphrase can be typed. */
    fun apply(activity: Activity, typing: Boolean) {
        val block = rule == Rule.BLOCK || typing && !keys
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        if (block != (activity.window.attributes.flags and flag != 0)) activity.window.setFlags(if (block) flag else 0, flag)
        if (android.os.Build.VERSION.SDK_INT >= 33) activity.setRecentsScreenshotEnabled(recents)
    }

    fun choose(context: Context, next: Rule) { rule = next; kept(context).edit().putBoolean("screens_blocked", next != Rule.ALWAYS).apply() }
    fun chooseKeys(context: Context, on: Boolean) { keys = on; kept(context).edit().putBoolean("screens_keys", on).apply() }
    fun chooseRecents(context: Context, on: Boolean) { recents = on; kept(context).edit().putBoolean("screens_recents", on).apply() }

    fun said() = when (rule) { Rule.ALWAYS -> "Allowed"; Rule.VISIT -> "Allowed until you leave the app"; Rule.BLOCK -> "Blocked" }
}

@Composable
internal fun ConnectedChatActivity.ScreensSheet() {
    if (!choosingScreens) return
    Sheet("screens-sheet", { choosingScreens = false }) {
        SheetTitle("Screenshots")
        Text("This also covers screen recording and screen sharing.", fontSize = 15.sp, lineHeight = 22.sp, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 6.dp))
        Column(Modifier.selectableGroup()) { Screens.Rule.entries.forEach { Pick(it.label, it.detail, Screens.rule == it, "screens-" + it.name.lowercase()) { Screens.choose(applicationContext, it) } } }
        HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), color = palette.line)
        Turn("Pages with keys and passphrases", "A capture there can show a secret to anyone who sees the picture.", Screens.keys, "screens-keys") { Screens.chooseKeys(applicationContext, it) }
        if (android.os.Build.VERSION.SDK_INT >= 33) Turn("Picture in recent apps", "When off, Android shows a blank page there.", Screens.recents, "screens-recents") { Screens.chooseRecents(applicationContext, it) }
    }
}

@Composable
private fun Turn(title: String, detail: String, on: Boolean, tag: String, onChange: (Boolean) -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 14.dp)) {
        Text(title, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = palette.text)
        Text(detail, fontSize = 15.sp, lineHeight = 20.sp, color = palette.soft)
    }
    Switch(checked = on, onCheckedChange = onChange, modifier = Modifier.testTag(tag).semantics { contentDescription = title })
}
