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
import com.goreecloud.ui.material3.GoreeAiProvider
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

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
 * Scheduled questions. They go the same way as a message in a chat: through the Smart Router, with the same privacy and
 * price limits and the same daily limit. No tools, no pictures and no private chats.
 */
internal object Tasks {
    private const val ALARM = "com.goreecloud.ai.preview.TASK_TIME"
    private const val JOB = 19
    /** After this long a missed time is left out instead of made up for. */
    private val LATE: Duration = Duration.ofHours(6)
    private const val WINDOW = 10 * 60 * 1000L
    /** Earlier answers of the same task that go along, so it can avoid repeating itself. */
    private const val CONTEXT = 12_288
    private val main = Handler(Looper.getMainLooper())
    @Volatile var stopped = false
    @Volatile var busy = false
    @Volatile private var turn: Pair<LocalTurnSession, Long>? = null

    /** The open screen of the same account, and what it shows. Only touched on the main thread. */
    private fun open(context: Context) = Accounts.screens[AccountSpace.id(context)]
    val running = mutableStateOf<String?>(null)
    val changes = mutableIntStateOf(0)

    fun zone(): ZoneId = ZoneId.systemDefault()

    /** Sets the next alarm and starts the work when something is already due. Safe to call at any moment, not on the main thread. */
    fun look(context: Context) {
        // One alarm for all accounts. A list that cannot be read now does not hold up the others.
        val tasks = try { Accounts.every(context) } catch (_: RuntimeException) { return }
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
        turn?.let { (session, id) -> session.cancel(id) }
    }

    /** Runs on the job's own thread. */
    fun work(context: Context) = try { Accounts.every(context) } catch (_: RuntimeException) { emptyList() }.forEach { workFor(it) }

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
        val day = RouterDay(kept)
        if (!kept.getBoolean("save_chats", true)) return not(TaskStore.State.NOT_SAVING)
        val ai = runBlocking { OwnAi.open(context) }
        OwnAi.readPicks(context, ai)
        val mixed = OwnAi.picking(ai)
        if (ai.state.chosen == null) return not(TaskStore.State.NO_KEY)
        // Nobody is there to decide, so nothing is spent past the limit. Free models may still answer when the choice is left to the app. Asked by hand it works like a message: low-cost models only.
        val chosen = RouterMode.named(kept.getString("router_mode", null))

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

        val log = RouterLog(context)
        var choice = SmartRouter.choose(task.words, sources.sumOf { it.text.toByteArray().size }, workBefore(base), log.read(), day.ceiling(), day.over(), false, null)
        val known = OwnAi.model(context)
        var own = if (!mixed) ai.state.chosen == GoreeAiProvider.GoreeCloudAi else base.recentFor(task.words, maxOf(CONTEXT, task.words.toByteArray().size)).let { along -> HomeOrAway.decide(
            HomeOrAway.Server(known?.id, known?.view ?: 0, true, false, kept.getFloat("server_pace", 0f).toDouble()), HomeOrAway.Message(choice.kind, OpenRouterHistory.size(task.words) + along.exchanges().sumOf { OpenRouterHistory.size(it.prompt) + OpenRouterHistory.size(it.reply) },
                sources.sumOf { it.text.toByteArray().size }, false, false, false, false), log.read(), day.over()).home }
        var passed = false
        if (!own && day.over() && !task.asked && chosen != RouterMode.FREE && chosen != RouterMode.PICK) return not(TaskStore.State.LIMIT)
        var mode = chosen.forMessage(choice.kind, false, day.over()).let { if (it.slug == null) RouterMode.SMART else it }
        val worker = Executors.newSingleThreadExecutor()
        val stopper = Executors.newSingleThreadScheduledExecutor()
        val session = LocalTurnSession()
        var cost = 0.0
        try {
            var go = 0
            while (go <= 2) {
                val request = if (own) OwnAi.model(context).let { model -> OpenRouterRequest.forServer(model?.id.orEmpty(), task.words, base.recentFor(task.words, maxOf(minOf(CONTEXT, ServerModels.room(model?.view ?: 0)), task.words.toByteArray().size)), instructions, sources, OpenRouterRequest.Extras.NONE, guide()) }
                    else OpenRouterRequest.automatic(task.words, base.recentFor(task.words, maxOf(CONTEXT, task.words.toByteArray().size)), instructions, sources, OpenRouterRequest.Extras.NONE,
                    choice.level, choice.avoid, SmartRouter.replyLimit(choice.kind), guide(), true)
                    .routedBy(mode, "", kept.getBoolean("free_keeps_data", false))
                val call = OwnAi.call(ai, request, worker, stopper)
                val id = session.start(task.words, call)
                turn = session to id
                if (stopped) session.cancel(id)
                while (session.snapshot().phase == LocalTurnController.Phase.RUNNING) Thread.sleep(150)
                turn = null
                val said = session.snapshot()
                val run = call.run()
                if (run.cost > 0) { cost += run.cost; day.add(run.cost) }
                if (said.phase == LocalTurnController.Phase.COMPLETE) {
                    val made = base.appendNext(said, run)
                    day.answered()
                    if (own) learn(context, SmartRouter.Entry(System.currentTimeMillis(), choice.kind, choice.level, ServerModels.answered(run.model.ifEmpty { known?.id ?: "model" }), 0.0, SmartRouter.Outcome.KEPT))
                    if (!own && mode != RouterMode.FREE) learn(context, SmartRouter.Entry(System.currentTimeMillis(), choice.kind, choice.level, run.model.orEmpty(), run.cost, SmartRouter.Outcome.KEPT))
                    val where = try { keep(context, library, task, chat, base, made, said, run) } catch (_: ChatLibrary.FullException) { return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FULL, "", cost, null) }
                        catch (_: IOException) { return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FAILED, "", cost, null) }
                    return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.ANSWERED, where, cost, null)
                }
                if (said.phase == LocalTurnController.Phase.CANCELLED) return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.STOPPED, "", cost, null)
                // Left to the app, the other AI is asked once when there was no answer at all. Otherwise nobody else is.
                fun over(): Boolean {
                    if (!mixed || passed || said.reply.isNotEmpty() || !own && !HomeOrAway.fits(known?.view ?: 0, OpenRouterHistory.size(task.words), sources.sumOf { it.text.toByteArray().size })) return false
                    passed = true; own = !own; go = 0; session.clear()
                    return true
                }
                if (own && over()) continue
                if (own) return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FAILED, "", 0.0, said.failure)
                if (mode == RouterMode.FREE) {
                    // Past the limit only free models were allowed. A person who asked by hand gets a low-cost one instead.
                    if (over()) continue
                    if (chosen != RouterMode.PICK) return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FAILED, "", cost, said.failure)
                    if (!task.asked) return not(TaskStore.State.LIMIT)
                    if (go == 2 || said.reply.isNotEmpty()) return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FAILED, "", cost, said.failure)
                    mode = RouterMode.SMART
                    go++
                    session.clear()
                    continue
                }
                val next = if (go < 2 && said.reply.isEmpty()) nextTry(choice, said.failure, day) else null
                if (next == null && over()) continue
                if (next == null) return TaskStore.Result(System.currentTimeMillis(), TaskStore.State.FAILED, "", cost, said.failure)
                choice = next
                go++
                session.clear()
            }
        } finally { turn = null; worker.shutdownNow(); stopper.shutdown() }
        return not(TaskStore.State.FAILED)
    }

    /** The model is told the time and that nobody can answer it back. */
    private fun guide() = "This question is asked automatically at a time the user chose. It is now " +
        ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy, h:mm a", Locale.US)) + " where they are. They read the answer later, so do not ask them anything first. Earlier messages, if there are any, are earlier answers to it.\n"

    /** Puts the answer in its chat and says which one that is. The open app is asked first, so neither writes over the other. */
    private fun keep(context: Context, library: ChatLibrary, task: TaskStore.Task, chat: ChatLibrary.Summary?, base: OpenRouterHistory, made: OpenRouterHistory, said: LocalTurnController.Snapshot, run: OpenRouterRun): String {
        var place = 0
        if (chat != null) {
            val asked = CountDownLatch(1)
            main.post { place = open(context)?.takesAnswer(chat.id, base.exchanges().size, made) ?: 0; asked.countDown() }
            asked.await(10, TimeUnit.SECONDS)
        }
        if (place == 1 && chat != null) return chat.id
        val now = System.currentTimeMillis()
        if (chat != null && place == 0) {
            // Read again: it may have been renamed, moved or continued since the question went out.
            val latest = library.list().chats.firstOrNull { it.id == chat.id }
            if (latest != null && library.load(latest.id).exchanges().size == base.exchanges().size) {
                library.save(latest.id, latest.title, now, latest.project, latest.pinned, made)
                main.post { open(context)?.landed() }
                return latest.id
            }
        }
        val title = if (task.fresh) task.title.take(60) + ", " + LocalDate.now().format(DateTimeFormatter.ofPattern("MMM d", Locale.US)) else task.title
        val id = ChatLibrary.newId()
        library.save(id, title, now, task.project, false, OpenRouterHistory.empty().appendNext(said, run))
        main.post { open(context)?.landed() }
        return id
    }

    private fun learn(context: Context, entry: SmartRouter.Entry) = main.post {
        val here = open(context)
        if (here != null) here.learned(entry)
        else Thread { val log = RouterLog(context); try { log.write(log.read() + entry) } catch (_: IOException) { } }.start()
    }
}
