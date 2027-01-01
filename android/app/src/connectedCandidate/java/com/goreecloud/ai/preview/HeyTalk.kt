package com.goreecloud.ai.preview

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

/**
 * One conversation that began with a call: it listens, asks, reads the answer aloud and listens again for a moment.
 * Everything it says is also saved as an ordinary chat, if the person saves chats. No tools and no files.
 */
internal class HeyTalk(private val app: Context, private val place: Context, private val locked: Boolean, private val leave: () -> Unit) {
    enum class Now { LISTENING, THINKING, ANSWERING, TROUBLE, CLOSING }
    var now by mutableStateOf(Now.LISTENING); private set
    /** The question, once it was said. */
    var asked by mutableStateOf(""); private set
    /** What was read aloud so far, or what went wrong. */
    var answer by mutableStateOf(""); private set
    var speaking by mutableStateOf(false); private set
    /** The microphone is off again and nothing more comes. */
    var quiet by mutableStateOf(false); private set
    /** Something about saving that the person should know. */
    var note by mutableStateOf<String?>(null); private set
    /** The person allowed providers that keep data. */
    val mayKeep by lazy { DataRule.read(OwnAi.kept(place).getString(DataRule.KEPT, null)) != DataRule.NEVER }
    val ear = Ear(app)
    private val voice = Voice(app)
    private val main = Handler(Looper.getMainLooper())
    private val side = Executors.newSingleThreadExecutor()
    private var asking: Asking? = null
    private var history = OpenRouterHistory.empty()
    private var chat: String? = null
    private var reader = Spoken.Reader()
    private val queue = ArrayList<String>()
    private var toSay = 0
    private var fits = false
    private var ended = false
    private var over = false
    private var round = 0

    fun said() = when { now == Now.TROUBLE || now == Now.ANSWERING && quiet -> note ?: "Tap to close"
        now == Now.LISTENING -> "Listening"; now == Now.THINKING -> "Thinking"; now == Now.ANSWERING -> note ?: "Tap to stop, or just ask more"; else -> "" }

    fun begin(from: Sound?) { Hey.hold(this, true); listen(from, PATIENCE, first = true) }

    private fun listen(from: Sound?, patience: Int, first: Boolean) {
        if (over) { from?.end(); return }
        if (!Hey.allowed(app)) { from?.end(); trouble("The microphone is off for this app. You can allow it in Android's settings, in the entry AI."); return }
        if (first) { now = Now.LISTENING; asked = ""; answer = "" }
        if (!ear.start(::heard, from ?: HeyListening.lend(), patience)) trouble("Another app is using the microphone.")
    }

    private fun heard(turn: TurnTaking.Now) {
        if (now != Now.LISTENING && now != Now.ANSWERING) return
        if (turn == TurnTaking.Now.FINISHED) send() else if (now == Now.LISTENING) close() else { ear.close(); close() }
    }

    /** The first words of another question take the place of the last answer. */
    fun words() { if (now == Now.ANSWERING && !speaking && ear.hearing && ear.said().isNotEmpty()) { now = Now.LISTENING; asked = ""; answer = "" } }

    private fun send() {
        now = Now.THINKING
        answer = ""
        ear.finish { words ->
            val can = ear.makesWords
            ear.close()
            if (over || now != Now.THINKING) return@finish
            if (words.isNotEmpty()) ask(words) else if (can == false) trouble("This phone cannot turn speech into words by itself. You can add your language in Android's settings, under On-device recognition.") else close()
        }
    }

    fun ask(words: String) {
        now = Now.THINKING; asked = words; answer = ""; note = null; ended = false
        reader = Spoken.Reader()
        hush()
        val mine = round
        val base = history
        val one = Asking(place)
        asking = one
        val time = ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy, h:mm a", Locale.US))
        side.execute {
            val result = try { one.ask(Asking.Question(words, base, HeyRules.guide(time, locked), byHand = !locked)) { now -> main.post { if (mine == round) grows(now, false) } } }
                catch (_: RuntimeException) { Asking.Outcome(TaskStore.State.FAILED) }
            main.post { if (mine == round && !over) done(result) }
            if (result.made != null) save(result)
        }
    }

    private fun grows(shown: LocalTurnController.Snapshot, last: Boolean) {
        whole = Spoken.plain(shown.reply)
        if (mute) { answer = whole; return }
        val more = reader.next(shown.reply, last)
        toSay += more.size
        if (fits) more.forEach(::say) else if (more.isNotEmpty()) {
            // The voice follows the language of the answer, so the first sentence decides it.
            queue += more
            if (queue.size == more.size) { val mine = round; voice.fit(more.first()) { wrong ->
                if (mine != round || over) return@fit
                // Without a voice the answer can still be read.
                if (wrong != null) { queue.clear(); toSay = 0; mute = true; answer = whole; now = Now.ANSWERING; if (ended) rest() }
                else { fits = true; val all = queue.toList(); queue.clear(); all.forEach(::say) }
            } }
        }
    }
    private var mute = false
    /** All that was written so far, fit to be read. */
    private var whole = ""

    private fun done(result: Asking.Outcome) {
        asking = null
        val said = result.said
        if (said == null) { if (result.state == TaskStore.State.STOPPED) close() else trouble(when (result.state) {
            TaskStore.State.NO_KEY -> "AI is off. Open the app to connect your own server or an OpenRouter key."
            TaskStore.State.LIMIT -> "Today's limit is used up. You can change it in the app, under Settings."
            else -> explained(result.failure, null, result.own, false) }); return }
        history = result.made ?: history
        ended = true
        grows(said, true)
        if (mute) rest() else if (toSay == 0) more()
    }

    private fun say(words: String) {
        val mine = round
        voice.say(words, begins = { if (mine == round && !over) { now = Now.ANSWERING; speaking = true; answer = (answer + " " + words).trim() } }, ends = { good ->
            if (mine == round && !over) { toSay--; if (good && toSay == 0) { speaking = false; if (ended) more() } else if (!good) { hush(); answer = whole; rest() } } })
    }

    /** The answer stays, and for a moment the next question needs no call. */
    private fun more() { if (answer.isEmpty()) close() else { now = Now.ANSWERING; listen(null, MORE, first = false) } }

    /** The answer stays long enough to be read, with the microphone off. */
    private fun rest() {
        speaking = false; quiet = true; now = Now.ANSWERING
        val mine = round
        main.postDelayed({ if (mine == round && quiet) close() }, (answer.count { it == ' ' } * 330L).coerceIn(9_000, 60_000))
    }

    private fun trouble(text: String) {
        hush(); ear.close()
        answer = text; quiet = true; now = Now.TROUBLE
        val mine = round
        main.postDelayed({ if (mine == round) close() }, 12_000)
    }

    fun tap() { when (now) {
        Now.LISTENING -> if (ear.said().isNotEmpty()) send() else close()
        Now.ANSWERING -> if (speaking) { hush(); asking?.stop(); rest() } else close()
        Now.THINKING, Now.TROUBLE -> close()
        Now.CLOSING -> Unit
    } }

    private fun hush() { round++; toSay = 0; fits = false; mute = false; quiet = false; queue.clear(); speaking = false; voice.hush() }

    fun close() {
        if (now == Now.CLOSING) return
        asking?.stop(); hush(); ear.close()
        now = Now.CLOSING
        main.postDelayed(leave, SHUT)
    }

    /** The screen is gone. */
    fun end() {
        if (over) return
        over = true
        asking?.stop(); hush(); ear.close(); voice.close()
        side.shutdown()
        Hey.hold(this, false)
    }

    private fun save(result: Asking.Outcome) {
        if (!OwnAi.kept(place).getBoolean("save_chats", true)) return
        val made = result.made ?: return; val said = result.said ?: return; val run = result.run ?: return
        val library = ChatLibrary(place)
        try {
            val before = chat
            if (before != null && Asking.follow(place, library, before, made.exchanges().size - 1, made)) return
            val id = ChatLibrary.newId()
            library.save(id, ChatLibrary.title(said.prompt), System.currentTimeMillis(), 0L, false, if (before == null) made else OpenRouterHistory.empty().appendNext(said, run))
            chat = id
            Asking.landed(place)
        } catch (_: IOException) { main.post { if (!over) note = "This could not be saved as a chat" } }
        catch (_: RuntimeException) { main.post { if (!over) note = "This could not be saved as a chat" } }
        Widgets.refresh(app)
    }

    companion object {
        private const val PATIENCE = 8_000
        private const val MORE = 7_000
        const val SHUT = 850L
    }
}

/** What opens when somebody calls, or holds the power button. Also over the locked screen, where it knows nothing of the owner. */
class HeyActivity : ComponentActivity() {
    internal var hey by mutableStateOf<HeyTalk?>(null); private set
    private val main = Handler(Looper.getMainLooper())
    private val gone = Runnable { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // After Android closed it in the background there is no conversation to come back to.
        if (savedInstanceState != null) { finish(); return }
        here = this
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        val guard = getSystemService(KeyguardManager::class.java)
        val locked = guard.isKeyguardLocked
        if (HeyRules.answers(locked, Hey.locked(this))) open(locked)
        else guard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = open(false)
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
        setContent { hey?.let { HeyScreen(it) } }
    }

    private fun open(locked: Boolean) {
        // Nobody is signed in to the account in use, so there is nobody to answer. The app shows how to go on.
        if (Sessions.locked(Accounts.now(this))) { startActivity(Intent(this, ConnectedChatActivity::class.java).putExtra(Accounts.ACCOUNT, Accounts.list(this).open).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); return }
        val talk = HeyTalk(applicationContext, Accounts.now(this), locked) { finish() }
        hey = talk
        if (!intent.getBooleanExtra(SILENT, false)) talk.begin(HeyListening.lend())
    }

    override fun onStart() { super.onStart(); main.removeCallbacks(gone); if (here === this) Hey.screen(applicationContext, this, true) }
    // A dark screen comes on in steps, and Android stops and starts this once on the way.
    override fun onStop() { super.onStop(); if (!isFinishing) main.postDelayed(gone, 1_500) }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        main.removeCallbacks(gone)
        hey?.end()
        if (here === this) here = null
        super.onDestroy()
        Hey.screen(applicationContext, this, false)
    }

    internal companion object {
        /** For tests: opens without a microphone. */
        const val SILENT = "silent"
        var here: HeyActivity? = null
            private set
        fun intent(context: Context) = Intent(context, HeyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
