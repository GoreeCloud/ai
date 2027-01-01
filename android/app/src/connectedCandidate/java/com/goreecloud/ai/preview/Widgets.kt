package com.goreecloud.ai.preview

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.os.Bundle
import android.text.format.DateFormat
import android.view.View
import android.widget.RemoteViews
import androidx.compose.ui.graphics.asAndroidPath
import com.goreecloud.ui.material3.GoreeAiProvider
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.runBlocking

/**
 * The three widgets for the home screen. Other people can see a home screen, so a widget says only that an answer is
 * there until the person allows more. Everything is read on this phone when it is drawn. Nothing is sent for a widget.
 */
internal object Widgets {
    const val DO = "widget"
    const val NONE = "None planned"
    const val TYPE = "type"
    const val TALK = "talk"
    const val CAMERA = "camera"
    const val FILE = "file"
    const val PROMPTS = "prompts"
    const val SETTINGS = "ai"
    const val HEY = "hey"
    /** By account, since when an answer is being written. Only this process can know, and after it ended nothing is written. */
    private class Writing(val since: Long, val by: String)
    private val writing = java.util.concurrent.ConcurrentHashMap<String, Writing>()
    fun writes(context: Context, since: Long, by: String) { writing[AccountSpace.id(context)] = Writing(since, by) }
    fun wrote(context: Context) { writing.remove(AccountSpace.id(context)) }

    private fun kept(context: Context) = context.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE)
    fun shows(context: Context, id: Int) = kept(context).getBoolean("widget_shows_$id", false)
    fun show(context: Context, id: Int, on: Boolean) = kept(context).edit().putBoolean("widget_shows_$id", on).apply()
    fun forget(context: Context, ids: IntArray) = Accounts.every(context).forEach { place -> kept(place).edit().apply { ids.forEach { remove("widget_shows_$it") } }.apply() }

    /** Draws every placed widget again, for the account in use. Whether one shows words is asked for each account. Safe to call at any moment, from any thread. */
    fun refresh(context: Context) {
        val app = Accounts.now(context)
        val all = AppWidgetManager.getInstance(app) ?: return
        val answers = all.getAppWidgetIds(ComponentName(app, AnswerWidget::class.java))
        val today = all.getAppWidgetIds(ComponentName(app, TodayWidget::class.java))
        if (answers.isEmpty() && today.isEmpty()) return
        Thread { draw(app, all, answers) { id, options -> answer(app, id, options) }; draw(app, all, today) { _, options -> today(app, options) } }.start()
    }

    fun draw(context: Context, all: AppWidgetManager, ids: IntArray, make: (Int, Bundle) -> RemoteViews) = ids.forEach { id ->
        // A widget that was just removed, or storage that cannot be read now, is not a reason to stop the others.
        try { all.updateAppWidget(id, make(id, all.getAppWidgetOptions(id))) } catch (_: RuntimeException) { }
    }

    private fun wide(options: Bundle) = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 300)
    private fun high(options: Bundle) = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 170)

    private fun open(context: Context, code: Int, fill: Intent.() -> Unit): PendingIntent = PendingIntent.getActivity(context, 500 + code,
        Intent(context, ConnectedChatActivity::class.java).setAction("widget.$code").putExtra(Accounts.ACCOUNT, AccountSpace.id(context)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).apply(fill),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun start(context: Context, code: Int, what: String) = open(context, code) { putExtra(DO, what) }

    // ---------------------------------------------------------------- Ask

    fun ask(context: Context, options: Bundle): RemoteViews {
        val slim = high(options) < 110 || wide(options) < 230
        val views = RemoteViews(context.packageName, if (slim) R.layout.widget_ask_slim else R.layout.widget_ask)
        views.setOnClickPendingIntent(R.id.widget_type, start(context, 1, TYPE))
        views.setOnClickPendingIntent(R.id.widget_talk, start(context, 2, TALK))
        if (!slim) {
            views.setOnClickPendingIntent(R.id.widget_camera, start(context, 3, CAMERA))
            views.setOnClickPendingIntent(R.id.widget_file, start(context, 4, FILE))
            views.setOnClickPendingIntent(R.id.widget_prompts, start(context, 5, PROMPTS))
        }
        return views
    }

    // ---------------------------------------------------------------- Latest answer

    /** What the widget says. [glyph] is a project's picture, a lock, or null for the app's own mark drawn with [gap]. */
    class Said(val top: String, val title: String, val words: String, val glyph: String?, val gap: Float, val icon: Int, val does: String, val tap: PendingIntent, val open: PendingIntent = tap)

    fun said(context: Context, shows: Boolean): Said {
        if (Sessions.locked(context)) return Said("Signed out", "Your answers are locked", "Open the app to sign in.", "lockkey", 0f, R.drawable.gcai_glyph_forward, "Open the app", open(context, 10) {})
        val ai = runBlocking { OwnAi.open(context) }
        val since = writing[AccountSpace.id(context)]
        val home = open(context, 10) {}
        if (since != null) return Said(since.by, "Writing an answer", "Started at " + clock(context, since.since) + ".", null, 5f, R.drawable.gcai_glyph_stop_on, "Stop writing", ReplyService.stopping(context), home)
        if (ai.state.chosen == null) return Said("AI is off", "Your chats are still here", "Turn AI on in the app’s settings.", null, 11f, R.drawable.gcai_glyph_forward, "Open the AI settings", start(context, 11, SETTINGS), home)
        val library = ChatLibrary(context)
        val chat = try { library.list().chats.filter { !it.archived }.maxByOrNull { it.updatedAt } } catch (_: IOException) { null }
            ?: return Said("No answers yet", if (context.resources.configuration.fontScale < 1.25f) "What would you like to know?" else "Ask your first question", "", null, 0f, R.drawable.gcai_glyph_forward, "Ask something", start(context, 12, TYPE))
        val tap = open(context, 13) { putExtra(ReplyService.CHAT, chat.id) }
        val time = clock(context, chat.updatedAt)
        if (!shows) return if (chat.updatedAt > kept(context).getLong("read_at", 0L)) Said(time, "An answer is ready", "Open the app to read it.", "lockkey", 0f, R.drawable.gcai_glyph_forward, "Open the answer", tap)
            else Said("Last answer: $time", "Nothing new to read", "Open the app to go on.", null, 0f, R.drawable.gcai_glyph_forward, "Open the app", home)
        val project = if (chat.project == 0L) null else try { WorkspaceStore(context).use { it.projects() }.firstOrNull { it.id == chat.project } } catch (_: RuntimeException) { null }
        val words = try { library.load(chat.id).exchanges().lastOrNull()?.let { if (it.drawn.isNotEmpty()) "A picture is ready." else Made.gist(it.reply) } } catch (_: IOException) { null }.orEmpty()
        return Said(listOfNotNull(project?.name, time).joinToString(", "), HomePlan.headline(chat.title), words, project?.glyph, 0f, R.drawable.gcai_glyph_forward, "Open the answer", tap)
    }

    fun answer(context: Context, id: Int, options: Bundle) = answer(context, said(context, shows(context, id)), wide(options) < 230, high(options))

    fun answer(context: Context, said: Said, small: Boolean, high: Int): RemoteViews {
        val views = RemoteViews(context.packageName, if (small) R.layout.widget_answer_small else R.layout.widget_answer)
        views.setTextViewText(R.id.widget_when, said.top)
        views.setTextViewText(R.id.widget_title, said.title)
        views.setTextViewText(R.id.widget_words, if (small) "" else said.words)
        val lines = WidgetWords.lines(high, context.resources.configuration.fontScale, small, said.words.isNotEmpty())
        views.setViewVisibility(R.id.widget_when, if (lines[0] == 0) View.GONE else View.VISIBLE)
        views.setInt(R.id.widget_title, "setMaxLines", lines[1])
        views.setInt(R.id.widget_words, "setMaxLines", lines[2])
        views.setImageViewBitmap(R.id.widget_art, art(context, said.glyph, said.gap, if (small) 140 else 190, if (small) 130 else 172, small))
        views.setImageViewResource(R.id.widget_go, said.icon)
        views.setContentDescription(R.id.widget_go, said.does)
        views.setOnClickPendingIntent(R.id.widget_go, said.tap)
        views.setOnClickPendingIntent(R.id.widget_open, said.open)
        return views
    }

    private fun clock(context: Context, at: Long): String {
        val day = Instant.ofEpochMilli(at).atZone(Tasks.zone()).toLocalDate()
        return when (ChronoUnit.DAYS.between(day, LocalDate.now(Tasks.zone()))) {
            0L -> DateFormat.getTimeFormat(context).format(Date(at))
            1L -> "Yesterday"
            else -> day.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
        }
    }

    /** The large quiet picture in the corner. One light tint for both themes, so nothing is wrong right after night begins. */
    private fun art(context: Context, glyph: String?, gap: Float, wide: Int, high: Int, small: Boolean): Bitmap {
        val unit = context.resources.displayMetrics.density.coerceAtMost(2.5f)
        val bitmap = Bitmap.createBitmap((wide * unit).toInt(), (high * unit).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(unit, unit)
        val round = Path().apply { moveTo(0f, 0f); lineTo(wide - 30f, 0f); quadTo(wide.toFloat(), 0f, wide.toFloat(), 30f); lineTo(wide.toFloat(), high.toFloat()); lineTo(0f, high.toFloat()); close() }
        canvas.clipPath(round)
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2B8FE0BC }
        val side = if (small) 150f else 190f
        if (glyph != null) {
            val path = Path(ProjectIcons.find(context, glyph).path.asAndroidPath())
            path.transform(Matrix().apply { setScale(side / 256f, side / 256f); postTranslate(wide - side + 34f, if (small) -26f else -30f); postRotate(-10f, wide - side / 2 + 34f, side / 2 - 28f) })
            canvas.drawPath(path, ink)
        } else {
            canvas.translate(wide - side * .85f, if (small) -14f else -24f)
            canvas.scale(side / 64f, side / 64f); canvas.translate(-22f, -22f)
            // Drawn as one shape, so that the strands do not get brighter where they meet.
            val line = Paint(ink).apply { style = Paint.Style.STROKE; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
            val whole = Path()
            fun strand(path: Path, by: Float) { val moved = Path(path); moved.offset(by, by * .55f); val filled = Path(); line.getFillPath(moved, filled); whole.op(filled, Path.Op.UNION) }
            strand(markOne.asAndroidPath(), -gap); strand(markTwo.asAndroidPath(), gap)
            whole.op(markSpark.asAndroidPath(), Path.Op.UNION)
            canvas.drawPath(whole, ink)
        }
        return bitmap
    }

    // ---------------------------------------------------------------- Today

    /** Numbers only. [share] is how much of the daily limit is used, from 0 to 1. */
    class Day(val big: String, val under: String, val share: Float, val icon: Int, val first: String, val firstMore: String, val second: String, val secondMore: String, val spoken: String)

    fun day(context: Context): Day {
        if (Sessions.locked(context)) return Day("–", "signed out", 0f, R.drawable.gcai_glyph_locked, "Signed out", "open the app", "Next task", "waits for you", "Signed out")
        val kept = kept(context)
        val day = RouterDay(kept)
        val ai = runBlocking { OwnAi.open(context) }
        val own = ai.state.chosen == GoreeAiProvider.GoreeCloudAi && !(kept.getBoolean("pick_for_me", false) && ai.state.saved.size == 2)
        val count = day.answers()
        val next = try { TaskStore(context).use { TaskStore.next(it.list(), Instant.now(), Tasks.zone()) } } catch (_: RuntimeException) { null }
        val soon = if (next == null) NONE else next.atZone(Tasks.zone()).toLocalDate().let { on ->
            val time = DateFormat.getTimeFormat(context).format(Date(next.toEpochMilli()))
            when (ChronoUnit.DAYS.between(LocalDate.now(Tasks.zone()), on)) { 0L -> "today, $time"; 1L -> "tomorrow, $time"; else -> on.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)) + ", $time" } }
        if (own) return Day("$count", if (count == 1) "answer" else "answers", 0f, R.drawable.gcai_glyph_server, "Your server", "costs nothing", "Next task", soon, WidgetWords.answers(count) + " today, from your server")
        val spent = day.spent(); val limit = day.limit()
        val said = WidgetWords.money(spent) + " " + WidgetWords.limit(limit)
        return if (day.over()) Day(WidgetWords.money(spent), WidgetWords.limit(limit), 1f, R.drawable.gcai_glyph_gift, "Limit reached", "free models come first", "Next task", soon, "Daily limit reached: $said")
            else Day(WidgetWords.money(spent), WidgetWords.limit(limit), WidgetWords.share(spent, limit), R.drawable.gcai_glyph_chats, WidgetWords.answers(count), "today", "Next task", soon, "Spent $said, " + WidgetWords.answers(count).lowercase(Locale.US) + " today")
    }

    fun today(context: Context, options: Bundle) = today(context, day(context), wide(options) < 230)

    fun today(context: Context, day: Day, small: Boolean): RemoteViews {
        val views = RemoteViews(context.packageName, if (small) R.layout.widget_today_small else R.layout.widget_today)
        views.setTextViewText(R.id.widget_spent, day.big)
        views.setTextViewText(R.id.widget_limit, day.under)
        if (day.share > 0) { views.setImageViewBitmap(R.id.widget_share, edge(context, day.share)); views.setViewVisibility(R.id.widget_share, View.VISIBLE) } else views.setViewVisibility(R.id.widget_share, View.INVISIBLE)
        if (!small) {
            views.setImageViewResource(R.id.widget_first_icon, day.icon)
            views.setTextViewText(R.id.widget_first, day.first)
            views.setTextViewText(R.id.widget_first_more, day.firstMore)
            views.setTextViewText(R.id.widget_second, day.second)
            // With large text there is no room for four lines: the time of the next task is worth more than its heading.
            val large = context.resources.configuration.fontScale >= 1.25f
            views.setViewVisibility(R.id.widget_first_more, if (large) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.widget_second, if (large) View.GONE else View.VISIBLE)
            views.setInt(R.id.widget_second_more, "setMaxLines", if (large) 2 else 1)
            views.setTextViewText(R.id.widget_second_more, if (!large) day.secondMore else if (day.secondMore == NONE) "No task planned" else day.secondMore.replaceFirstChar { it.uppercase() })
        }
        views.setContentDescription(R.id.widget_open, day.spoken + ". " + day.second + ": " + day.secondMore)
        views.setOnClickPendingIntent(R.id.widget_open, open(context, 20) {})
        return views
    }

    /** The app's diamond, filled around its edge from the top. The layout gives it the color of the theme. */
    private fun edge(context: Context, share: Float): Bitmap {
        val side = (134 * context.resources.displayMetrics.density.coerceAtMost(3f)).toInt()
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(side / 100f, side / 100f); canvas.rotate(45f, 50f, 50f)
        // Turned by 45 degrees, the middle of the upper left corner is the top of the diamond.
        val whole = Path().apply { arcTo(17f, 17f, 55f, 55f, 225f, 45f, true); arcTo(45f, 17f, 83f, 55f, 270f, 90f, false); arcTo(45f, 45f, 83f, 83f, 0f, 90f, false); arcTo(17f, 45f, 55f, 83f, 90f, 90f, false); arcTo(17f, 17f, 55f, 55f, 180f, 45f, false) }
        val part = Path(); val measure = PathMeasure(whole, false)
        measure.getSegment(0f, measure.length * share, part, true)
        canvas.drawPath(part, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -0x1000000; style = Paint.Style.STROKE; strokeWidth = 6f; strokeCap = Paint.Cap.ROUND })
        return bitmap
    }
}

/** Android calls this, nobody else. Reading storage happens away from the main thread. */
internal abstract class DrawnWidget : AppWidgetProvider() {
    protected abstract fun make(context: Context, id: Int, options: Bundle): RemoteViews
    override fun onUpdate(context: Context, all: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Thread { try { Accounts.now(context).let { place -> Widgets.draw(place, all, ids) { id, options -> make(place, id, options) } } } finally { pending?.finish() } }.start()
    }
    override fun onAppWidgetOptionsChanged(context: Context, all: AppWidgetManager, id: Int, options: Bundle) = onUpdate(context, all, intArrayOf(id))
}

internal class AskWidget : DrawnWidget() { override fun make(context: Context, id: Int, options: Bundle) = Widgets.ask(context, options) }
internal class TodayWidget : DrawnWidget() { override fun make(context: Context, id: Int, options: Bundle) = Widgets.today(context, options) }
internal class AnswerWidget : DrawnWidget() {
    override fun make(context: Context, id: Int, options: Bundle) = Widgets.answer(context, id, options)
    // The next widget with this number starts private again.
    override fun onDeleted(context: Context, ids: IntArray) = Widgets.forget(context, ids)
}
