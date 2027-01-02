package com.goreecloud.ai.preview

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/** One account's things on the person's server, over an encrypted line and in the name of the person who signed in. */
internal class AccountLine(private val context: Context, private val server: String) : AccountSync.Server {
    override fun ask(method: String, path: String, body: ByteArray?): ByteArray {
        val pass = pass()
        return try { once(method, path, body, pass.access) } catch (no: AccountSync.Refused) {
            // Signed out elsewhere, or only an old pass. A new one shows which.
            if (no.code != 401) throw no
            Sessions.stale(context, pass)
            once(method, path, body, pass().access)
        }
    }

    private fun pass() = try { runBlocking { Sessions.fresh(context) } } catch (no: SignIn.Failed) {
        when (no.why) { SignIn.Why.AGAIN -> throw AccountSync.Refused(401, ""); SignIn.Why.NOT_ALLOWED -> throw AccountSync.Refused(403, ""); else -> throw IOException("The sign-in cannot be renewed now") }
    }

    private fun once(method: String, path: String, body: ByteArray?, access: String): ByteArray {
        if (Keeping.ends(context)) throw IOException("The account is being removed")
        val file = path.startsWith("/files/") && path != "/files/missing"
        val line = opens(URL("$server/v1/account$path"))
        try {
            line.requestMethod = method
            line.instanceFollowRedirects = false
            line.useCaches = false
            line.connectTimeout = 10_000
            line.readTimeout = if (file) 120_000 else 60_000
            line.setRequestProperty("Authorization", "Bearer $access")
            line.setRequestProperty("Accept", if (file && method == "GET") "application/octet-stream" else "application/json")
            if (body != null) {
                line.doOutput = true
                line.setRequestProperty("Content-Type", if (file) "application/octet-stream" else "application/json")
                line.setFixedLengthStreamingMode(body.size)
                line.outputStream.use { it.write(body) }
            }
            val code = line.responseCode
            if (code !in 200..299) throw AccountSync.Refused(code, try { Json.text(Json.`object`(Json.`object`(String(read(line, 8 * 1024 * 1024, true), Charsets.UTF_8))["error"]), "type") } catch (_: RuntimeException) { null } catch (_: IOException) { null })
            return read(line, if (file) 64 * 1024 * 1024 else 12 * 1024 * 1024, false)
        } finally { line.disconnect() }
    }

    private fun read(line: HttpURLConnection, most: Int, wrong: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        ((if (wrong) line.errorStream else line.inputStream) ?: return ByteArray(0)).use { from ->
            val part = ByteArray(32_768)
            while (true) { val n = from.read(part); if (n < 0) break; out.write(part, 0, n); if (out.size() > most) throw IOException("The answer is too long") }
        }
        return out.toByteArray()
    }

    internal companion object {
        /** Tests put a server of their own here. It is asked for exactly the same address. */
        internal var opens: (URL) -> HttpURLConnection = { place ->
            if (place.protocol != "https") throw IOException("Not encrypted")
            place.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        }
    }
}

/**
 * Keeps every account of a server the same on this phone and on that server. It runs soon after something changed, now
 * and then while the app is open, and once more after it was left. Without a connection nothing is lost: what is new
 * here is found again the next time, also after a restart. Only the main thread asks for it; it works on a thread of its own.
 */
internal object Keeping {
    /** What the screens say about one account. */
    class Told {
        var works by mutableStateOf(false)
        /** Null after everything went well, or when nothing was tried yet. */
        var trouble by mutableStateOf<AccountSync.Result?>(null)
        /** When everything here was last the same as on the server, or 0. */
        var savedAt by mutableStateOf(0L)
        /** How many things here are not on the server yet, as far as it is known. */
        var waits by mutableStateOf(0)
        var tooLarge by mutableStateOf(0)
        /** How far everything is, while an account moves to a server. */
        var parts by mutableStateOf<List<Part>>(emptyList())
        /** While it moves: null until everything on the server was compared with what is here, and then how many things were not the same. */
        var differs by mutableStateOf<Int?>(null)
    }
    enum class What { CHATS, PROJECTS, FILES, REST }
    class Part(val what: What, val done: Int, val all: Int)
    private val told = mutableStateMapOf<String, Told>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor { Thread(it, "keeping") }
    /** One run at a time for each account. True when another was asked for in the meantime. */
    private val busy = ConcurrentHashMap<String, Boolean>()
    private val locks = ConcurrentHashMap<String, Any>()
    private val ended = ConcurrentHashMap.newKeySet<String>()
    /** An account that is being deleted from this phone. */
    fun ends(context: Context) = AccountSpace.id(context) in ended
    fun stopped(id: String, work: () -> Unit) { ended += id; try { synchronized(locks.getOrPut(id) { Any() }) { work() } } finally { ended -= id } }

    fun of(context: Context): Told = told.getOrPut(AccountSpace.id(context)) { Told().also { it.savedAt = kept(context).getLong("kept_at", 0L) } }
    fun forget(id: String) { told.remove(id); busy.remove(id); AccountPhone.forget(id) }
    private fun kept(context: Context) = context.getSharedPreferences("gcai.keeping", Context.MODE_PRIVATE)
    fun isKept(context: Context) = Accounts.list(context).all.any { it.id == AccountSpace.id(context) && it.home == AccountList.Home.SERVER }

    /** After a change. Several changes close together make one run. */
    fun soon(context: Context) = ask(context, 1_500, false)
    fun now(context: Context, sure: Boolean = false) = ask(context, 0, sure)

    private fun ask(context: Context, after: Long, sure: Boolean) {
        if (!isKept(context) || Sessions.locked(context)) return
        val id = AccountSpace.id(context)
        if (busy.putIfAbsent(id, false) != null) { busy.replace(id, true); return }
        of(context)
        worker.schedule({ try { run(context, sure) } finally { if (busy.remove(id) == true) main.post { soon(context) } } }, after, TimeUnit.MILLISECONDS)
    }

    /** On the caller's thread. For the job after the app was left, and for tests. */
    fun run(context: Context, sure: Boolean = false, moves: Boolean = false): AccountSync.Result = synchronized(locks.getOrPut(AccountSpace.id(context)) { Any() }) { runAlone(context, sure, moves) }

    private fun runAlone(context: Context, sure: Boolean, moves: Boolean): AccountSync.Result {
        if (!isKept(context) || Sessions.locked(context)) return AccountSync.Result.SIGN_IN
        val say = of(context)
        val who = SignInStore(context).who() ?: return AccountSync.Result.SIGN_IN
        main.post { say.works = true }
        var changed: AccountPhone? = null
        var large = 0
        val result = try {
            SyncStore(context).use { memory ->
                memory.app(context.packageManager.getPackageInfo(context.packageName, 0).let { if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else @Suppress("DEPRECATION") it.versionCode })
                val phone = AccountPhone(context, memory).also { changed = it }
                if (moves) { parts(phone, memory, say); memory.learned = Runnable { parts(phone, memory, say) } }
                AccountSync(phone, AccountLine(context, who.server), memory).let { sync ->
                    sync.run(sure).also {
                        large = sync.tooLarge.size
                        if (moves && it == AccountSync.Result.DONE) { parts(phone, memory, say); val wrong = (sync.differs() - sync.tooLarge).size; main.post { say.differs = wrong } }
                    }
                }
            }
        } catch (_: IOException) { AccountSync.Result.LATER } catch (_: RuntimeException) { AccountSync.Result.LATER }
        val done = result == AccountSync.Result.DONE
        val waits = if (done) 0 else waiting(context)
        if (done) kept(context).edit().putLong("kept_at", System.currentTimeMillis()).apply()
        main.post {
            say.works = false
            say.trouble = result.takeIf { !done }
            say.waits = waits
            say.tooLarge = large
            if (done) say.savedAt = System.currentTimeMillis()
            changed?.let { if (it.changedOther || it.changedChats.isNotEmpty()) { Accounts.screens[AccountSpace.id(context)]?.arrived(it.changedChats, it.changedOther); Widgets.refresh(context) } }
            if (changed?.changedOther == true) Thread { Tasks.look(AccountSpace.app(context)) }.start()
        }
        return result
    }

    /** Everything this phone has goes to the server for the first time, and is then compared with what arrived there. */
    fun move(context: Context) {
        of(context).let { it.differs = null; it.parts = emptyList(); it.trouble = null }
        worker.execute { run(context, moves = true) }
    }

    private fun parts(phone: AccountPhone, memory: SyncStore, say: Told) {
        val here = phone.now()
        val known = memory.known()
        val done = here.things.filter { (key, one) -> known[key]?.mark == one.mark() }.keys
        val open = here.things.keys.filterTo(HashSet()) { it.startsWith("message/") && it !in done }.mapTo(HashSet()) { it.substringAfter('/').substringBefore('-') }
        fun of(vararg kinds: String) = here.things.values.filter { it.kind in kinds }
        val chats = of(AccountThings.CHAT); val rooms = of(AccountThings.PROJECT); val files = of(AccountThings.FILE)
        val others = of(AccountThings.DOCUMENT, AccountThings.PROMPT, AccountThings.TASK, AccountThings.TOOL, AccountThings.SETTING)
        // An older server does not keep memory. Then it is not counted as something that is still on its way.
        val rest = others + of(AccountThings.MEMORY).filter { it.key() in known }
        val all = listOf(Part(What.CHATS, chats.count { it.key() in done && it.id !in open }, chats.size), Part(What.PROJECTS, rooms.count { it.key() in done }, rooms.size),
            Part(What.FILES, files.count { it.key() in done } + phone.given.filterKeys { "message/$it" in done }.values.sum(), files.size + phone.given.values.sum()), Part(What.REST, rest.count { it.key() in done }, rest.size))
        main.post { say.parts = all }
    }

    private fun waiting(context: Context): Int = try {
        SyncStore(context).use { memory ->
            val here = AccountPhone(context, memory).now()
            val known = memory.known()
            // A message with its answer is one thing to a person, and its chat changes with it.
            here.things.values.count { it.kind != AccountThings.CHAT && known[it.key()].let { old -> old == null || old.mark != it.mark() && old.mark != AccountSync.Known.ODD } } +
                known.count { (key, old) -> old.here() && key !in here.things && key !in here.unreadable && !key.startsWith("chat/") }
        }
    } catch (_: IOException) { 0 } catch (_: RuntimeException) { 0 }

    /** Everything on the server is taken as it is, and nothing here counts as deleted. */
    fun getBack(context: Context) = worker.execute {
        try { SyncStore(context).use { it.forget() } } catch (_: RuntimeException) { }
        main.post { now(context) }
    }

    // After the app was left

    private const val JOB = 23
    fun later(context: Context) {
        val app = AccountSpace.app(context)
        if (Accounts.list(app).all.none { it.home == AccountList.Home.SERVER }) return
        val jobs = app.getSystemService(JobScheduler::class.java)
        if (jobs.getPendingJob(JOB) != null) return
        jobs.schedule(JobInfo.Builder(JOB, ComponentName(app, KeepJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(5_000)
            .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).setPersisted(true).build())
    }
}

/** What changed is saved even when the app was left right away. It tries again when there is a connection. */
class KeepJob : JobService() {
    @Volatile private var stopped = false
    override fun onStartJob(job: JobParameters): Boolean {
        Thread({
            var again = false
            for (place in Accounts.open(applicationContext)) if (!stopped && Keeping.isKept(place)) again = again or (Keeping.run(place) == AccountSync.Result.LATER)
            if (!stopped) jobFinished(job, again)
        }, "keep-job").start()
        return true
    }
    override fun onStopJob(job: JobParameters): Boolean { stopped = true; return true }
}
