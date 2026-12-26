package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** The widgets as Android draws them, from the same views the home screen gets. Refuses any other target. */
class WidgetLookTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }

    private fun texts(view: View): List<String> = when (view) {
        is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
        is TextView -> listOf(view.text.toString())
        else -> emptyList()
    } + listOfNotNull(view.contentDescription?.toString())

    /** Text that is cut off counts as a fault, except where the widget shortens an answer on purpose. */
    private fun cut(view: View): List<String> = when (view) {
        is ViewGroup -> (0 until view.childCount).flatMap { cut(view.getChildAt(it)) }
        is TextView -> if (view.isShown && view.text.isNotEmpty() && (view.layout == null || view.layout.height > view.height + 2 || view.id != R.id.widget_words && view.id != R.id.widget_title && (0 until view.lineCount).any { view.layout.getEllipsisCount(it) > 0 })) listOf(view.text.toString()) else emptyList()
        else -> emptyList()
    }

    /** Larger text may be shortened, but never shows half a line. */
    private fun halved(view: View): List<String> = when (view) {
        is ViewGroup -> (0 until view.childCount).flatMap { halved(view.getChildAt(it)) }
        is TextView -> if (view.visibility == View.VISIBLE && view.text.isNotEmpty() && (view.layout == null || view.layout.height > view.height + 2)) listOf(view.text.toString()) else emptyList()
        else -> emptyList()
    }

    private fun themed(night: Boolean, scale: Float): Context = app.createConfigurationContext(Configuration(app.resources.configuration).apply {
        uiMode = uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        fontScale = scale
    })

    private class Look(val views: RemoteViews, val wide: Int, val high: Int)

    private fun looks(context: Context): List<Look> {
        val home = Widgets.said(context, false)
        fun like(top: String, title: String, words: String, glyph: String?, gap: Float, icon: Int) = Widgets.Said(top, title, words, glyph, gap, icon, "Open", home.tap)
        fun answer(said: Widgets.Said, small: Boolean = false) = Look(Widgets.answer(context, said, small, if (small) 170 else 172), if (small) 170 else 350, if (small) 170 else 172)
        val forward = R.drawable.gcai_glyph_forward
        val day = Widgets.Day("6¢", "of 50¢", .12f, R.drawable.gcai_glyph_chats, "4 answers", "today", "Next task", "tomorrow, 7:00 AM", "Spent 6¢")
        fun options(high: Int) = android.os.Bundle().apply { putInt("appWidgetMinWidth", 350); putInt("appWidgetMaxHeight", high) }
        return listOf(
            Look(Widgets.ask(context, options(146)), 350, 146), Look(Widgets.ask(context, options(78)), 350, 78),
            answer(like("Garden, 7:02 AM", "What to plant in January", "Start leeks and onions indoors. Sow spinach under glass.", "plant", 0f, forward)),
            answer(like("7:02 AM", "What to plant in January", "", "plant", 0f, forward), true),
            answer(like("7:02 AM", "An answer is ready", "Open the app to read it.", "lockkey", 0f, forward)),
            answer(like("Your server", "Writing an answer", "Started at 7:00 AM.", null, 5f, R.drawable.gcai_glyph_stop_on)),
            answer(like("No answers yet", if (context.resources.configuration.fontScale < 1.25f) "What would you like to know?" else "Ask your first question", "", null, 0f, forward)),
            answer(like("AI is off", "Your chats are still here", "Turn AI on in the app’s settings.", null, 11f, forward)),
            Look(Widgets.today(context, day, false), 350, 146), Look(Widgets.today(context, day, true), 170, 170),
            Look(Widgets.today(context, Widgets.Day("50¢", "of 50¢", 1f, R.drawable.gcai_glyph_gift, "Limit reached", "free models come first", "Next task", "None planned", "Limit"), false), 350, 146),
            Look(Widgets.today(context, Widgets.Day("4", "answers", 0f, R.drawable.gcai_glyph_server, "Your server", "costs nothing", "Next task", "Wednesday, 10:30 AM", "4 answers"), false), 350, 146))
    }

    @Test fun everyWidgetIsDrawnInBothThemesAndWithLargeText() {
        val out = File(app.getExternalFilesDir(null), "widgets").apply { mkdirs() }
        for ((name, night, scale) in listOf(Triple("light", false, 1f), Triple("dark", true, 1f), Triple("large", false, 1.5f))) {
            val context = themed(night, scale)
            val unit = context.resources.displayMetrics.density
            fun px(dp: Int) = (dp * unit).toInt()
            val looks = looks(context)
            val sheet = Bitmap.createBitmap(px(740), px(14 + looks.chunked(2).sumOf { row -> row.maxOf { it.high } + 14 }), Bitmap.Config.ARGB_8888)
            val problems = ArrayList<String>()
            tools.runOnMainSync {
                val canvas = Canvas(sheet); canvas.drawColor(if (night) Color.rgb(34, 53, 90) else Color.rgb(169, 198, 218))
                var top = 14
                looks.chunked(2).forEach { row ->
                    row.forEachIndexed { index, look ->
                        val box = FrameLayout(context)
                        box.addView(look.views.apply(context, box))
                        box.measure(View.MeasureSpec.makeMeasureSpec(px(look.wide), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px(look.high), View.MeasureSpec.EXACTLY))
                        box.layout(0, 0, box.measuredWidth, box.measuredHeight)
                        problems += if (scale == 1f) cut(box) else halved(box)
                        box.findViewById<View>(R.id.widget_go)?.let { go -> val at = android.graphics.Rect(0, 0, go.width, go.height); box.offsetDescendantRectToMyCoords(go, at); if (go.height < px(52) || at.bottom > box.height) problems += "button of " + texts(box).joinToString() }
                        canvas.save(); canvas.translate(px(14 + index * 364).toFloat(), px(top).toFloat()); box.draw(canvas); canvas.restore()
                    }
                    top += row.maxOf { it.high } + 14
                }
            }
            File(out, "$name.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertEquals("Cut off in $name", emptyList<String>(), problems)
        }
    }

    @Test fun nothingFromAChatIsShownUntilThePersonAllowsIt() {
        val chat = ChatLibrary(app).list().chats.maxByOrNull { it.updatedAt }!!
        val names = WorkspaceStore(app).use { it.projects() }.map { it.name }
        tools.runOnMainSync {
            fun said(shows: Boolean): List<String> { val box = FrameLayout(app); return texts(Widgets.answer(app, Widgets.said(app, shows), false, 172).apply(app, box)) }
            val quiet = said(false).joinToString(" ")
            assertTrue(quiet, "An answer is ready" in quiet)
            (names + chat.title).forEach { assertFalse("$it is on the home screen", it in quiet) }
            assertTrue(said(true).any { it == HomePlan.headline(chat.title) })
        }
        assertFalse("Every new widget starts private", Widgets.shows(app, 12_345))
        Widgets.show(app, 12_345, true); assertTrue(Widgets.shows(app, 12_345))
        Widgets.forget(app, intArrayOf(12_345)); assertFalse("A removed widget leaves nothing behind", Widgets.shows(app, 12_345))
    }

    @Test fun thePhoneOffersThreeWidgets() {
        val offered = android.appwidget.AppWidgetManager.getInstance(app).installedProviders.filter { it.provider.packageName == app.packageName }
        assertEquals(setOf("Ask", "Latest answer", "Today"), offered.map { it.loadLabel(app.packageManager) }.toSet())
    }
}

/** What a tap on a widget opens. Runs after the walk, on a phone without any AI. */
class WidgetTapTest {
    @Test fun aTapOpensWhatTheWidgetSays() {
        val tools = InstrumentationRegistry.getInstrumentation()
        val app = tools.targetContext
        assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture"))
        for ((what, page) in listOf(Widgets.PROMPTS to ConnectedChatActivity.Page.PROMPTS, Widgets.TYPE to ConnectedChatActivity.Page.CHAT, Widgets.SETTINGS to ConnectedChatActivity.Page.AI, Widgets.TALK to ConnectedChatActivity.Page.AI)) {
            val screen = tools.startActivitySync(Intent(app, ConnectedChatActivity::class.java).putExtra(Widgets.DO, what).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as ConnectedChatActivity
            for (go in 0 until 40) { if (screen.page == page && screen.wantedDo == null) break; Thread.sleep(250) }
            assertNull(what, screen.wantedDo)
            assertEquals(what, page, screen.page)
            tools.runOnMainSync { screen.finish() }
        }
    }
}
