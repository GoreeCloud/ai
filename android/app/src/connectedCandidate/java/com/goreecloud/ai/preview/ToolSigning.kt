package com.goreecloud.ai.preview

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a person wants to connect. [projects] is null for every chat. [again] is an account that has to sign in once more. */
internal class ToolWish(val space: String, val service: ToolService?, val account: String, val projects: Set<Long>?, val endpoint: String, val again: Long = 0)

/**
 * One sign-in to a tool service at a time. Like [SigningIn] it belongs to the app and not to a screen, and nothing of it
 * is written down before it is finished. Main thread only.
 */
internal object ToolSigning {
    enum class Now { READY, ASKING, BROWSER, TAKING, TROUBLE }
    class Got(val wish: ToolWish, val place: ToolSignIn.Place, val pass: ToolSignIn.Pass)

    var now by mutableStateOf(Now.READY); private set
    var why by mutableStateOf<SignIn.Why?>(null); private set
    var noBrowser by mutableStateOf(false); private set
    /** Where the browser is, to say it. */
    var host by mutableStateOf(""); private set
    /** Signed in, and not kept yet. */
    var got by mutableStateOf<Got?>(null); private set

    internal var net: ToolSignIn.Net = SignInLine
    private val scope = MainScope()
    private var turn = 0
    private var start: ToolSignIn.Start? = null
    private var wish: ToolWish? = null

    /** [app] is the name a service gave to this app. [another] asks who it is, for a second account. [open] says whether there is a browser. */
    fun begin(context: Context, wish: ToolWish, app: String?, another: Boolean, open: (String) -> Boolean) {
        val mine = ++turn
        this.wish = wish; start = null; now = Now.ASKING; why = null; noBrowser = false
        val back = SigningIn.back(context)
        scope.launch {
            try {
                val one = withContext(Dispatchers.IO) {
                    val signIn = ToolSignIn(net, SecureRandom())
                    val found = signIn.find(wish.endpoint, null, app)
                    // The AI server at the same address has a sign-in too. Without an entrance to Mesh, that one would answer.
                    if (wish.service == ToolService.MESH && found.resource != wish.endpoint) throw SignIn.Failed(SignIn.Why.NONE, "No entrance to Mesh")
                    val place = signIn.introduce(found.asking(wish.service?.rights(found.rights) ?: found.rights), back)
                    signIn.start(place, back, another, System.currentTimeMillis())
                }
                if (mine != turn) return@launch
                start = one; host = one.place.host(); now = Now.BROWSER
                if (!open(one.address)) { start = null; noBrowser = true; now = Now.TROUBLE }
            } catch (failed: SignIn.Failed) { if (mine == turn) trouble(failed.why) }
        }
    }

    fun openAgain(open: (String) -> Boolean) { if (!open((start ?: return).address)) { start = null; noBrowser = true; now = Now.TROUBLE } }

    /** The browser came back. False when this answer is not for a tool. An answer that fits nothing changes nothing. */
    fun answer(address: String?): Boolean {
        val one = start ?: return false
        if (now != Now.BROWSER || !one.fits(address)) return SigningIn.now != SigningIn.Now.BROWSER
        val mine = turn
        val wanted = wish ?: return false
        now = Now.TAKING
        scope.launch {
            try {
                val pass = withContext(Dispatchers.IO) { ToolSignIn(net, SecureRandom()).finish(one, address, System.currentTimeMillis()) }
                if (mine != turn) { end(one.place, pass); return@launch }
                start = null; got = Got(wanted, one.place, pass)
            } catch (failed: SignIn.Failed) { if (mine == turn) trouble(failed.why) }
        }
        return true
    }

    private fun trouble(why: SignIn.Why) { start = null; this.why = why; now = Now.TROUBLE }

    /** One screen keeps it, and only once. */
    fun claim(one: Got): Boolean = got === one && claimed !== one && run { claimed = one; true }
    private var claimed: Got? = null

    /** It was kept, or it could not be: then it ends at the service too. */
    fun taken(one: Got, kept: Boolean) { if (got !== one) return; got = null; claimed = null; start = null; now = Now.READY; if (!kept) end(one.place, one.pass) }

    /** Back to the button. */
    fun cancel() { turn++; start = null; now = Now.READY; why = null; noBrowser = false; got?.let { got = null; end(it.place, it.pass) } }

    /** Told to the service in the background. Nothing waits for it. */
    fun end(place: ToolSignIn.Place, pass: ToolSignIn.Pass) { scope.launch(Dispatchers.IO) { ToolSignIn(net, SecureRandom()).end(place, pass) } }
}

/** Opens the door of a tool server: with an access key, or with a sign-in that is renewed when it has to be. Not for the main thread. */
internal object ToolDoor {
    private val locks = java.util.concurrent.ConcurrentHashMap<Long, Any>()
    private fun lock(id: Long) = locks.getOrPut(id) { Any() }

    fun signedIn(context: Context, id: Long) = McpKeys.passes(context).has(id)

    /** Null when the server wants nothing. [refused] is a token that the server did not take. */
    @Throws(IOException::class, SignIn.Failed::class)
    fun key(context: Context, id: Long, endpoint: String, refused: CharArray? = null): CharArray? = synchronized(lock(id)) {
        val keys = McpKeys(context)
        val passes = McpKeys.passes(context)
        if (!passes.has(id)) return if (keys.has(id)) keys.get(id, endpoint) else null
        val kept = ToolSignIn.kept(read(passes, id, endpoint))
        val now = System.currentTimeMillis()
        // Somebody else may have renewed it already.
        if (kept.pass.fresh(now) && refused?.concatToString() != kept.pass.access) return kept.pass.access.toCharArray()
        val next = ToolSignIn(ToolSigning.net, SecureRandom()).again(kept.place, kept.pass, now)
        // The one before may be worth nothing any more, so the new one is saved before it is used.
        passes.put(id, endpoint, ToolSignIn.keep(kept.place, next).toCharArray())
        next.access.toCharArray()
    }

    fun keep(context: Context, id: Long, endpoint: String, place: ToolSignIn.Place, pass: ToolSignIn.Pass) = synchronized(lock(id)) { McpKeys.passes(context).put(id, endpoint, ToolSignIn.keep(place, pass).toCharArray()) }

    /** Forgets it on this phone at once, and tells the service. */
    fun leave(context: Context, id: Long, endpoint: String) = synchronized(lock(id)) {
        val passes = McpKeys.passes(context)
        if (!passes.has(id)) return@synchronized
        val kept = try { ToolSignIn.kept(read(passes, id, endpoint)) } catch (_: Exception) { null }
        passes.remove(id)
        if (kept != null) ToolSigning.end(kept.place, kept.pass)
    }

    private fun read(passes: McpKeys, id: Long, endpoint: String): String { val sealed = passes.get(id, endpoint); return try { sealed.concatToString() } finally { sealed.fill('\u0000') } }
}
