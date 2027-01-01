package com.goreecloud.ai.preview

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Android woke the app: a task's time came, the phone started again, or its clock changed. */
class TaskAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        val app = context.applicationContext
        Thread { try { Tasks.look(app) } finally { done.finish() } }.start()
    }
}

/** Asks the questions that are due, one after the other. Android starts it when there is a connection. */
class TaskJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Tasks.stopped = false
        Tasks.busy = true
        Thread {
            try { Tasks.work(applicationContext) }
            finally {
                Tasks.busy = false
                jobFinished(params, false)
                // Something may have become due, or asked for, while the last one ran. Android first has to see that this job ended.
                Thread.sleep(2000)
                Tasks.look(applicationContext)
            }
        }.start()
        return true
    }

    /** Android needs the phone back or the connection is gone. What was not started yet is still due. */
    override fun onStopJob(params: JobParameters): Boolean { Tasks.stop(); return true }
}

/**
 * Scheduled questions. Each goes out as an [Asking], with the same limits as a message in a chat.
 */
internal object Tasks {
    private const val ALARM = "com.goreecloud.ai.preview.TASK_TIME"
    private const val JOB = 19
    /** After this long a missed time is left out instead of made up for. */
    private val LATE: Duration = Duration.ofHours(6)
    private const val WINDOW = 10 * 60 * 1000L
    private val main = Handler(Looper.getMainLooper())
    @Volatile var stopped = false
    @Volatile var busy = false
    @Volatile private var now: Asking? = null

    /** The open screen of the same account, and what it shows. Only touched on the main thread. */
    private fun open(context: Context) = Accounts.screens[AccountSpace.id(context)]
    val running = mutableStateOf<String?>(null)
    val changes = mutableIntStateOf(0)

    fun zone(): ZoneId = ZoneId.systemDefault()

    /** Sets the next alarm and starts the work when something is already due. Safe to call at any moment, not on the main thread. */
    fun look(context: Context) {
        // One alarm for all accounts. A list that cannot be read now does not hold up the others.
        val tasks = try { Accounts.open(context) } catch (_: RuntimeException) { return }
            .flatMap { place -> try { TaskStore(place).use { it.list() } } catch (_: RuntimeException) { emptyList() } }
        val now = Instant.now()
        val next = TaskStore.next(tasks, now, zone())
        val alarms = context.getSystemService(AlarmManager::class.java)
        fun wake(which: Int) = PendingIntent.getBroadcast(context, which, Intent(context, TaskAlarm::class.java).setAction(ALARM), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // About on time is enough, so this needs no permission for exact alarms. The first comes within ten minutes but waits while
        // the phone sleeps deeply. The second also comes then, within an hour. Whichever is second finds nothing to do.
        if (next == null) { alarms.cancel(wake(0)); alarms.cancel(wake(1)) } else {
            alarms.setWindow(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), WINDOW, wake(0))
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), wake(1))
        }
        if (tasks.any { it.asked || it.on && Schedule.check(it.schedule, Instant.ofEpochMilli(it.looked), now, zone(), LATE) != Schedule.Now.NOTHING }) start(context)
    }

    private fun start(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        // Asking for the same job again would stop the one that is working.
        if (busy || jobs.getPendingJob(JOB) != null) return
        fun job(soon: Boolean) = JobInfo.Builder(JOB, ComponentName(context, TaskJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .apply { if (soon && Build.VERSION.SDK_INT >= 31) setExpedited(true) }.build()
        if (jobs.schedule(job(true)) != JobScheduler.RESULT_SUCCESS) jobs.schedule(job(false))
    }

    fun stop() {
        stopped = true
        now?.stop()
    }

    /** Runs on the job's own thread. */
    fun work(context: Context) = try { Accounts.open(context) } catch (_: RuntimeException) { emptyList() }.forEach { workFor(it) }

    /** The account whose task is being answered. */
    @Volatile var account: String? = null
        private set

    private fun workFor(context: Context) = try { account = AccountSpace.id(context); workIn(context) } finally { account = null }

    private fun workIn(context: Context) {
        val tried = HashSet<String>()
        while (!stopped) {
            val now = Instant.now()
            val task = try { TaskStore(context).use { it.list() } } catch (_: RuntimeException) { return }
                .firstOrNull { it.uid !in tried && (it.asked || it.on && Schedule.check(it.schedule, Instant.ofEpochMilli(it.looked), now, zone(), LATE) != Schedule.Now.NOTHING) } ?: return
            tried += task.uid
            val missed = !task.asked && Schedule.check(task.schedule, Instant.ofEpochMilli(task.looked), now, zone(), LATE) == Schedule.Now.MISSED
            if (!TaskStore(context).use { it.take(task, now.toEpochMilli(), zone()) }) continue
            main.post { running.value = task.uid; changes.intValue++ }
            val result = if (missed) TaskStore.Result(now.toEpochMilli(), TaskStore.State.MISSED, "", 0.0, null)
                else try { ask(context, task) } catch (_: RuntimeException) { TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FAILED, "", 0.0, null) }
            try { TaskStore(context).use { it.record(task.uid, now.toEpochMilli(), result) } } catch (_: RuntimeException) { }
            main.post { running.value = null; changes.intValue++ }
            Widgets.refresh(context)
            if (task.tell && result.state != TaskStore.State.STOPPED) main.post {
                // Nothing to say when the person is looking at the answer.
                if (result.chat.isEmpty() || open(context)?.showing(result.chat) != true) ReplyService.told(context, task.uid, result.state == TaskStore.State.ANSWERED, result.chat.ifEmpty { null })
            }
        }
    }

    private fun ask(context: Context, task: TaskStore.Task): TaskStore.Result {
        fun not(state: TaskStore.State) = TaskStore.Result(System.currentTimeMillis(), state, "", 0.0, null)
        val kept = context.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE)
        if (!kept.getBoolean("save_chats", true)) return not(TaskStore.State.NOT_SAVING)
        if (runBlocking { OwnAi.open(context) }.state.chosen == null) return not(TaskStore.State.NO_KEY)

        val library = ChatLibrary(context)
        val before = if (task.fresh || task.chat.isEmpty()) null else try { library.list().chats.firstOrNull { it.id == task.chat } } catch (_: IOException) { null }
        // A deleted, unreadable or full chat is not a reason to stop. The next answer starts a new one.
        val base = before?.let { try { library.load(it.id) } catch (_: IOException) { null } }?.takeUnless { it.full() } ?: OpenRouterHistory.empty()
        val chat = before?.takeIf { base.exchanges().isNotEmpty() }
        var instructions = ""
        var sources = emptyList<OpenRouterRequest.Source>()
        if (task.project != 0L) try {
            instructions = WorkspaceStore(context).use { it.read(task.project).instructions }
            val files = ProjectFiles(context)
            val listing = files.list(task.project)
            if (listing.unreadable > 0) return not(TaskStore.State.PROJECT)
            sources = listing.items.filter { it.on }.map { OpenRouterRequest.Source(it.name, files.text(it)) }
        } catch (_: Exception) { return not(TaskStore.State.PROJECT) }

        // Accounts that the person chose for this task, and of those only tools that are always allowed.
        val chosen = accounts(context, task.uid)
        val shelf = if (chosen.isEmpty()) null else ToolShelf(context).also { one -> one.minutesOf = { 0 } }
        val tools = try { shelf?.offerAlone(task.project, chosen) ?: ToolOffer.NONE } catch (_: Exception) { ToolOffer.NONE }
        val asking = Asking(context)
        now = asking
        val result = try { if (stopped) asking.stop(); asking.ask(Asking.Question(task.words, base, guide(chosen.isNotEmpty(), !tools.isEmpty), instructions, sources, task.asked, tools = tools, shelf = shelf, project = task.project)) } finally { now = null; shelf?.close() }
        val said = result.said; val run = result.run; val made = result.made
        if (said == null || run == null || made == null) return TaskStore.Result(System.currentTimeMillis(), result.state, "", result.cost, result.failure)
        val where = try { keep(context, library, task, chat, base, made, said, run) } catch (_: ChatLibrary.FullException) { return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FULL, "", result.cost, null) }
            catch (_: IOException) { return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FAILED, "", result.cost, null) }
        return TaskStore.Result(System.currentTimeMillis(), result.state, where, result.cost, result.failure)
    }

    /** The model is told the time and that nobody can answer it back. */
    private const val TOOLS = "task.tools."
    /** Which tool accounts a task may use. They belong to this phone, like the accounts themselves. */
    fun accounts(context: Context, task: String): Set<Long> = OwnAi.kept(context).getStringSet(TOOLS + task, null).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
    fun accounts(context: Context, task: String, chosen: Set<Long>) = OwnAi.kept(context).edit().let { if (chosen.isEmpty()) it.remove(TOOLS + task) else it.putStringSet(TOOLS + task, chosen.map { one -> one.toString() }.toSet()) }.apply()

    private fun guide(wanted: Boolean = false, tools: Boolean = false) = base() + (if (tools) "\n" + Levels.GUIDE else if (wanted) "\nThe user chose tools for this question, but none of them may be used without asking now. If the answer needs them, say that they can set a tool to Always allow in Plugins.\n" else "")
    private fun base() = "This question is asked automatically at a time the user chose. It is now " +
        ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy, h:mm a", Locale.US)) + " where they are. They read the answer later, so do not ask them anything first. Earlier messages, if there are any, are earlier answers to it.\n"

    /** Puts the answer in its chat and says which one that is. The open app is asked first, so neither writes over the other. */
    private fun keep(context: Context, library: ChatLibrary, task: TaskStore.Task, chat: ChatLibrary.Summary?, base: OpenRouterHistory, made: OpenRouterHistory, said: LocalTurnController.Snapshot, run: OpenRouterRun): String {
        val used = made.exchanges().last().used
        if (chat != null && Asking.follow(context, library, chat.id, base.exchanges().size, made)) return chat.id
        val now = System.currentTimeMillis()
        val title = if (task.fresh) task.title.take(60) + ", " + LocalDate.now().format(DateTimeFormatter.ofPattern("MMM d", Locale.US)) else task.title
        val id = ChatLibrary.newId()
        library.save(id, title, now, task.project, false, OpenRouterHistory.empty().appendNext(said, run, emptyList(), used))
        Asking.landed(context)
        return id
    }
}

/**
 * States that all screens share are made here, before the first page is drawn. If the background made one of them in the same
 * moment as a page was being drawn, Compose could not read it and the app would close.
 */
internal fun settleStates() { listOf(Tasks, Accounts, Hey, Keeping, SigningIn, ToolSigning).forEach { it.hashCode() } }
