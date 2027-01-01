package com.goreecloud.ai.preview

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.goreecloud.ui.material3.GoreeAiProvider
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One question that is asked away from the chat page: a scheduled one, or one that was called out. It goes the same way
 * as a message in a chat: through the Smart Router, with the same privacy and price limits and the same daily limit.
 * No pictures and no private chats. Tools only for a task that may use them, and only those that are always allowed.
 */
internal class Asking(private val context: Context) {
    class Question(val words: String, val base: OpenRouterHistory, val guide: String, val instructions: String = "", val sources: List<OpenRouterRequest.Source> = emptyList(),
        /** Somebody asked it right now. Past the daily limit it may then still go to a low-cost model, like a message. */
        val byHand: Boolean = false,
        /** Earlier messages that go along, in bytes. */
        val along: Int = CONTEXT,
        /** Tools that need no answer from anybody, and where they are used. */
        val tools: ToolOffer = ToolOffer.NONE, val shelf: ToolShelf? = null, val project: Long = 0L)
    /** [said], [run] and [made] are there once it was answered. */
    class Outcome(val state: TaskStore.State, val cost: Double = 0.0, val failure: LocalTurnController.Failure? = null, val own: Boolean = false,
        val said: LocalTurnController.Snapshot? = null, val run: OpenRouterRun? = null, val made: OpenRouterHistory? = null)

    @Volatile private var turn: Pair<LocalTurnSession, Long>? = null
    @Volatile private var stopped = false

    fun stop() { stopped = true; turn?.let { (session, id) -> session.cancel(id) } }

    /** Blocks until there is an answer or none will come. [grows] is told what is there so far. */
    fun ask(question: Question, grows: (LocalTurnController.Snapshot) -> Unit = { }): Outcome {
        val words = question.words; val base = question.base; val sources = question.sources
        val kept = OwnAi.kept(context)
        val day = RouterDay(kept)
        val ai = runBlocking { OwnAi.open(context) }
        OwnAi.readPicks(context, ai)
        val mixed = OwnAi.picking(ai)
        if (ai.state.chosen == null) return Outcome(TaskStore.State.NO_KEY)
        // Nobody is there to decide, so nothing is spent past the limit. Free models may still answer when the choice is left to the app. Asked by hand it works like a message: low-cost models only.
        val chosen = RouterMode.named(kept.getString("router_mode", null))
        val size = sources.sumOf { it.text.toByteArray().size }
        val log = RouterLog(context)
        var choice = SmartRouter.choose(words, size, workBefore(base), log.read(), day.ceiling(), day.over(), false, null)
        val known = OwnAi.model(context)
        fun before(most: Int) = base.recentFor(words, maxOf(most, words.toByteArray().size))
        var own = if (!mixed) ai.state.chosen == GoreeAiProvider.GoreeCloudAi else before(question.along).let { along -> HomeOrAway.decide(
            HomeOrAway.Server(known?.id, known?.view ?: 0, true, false, kept.getFloat("server_pace", 0f).toDouble()), HomeOrAway.Message(choice.kind, OpenRouterHistory.size(words) + along.exchanges().sumOf { OpenRouterHistory.size(it.prompt) + OpenRouterHistory.size(it.reply) },
                size, false, false, false, false), log.read(), day.over()).home }
        // Only OpenRouter's models are asked to use tools. Without it the task is answered without them.
        val tools = if (own && !mixed) ToolOffer.NONE else question.tools
        if (!tools.isEmpty) own = false
        var hands: ToolShelf.Turn? = null
        fun touched() = hands?.uses?.any { it.reached() } == true
        var passed = !tools.isEmpty
        if (!own && day.over() && !question.byHand && chosen != RouterMode.FREE && chosen != RouterMode.PICK) return Outcome(TaskStore.State.LIMIT)
        var mode = chosen.forMessage(choice.kind, false, day.over()).let { if (it.slug == null) RouterMode.SMART else it }
        val worker = Executors.newSingleThreadExecutor()
        val stopper = Executors.newSingleThreadScheduledExecutor()
        val session = LocalTurnSession()
        var cost = 0.0
        try {
            var go = 0
            while (go <= 2) {
                val request = if (own) OwnAi.model(context).let { model -> OpenRouterRequest.forServer(model?.id.orEmpty(), words, before(minOf(question.along, ServerModels.room(model?.view ?: 0))), question.instructions, sources, OpenRouterRequest.Extras.NONE, question.guide) }
                    else OpenRouterRequest.automatic(words, before(question.along), question.instructions, sources, OpenRouterRequest.Extras.NONE,
                    choice.level, choice.avoid, SmartRouter.replyLimit(choice.kind), question.guide, true)
                    .routedBy(mode, "").letKeep(DataRule.read(kept.getString(DataRule.KEPT, null)).lets(false, mode == RouterMode.FREE)).offering(tools)
                val call = OwnAi.call(ai, request, worker, stopper)
                hands = if (tools.isEmpty) null else question.shelf!!.Turn(tools, question.project, alone = true).also { call.withTools(it) { OwnAi.Line(ai, GoreeAiProvider.OpenRouter) } }
                val id = session.start(words, call)
                turn = session to id
                if (stopped) session.cancel(id)
                var length = -1
                while (true) {
                    val now = session.snapshot()
                    if (now.reply.length != length) { length = now.reply.length; grows(now) }
                    if (now.phase != LocalTurnController.Phase.RUNNING) break
                    Thread.sleep(PACE)
                }
                turn = null
                val said = session.snapshot()
                val run = call.run()
                if (run.cost > 0) { cost += run.cost; day.add(run.cost) }
                if (said.phase == LocalTurnController.Phase.COMPLETE) {
                    val made = base.appendNext(said, run, emptyList(), hands?.uses?.toList().orEmpty())
                    day.answered()
                    if (own) learn(SmartRouter.Entry(System.currentTimeMillis(), choice.kind, choice.level, ServerModels.answered(run.model.ifEmpty { known?.id ?: "model" }), 0.0, SmartRouter.Outcome.KEPT))
                    if (!own && mode != RouterMode.FREE) learn(SmartRouter.Entry(System.currentTimeMillis(), choice.kind, choice.level, run.model.orEmpty(), run.cost, SmartRouter.Outcome.KEPT))
                    return Outcome(TaskStore.State.ANSWERED, cost, null, own, said, run, made)
                }
                // A tool may have done something. That is kept in the chat, and nothing is tried a second time.
                if (touched()) {
                    val stopped1 = said.phase == LocalTurnController.Phase.CANCELLED
                    val words1 = said.reply.trimEnd() + (if (said.reply.isBlank()) "" else "\n\n") + (if (stopped1) "This was stopped." else "No complete answer came back.") + " Tools were used before that. They are listed here."
                    val kept1 = LocalTurnController.Snapshot(said.id, LocalTurnController.Phase.COMPLETE, said.prompt, words1, null)
                    return Outcome(if (stopped1) TaskStore.State.STOPPED else TaskStore.State.FAILED, cost, said.failure, own, kept1, run, base.appendNext(kept1, run, emptyList(), hands!!.uses.toList()))
                }
                if (said.phase == LocalTurnController.Phase.CANCELLED) return Outcome(TaskStore.State.STOPPED, cost, null, own)
                // Left to the app, the other AI is asked once when there was no answer at all. Otherwise nobody else is.
                fun over(): Boolean {
                    if (!mixed || passed || said.reply.isNotEmpty() || !own && !HomeOrAway.fits(known?.view ?: 0, OpenRouterHistory.size(words), size)) return false
                    passed = true; own = !own; go = 0; session.clear()
                    return true
                }
                if (own && over()) continue
                if (own) return Outcome(TaskStore.State.FAILED, 0.0, said.failure, own)
                if (mode == RouterMode.FREE) {
                    // Past the limit only free models were allowed. A person who asked by hand gets a low-cost one instead.
                    if (over()) continue
                    if (chosen != RouterMode.PICK) return Outcome(TaskStore.State.FAILED, cost, said.failure, own)
                    if (!question.byHand) return Outcome(TaskStore.State.LIMIT)
                    if (go == 2 || said.reply.isNotEmpty()) return Outcome(TaskStore.State.FAILED, cost, said.failure, own)
                    mode = RouterMode.SMART
                    go++
                    session.clear()
                    continue
                }
                val next = if (go < 2 && said.reply.isEmpty()) nextTry(choice, said.failure, day) else null
                if (next == null && over()) continue
                if (next == null) return Outcome(TaskStore.State.FAILED, cost, said.failure, own)
                choice = next
                go++
                session.clear()
            }
        } finally { turn = null; worker.shutdownNow(); stopper.shutdown() }
        return Outcome(TaskStore.State.FAILED)
    }

    private fun learn(entry: SmartRouter.Entry) = main.post {
        val here = Accounts.screens[AccountSpace.id(context)]
        if (here != null) here.learned(entry)
        else Thread { val log = RouterLog(context); try { log.write(log.read() + entry) } catch (_: IOException) { } }.start()
    }

    companion object {
        /** Earlier answers go along so far that it can follow on from them, or avoid repeating itself. */
        const val CONTEXT = 12_288
        private const val PACE = 150L
        private val main = Handler(Looper.getMainLooper())

        /**
         * Adds an answer to a saved chat. The open app is asked first, so neither writes over the other. False when the
         * chat went on in the meantime or is gone, and then the answer belongs in a new one.
         */
        fun follow(context: Context, library: ChatLibrary, chat: String, size: Int, made: OpenRouterHistory): Boolean {
            var place = 0
            val asked = CountDownLatch(1)
            main.post { place = Accounts.screens[AccountSpace.id(context)]?.takesAnswer(chat, size, made) ?: 0; asked.countDown() }
            asked.await(10, TimeUnit.SECONDS)
            if (place != 0) return place == 1
            // Read again: it may have been renamed, moved or continued since the question went out.
            val latest = library.list().chats.firstOrNull { it.id == chat } ?: return false
            val before = library.load(latest.id)
            if (before.exchanges().size != size) return false
            library.keep(latest.id, latest.title, System.currentTimeMillis(), latest.project, latest.pinned, before, made)
            landed(context)
            return true
        }

        fun landed(context: Context) = main.post { Accounts.screens[AccountSpace.id(context)]?.landed() }
    }
}
