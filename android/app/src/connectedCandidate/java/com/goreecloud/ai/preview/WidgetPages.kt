package com.goreecloud.ai.preview

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Asked by the home screen for one widget: may it show words? Leaving without an answer keeps it as it was. */
internal class AnswerWidgetActivity : ComponentActivity() {
    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val answer = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(Activity.RESULT_CANCELED, answer)
        val all = AppWidgetManager.getInstance(this)
        val place = Accounts.now(this)
        // Only for a widget of this app. Anything else has nothing to choose here.
        if (all.getAppWidgetInfo(id)?.provider != ComponentName(this, AnswerWidget::class.java)) { finish(); return }
        setContent {
            ChatTheme(isSystemInDarkTheme()) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = palette.canvas) {
                    WidgetChoice(Widgets.shows(place, id), { finish() }) { shows ->
                        Widgets.show(place, id, shows)
                        setResult(Activity.RESULT_OK, answer)
                        Widgets.refresh(place)
                        finish()
                    }
                }
            }
        }
    }
}

@Composable
internal fun WidgetChoice(before: Boolean, cancel: () -> Unit, use: (Boolean) -> Unit) {
    val p = palette
    val context = LocalContext.current
    var shows by remember { mutableStateOf(before) }
    val said by produceState<Widgets.Said?>(null, shows) { value = withContext(Dispatchers.IO) { Widgets.said(Accounts.now(context), shows) } }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            GlyphButton(R.drawable.gcai_glyph_close, "Cancel", "widget-cancel", Modifier.padding(start = 12.dp), tint = p.text, size = 24, onClick = cancel)
            Text("What may others see?", style = titleLine(30), color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp).semantics { heading() })
            Text("Anyone who sees your home screen can read this widget.", fontSize = 17.sp, lineHeight = 25.sp, color = p.soft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 22.dp))
            // The widget itself, exactly as the home screen will draw it.
            Box(Modifier.padding(horizontal = 20.dp).fillMaxWidth().wrapContentWidth().widthIn(max = 420.dp).height(172.dp).clearAndSetSemantics { }.testTag("widget-look")) {
                said?.let { now -> AndroidView({ FrameLayout(it) }, Modifier.fillMaxSize(), update = { box -> box.removeAllViews(); box.addView(Widgets.answer(context, now, false, 172).apply(context, box)) }) }
            }
            Column(Modifier.padding(top = 12.dp).selectableGroup()) {
                Pick("Only that an answer is ready", "No words from your chats", !shows, "widget-private", R.drawable.gcai_glyph_locked) { shows = false }
                HorizontalDivider(color = p.line)
                Pick("The start of the answer", "With the name of the chat and its project", shows, "widget-shows", R.drawable.gcai_glyph_seen) { shows = true }
            }
        }
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 14.dp)) { GuideButton("Use this", "widget-use") { use(shows) } }
    }
}

/** From Help: puts one of the widgets on the home screen, if the home screen allows it. */
@Composable
internal fun ConnectedChatActivity.WidgetSheet() {
    if (!choosingWidget) return
    val p = palette
    val all = AppWidgetManager.getInstance(this)
    val can = all.isRequestPinAppWidgetSupported
    val close = { choosingWidget = false }
    Sheet("widget-sheet", close) {
        SheetTitle("Home screen widgets")
        if (!can) Text("Touch and hold an empty place on your home screen and choose Widgets. You find them under AI.", fontSize = 16.sp, lineHeight = 23.sp, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        listOf(Triple(R.drawable.gcai_glyph_sparkle, R.string.widget_ask to R.string.widget_ask_about, AskWidget::class.java), Triple(R.drawable.gcai_glyph_chat, R.string.widget_answer to R.string.widget_answer_about, AnswerWidget::class.java),
            Triple(R.drawable.gcai_glyph_cost, R.string.widget_today to R.string.widget_today_about, TodayWidget::class.java)).forEach { (icon, words, which) ->
            Row(Modifier.fillMaxWidth().then(if (can) Modifier.clickable(role = Role.Button, onClickLabel = "Add to home screen") { close(); all.requestPinAppWidget(ComponentName(this@WidgetSheet, which), null, null) } else Modifier)
                .testTag("widget-add").heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(icon, p.action, size = 26)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Text(getString(words.first), style = rowTitle, color = p.text)
                    Text(getString(words.second), style = rowDetail, color = p.soft)
                }
                if (can) Glyph(R.drawable.gcai_glyph_plus, p.soft, size = 22)
            }
        }
    }
}
