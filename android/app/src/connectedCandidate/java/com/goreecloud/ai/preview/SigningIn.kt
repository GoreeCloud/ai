package com.goreecloud.ai.preview

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Asks the server and Identity. Always encrypted, never through a proxy, never on to another address. */
internal object SignInLine : SignIn.Net, ToolSignIn.Net {
    private const val MOST = 256 * 1024
    override fun ask(address: String, form: Map<String, String>?): SignIn.Reply = ask(address, form, null)
    override fun ask(address: String, form: Map<String, String>?, json: String?): SignIn.Reply {
        val place = URL(address)
        if (place.protocol != "https") throw IOException("Not encrypted")
        val line = place.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            line.instanceFollowRedirects = false
            line.useCaches = false
            line.connectTimeout = 10_000
            line.readTimeout = 20_000
            line.setRequestProperty("Accept", "application/json")
            if (form != null || json != null) {
                val body = (json ?: form!!.entries.joinToString("&") { (name, value) -> URLEncoder.encode(name, "UTF-8") + "=" + URLEncoder.encode(value, "UTF-8") }).toByteArray()
                line.requestMethod = "POST"
                line.doOutput = true
                line.setFixedLengthStreamingMode(body.size)
                line.setRequestProperty("Content-Type", if (json != null) "application/json" else "application/x-www-form-urlencoded")
                line.outputStream.use { it.write(body) }
            }
            val code = line.responseCode
            val out = ByteArrayOutputStream()
            (if (code >= 400) line.errorStream else line.inputStream)?.use { from ->
                val part = ByteArray(4_096)
                while (true) { val n = from.read(part); if (n < 0) break; out.write(part, 0, n); if (out.size() > MOST) break }
            }
            return SignIn.Reply(code, out.toString("UTF-8"))
        } finally { line.disconnect() }
    }
}

/**
 * One sign-in at a time, from the button to the person who signed in. It belongs to the app and not to a screen, because
 * the answer arrives in [SignInBack] while the browser is in front. Nothing of it is written down: if Android closes the
 * app meanwhile, the answer fits nothing any more and the person starts again. Main thread only.
 */
internal object SigningIn {
    enum class Now { READY, ASKING, BROWSER, TAKING, TROUBLE }
    /** What [SignIn] cannot know. */
    enum class Extra { NO_BROWSER, OTHER_PERSON, ALREADY_HERE, NOT_KEPT }
    class Got(val server: String, val place: SignIn.Place, val pass: SignIn.Pass)

    var now by mutableStateOf(Now.READY); private set
    var why by mutableStateOf<SignIn.Why?>(null); private set
    var extra by mutableStateOf<Extra?>(null); private set
    /** Where the browser is, to say it. */
    var host by mutableStateOf(""); private set
    /** A name for [Extra.OTHER_PERSON] and [Extra.ALREADY_HERE]. */
    var name by mutableStateOf(""); private set
    /** Somebody signed in to an account that does not exist yet. */
    var got by mutableStateOf<Got?>(null); private set
    /** Counts each time an account was opened or locked, so that screens look again. */
    var changes by mutableIntStateOf(0); private set

    internal var net: SignIn.Net = SignInLine
    private val scope: CoroutineScope = MainScope()
    private val random = SecureRandom()
    private fun signIn() = SignIn(net, random)
    private var turn = 0
    private var start: SignIn.Start? = null
    private var server = ""
    /** The account that is opened again, or null for a new one. */
    private var into: Context? = null

    fun back(context: Context) = AccountSpace.app(context).packageName + ":/signed-in"

    /** [open] shows an address in the browser and says whether there is one. */
    fun begin(context: Context, server: String, account: Context?, open: (String) -> Boolean) {
        val mine = ++turn
        this.server = server; into = account; start = null; now = Now.ASKING; why = null; extra = null
        // The browser may remember somebody. For another account the person has to be asked.
        val again = askAgain || (account == null || SignInStore(account).who() == null) && Accounts.list(context).all.any { it.home == AccountList.Home.SERVER }
        scope.launch {
            try {
                val one = withContext(Dispatchers.IO) { signIn().let { it.start(it.findFor(server), back(context), again, System.currentTimeMillis()) } }
                if (mine != turn) return@launch
                start = one
                host = Uri.parse(one.place.issuer).host.orEmpty()
                now = Now.BROWSER
                if (!open(one.address)) trouble(null, Extra.NO_BROWSER)
            } catch (failed: SignIn.Failed) { if (mine == turn) trouble(failed.why, null) }
        }
    }
    private var askAgain = false

    fun openAgain(open: (String) -> Boolean) { if (!open((start ?: return).address)) trouble(null, Extra.NO_BROWSER) }

    /** The browser came back. Any app can send this, so an answer that fits nothing changes nothing. False when no sign-in waits, such as after Android closed the app. */
    fun answer(context: Context, address: String?): Boolean {
        val one = start ?: return false
        if (now != Now.BROWSER || !one.fits(address)) return true
        val mine = turn
        val from = server
        val account = into
        now = Now.TAKING
        scope.launch {
            try {
                val pass = withContext(Dispatchers.IO) { signIn().finish(one, address, System.currentTimeMillis()) }
                if (mine != turn) { end(one.place, pass.stay); return@launch }
                take(context, Got(from, one.place, pass), account)
            } catch (failed: SignIn.Failed) {
                if (mine == turn) trouble(failed.why, null)
            }
        }
        return true
    }

    private suspend fun take(context: Context, one: Got, account: Context?) {
        start = null
        if (account == null || SignInStore(account).who() == null) {
            val here = Accounts.list(context).all.firstOrNull { it.home == AccountList.Home.SERVER && SignInStore(AccountSpace.of(context, it.id)).who()?.same(one.pass.issuer, one.pass.person) == true }
            if (here != null) { name = here.name; trouble(null, Extra.ALREADY_HERE); end(one.place, one.pass.stay); return }
        }
        if (account == null) { askAgain = false; now = Now.READY; got = one; return }
        val who = SignInStore(account).who()
        if (who != null && !who.same(one.pass.issuer, one.pass.person)) { name = who.name; askAgain = true; trouble(null, Extra.OTHER_PERSON); end(one.place, one.pass.stay); return }
        if (!keep(account, one)) { trouble(null, Extra.NOT_KEPT); end(one.place, one.pass.stay); return }
        askAgain = false; now = Now.READY
    }

    /** Saves it for an account and opens that account. */
    suspend fun keep(account: Context, one: Got): Boolean = Sessions.open(account, one.server, one.pass).also { if (it) { changes++; if (got === one) got = null } }

    private fun trouble(why: SignIn.Why?, extra: Extra?) { start = null; this.why = why; this.extra = extra; now = Now.TROUBLE }

    /** Back to the button. Whoever had just signed in to a new account is signed out again. */
    fun cancel() {
        turn++
        start = null; now = Now.READY; why = null; extra = null; into = null
        got?.let { got = null; end(it.place, it.pass.stay) }
    }

    /** For an account that is being deleted from this phone. What it needs is read before that happens. */
    fun leaveBehind(account: Context) {
        val store = SignInStore(account)
        val who = store.who() ?: return
        val stay = try { store.stay() } catch (_: IOException) { null } ?: return
        scope.launch(Dispatchers.IO) { try { signIn().let { it.end(it.find(who.issuer), stay) } } catch (_: SignIn.Failed) { } }
    }

    /** Told to Identity in the background. Nothing here waits for it. */
    private fun end(place: SignIn.Place, stay: String) { scope.launch(Dispatchers.IO) { signIn().end(place, stay) } }

    fun changed() { changes++ }
}

/** Who is signed in now, for each account. An access token is only in memory and lives for a few minutes. */
internal object Sessions {
    private class Held { val lock = Mutex(); @Volatile var pass: SignIn.Pass? = null }
    private val held = java.util.concurrent.ConcurrentHashMap<String, Held>()
    private fun of(context: Context) = held.getOrPut(AccountSpace.id(context)) { Held() }

    /** Saved and handed over in one step, so that nobody renews it in between. False when this phone could not save it. */
    suspend fun open(context: Context, server: String, pass: SignIn.Pass): Boolean = of(context).let { mine ->
        mine.lock.withLock {
            withContext(Dispatchers.IO) {
                try { SignInStore(context).save(SignInStore.Who(server, pass.issuer, pass.person, pass.name), pass.stay); mine.pass = pass; true } catch (_: IOException) { false }
            }
        }
    }
    fun forget(id: String) { held.remove(id) }

    /** The server did not take this pass any more. */
    fun stale(context: Context, pass: SignIn.Pass) { of(context).let { if (it.pass === pass) it.pass = null } }

    /** An account on a server that nobody is signed in to. Its things stay on this phone, and the app does not show or use them. */
    fun locked(context: Context): Boolean = Accounts.list(context).all.any { it.id == AccountSpace.id(context) && it.home == AccountList.Home.SERVER } && !SignInStore(context).signedIn()

    /** A valid sign-in, renewed when needed. Fails with [SignIn.Why.AGAIN] once the person has to sign in, and the account is locked then. */
    suspend fun fresh(context: Context): SignIn.Pass = of(context).let { mine ->
        mine.lock.withLock {
            withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                mine.pass?.takeIf { it.fresh(now) }?.let { return@withContext it }
                val store = SignInStore(context)
                val who = store.who()
                val stay = try { store.stay() } catch (_: IOException) { null }
                if (who == null || stay == null) { lock(context, mine); throw SignIn.Failed(SignIn.Why.AGAIN, "Sign in again") }
                try {
                    val signIn = SignIn(SigningIn.net, SecureRandom())
                    val pass = signIn.again(signIn.find(who.issuer), who.person, who.name, stay, now)
                    // The one before is worth nothing any more, so the new one is saved before it is used.
                    try { store.save(SignInStore.Who(who.server, who.issuer, who.person, pass.name), pass.stay) }
                    catch (_: IOException) { lock(context, mine); throw SignIn.Failed(SignIn.Why.AGAIN, "Sign in again") }
                    pass.also { mine.pass = it }
                } catch (failed: SignIn.Failed) { if (failed.why == SignIn.Why.AGAIN) lock(context, mine); throw failed }
            }
        }
    }

    private suspend fun lock(context: Context, mine: Held) {
        mine.pass = null
        try { SignInStore(context).out() } catch (_: IOException) { }
        withContext(Dispatchers.Main) { SigningIn.changed(); Widgets.refresh(context) }
    }

    /** Signs out on this phone at once, and at Identity as soon as it answers. The reason when this phone could not, or null. */
    suspend fun leave(context: Context): String? = of(context).let { mine ->
        mine.lock.withLock {
            withContext(Dispatchers.IO) {
                val store = SignInStore(context)
                val who = store.who()
                val stay = try { store.stay() } catch (_: IOException) { null }
                try { store.out() } catch (failed: IOException) { return@withContext failed.message }
                mine.pass = null
                if (who != null && stay != null) MainScope().launch(Dispatchers.IO) {
                    try { SignIn(SigningIn.net, SecureRandom()).let { it.end(it.find(who.issuer), stay) } } catch (stopped: CancellationException) { throw stopped } catch (_: SignIn.Failed) { }
                }
                null
            }
        }
    }.also { if (it == null) { SigningIn.changed(); Widgets.refresh(context) } }
}

/** The browser's way back into the app. It believes nothing by itself and shows nothing. */
class SignInBack : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val said = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
        val waited = ToolSigning.answer(said) || SigningIn.answer(applicationContext, said)
        startActivity(Intent(this, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .putExtra(Accounts.ACCOUNT, Accounts.list(this).open).putExtra(ConnectedChatActivity.NOTE, if (waited) null else "Android closed the app while you signed in. Start the sign-in again."))
        finish()
    }
}

/** The phone's browser, in the front. It is told nothing but the address. */
internal fun Activity.browse(address: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)); true
} catch (_: ActivityNotFoundException) { false }
