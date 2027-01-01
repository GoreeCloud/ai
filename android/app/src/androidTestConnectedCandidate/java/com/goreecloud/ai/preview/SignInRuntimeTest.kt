package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.Collections
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Signing in on real Android, with a stand-in for the server and Identity and without a browser. The way back, the sealed store and the locked account are the app's own. Refuses any other target. */
class SignInRuntimeTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val one = "00000000000000e1"
    private val two = "00000000000000e2"
    private fun place(id: String) = AccountSpace.of(app, id)
    private val server = "https://ai.example.home"
    private val home = "https://id.example.home/realms/family"
    private val real = SigningIn.net

    /** Keeps the rules that matter here: a code works once with its proof, and each stay is replaced when it is used. */
    private inner class Identity : SignIn.Net {
        var person = "person-1"; var name = "Alex"; var away = false; var ended = false; var turn = 0
        var nonce = ""; var challenge = ""; var stay = ""
        val revoked: MutableList<String> = Collections.synchronizedList(ArrayList())
        private fun b64(text: String) = Base64.encodeToString(text.toByteArray(), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        fun sees(address: String) { Uri.parse(address).let { nonce = it.getQueryParameter("nonce")!!; challenge = it.getQueryParameter("code_challenge")!! } }
        @Synchronized override fun ask(address: String, form: Map<String, String>?): SignIn.Reply {
            if (away) throw IOException("Nobody there")
            if (address == server + SignIn.WHERE) return SignIn.Reply(200, """{"authorization_servers":["$home"],"scopes_supported":["ai.data.read","ai.data.write"]}""")
            if (form == null) return SignIn.Reply(200, """{"issuer":"$home","authorization_endpoint":"$home/auth","token_endpoint":"$home/token","revocation_endpoint":"$home/revoke","code_challenge_methods_supported":["S256"]}""")
            if (address.endsWith("/revoke")) { revoked += form["token"]!!; return SignIn.Reply(200, "") }
            val good = if (form["grant_type"] == "authorization_code") form["code"] == "one-time" && SignIn.challenge(form["code_verifier"]!!) == challenge else !ended && form["refresh_token"] == stay
            if (!good) return SignIn.Reply(400, """{"error":"invalid_grant"}""")
            stay = "made-up-stay-${++turn}"
            val who = b64("""{"iss":"$home","aud":"ai-android","sub":"$person","preferred_username":"$name","nonce":"$nonce"}""")
            return SignIn.Reply(200, """{"access_token":"made-up-access-$turn","token_type":"Bearer","expires_in":300,"scope":"openid offline_access ai.data.read ai.data.write","refresh_token":"$stay","id_token":"${b64("{}")}.$who.x"}""")
        }
    }
    private val identity = Identity()
    private var browser: String? = null

    @Before fun stand() { tools.runOnMainSync { SigningIn.cancel(); SigningIn.net = identity } }
    @After fun remove() {
        tools.runOnMainSync { SigningIn.cancel(); SigningIn.net = real; Accounts.screens.values.toList().forEach { it.finish() } }
        until("the screens close") { Accounts.screens.isEmpty() }
        Accounts.list(app).all.filter { it.id != AccountSpace.FIRST && (it.id == one || it.id == two || it.home == AccountList.Home.SERVER) }.forEach { Accounts.remove(app, it.id) }
        shell("cmd uimode night no")
    }

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(700); shell("mkdir -p /data/local/tmp/sign-in"); shell("screencap -p /data/local/tmp/sign-in/$name.png") }
    private fun add(id: String, home: AccountList.Home = AccountList.Home.SERVER) = Accounts.change(app) { it.add(AccountList.Account(id, if (id == one) "Alex" else "Sam", 0x3F4FA8, home)) }

    private fun begin(account: Context?) {
        browser = null
        tools.runOnMainSync { SigningIn.begin(app, server, account) { browser = it; identity.sees(it); true } }
        until("the browser is asked for") { SigningIn.now == SigningIn.Now.BROWSER }
    }
    private fun state() = Uri.parse(browser).getQueryParameter("state")
    /** What a browser does with the way back, or what another app could try. */
    private fun comesBack(rest: String) = app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SigningIn.back(app) + rest)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun signIn(account: Context?) { begin(account); comesBack("?state=${state()}&iss=${Uri.encode(home)}&code=one-time") }

    @Test fun onlyThisAppTakesTheWayBack() {
        val all = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse(SigningIn.back(app))).addCategory(Intent.CATEGORY_BROWSABLE), 0)
        assertEquals(listOf(app.packageName), all.map { it.activityInfo.packageName })
    }

    @Test fun whatKeepsSomebodySignedInIsSealedAndBelongsToOnePerson() {
        add(one); add(two)
        val store = SignInStore(place(one))
        assertNull(store.who()); assertFalse(store.signedIn())
        assertTrue("an account of a server is locked without a sign-in", Sessions.locked(place(one)))
        store.save(SignInStore.Who(server, home, "person-1", "Alex"), "made-up-stay")
        assertEquals("made-up-stay", store.stay()); assertFalse(Sessions.locked(place(one)))
        assertTrue("the other account has nothing of it", Sessions.locked(place(two)))
        val file = java.io.File(place(one).noBackupFilesDir, SignInStore.ALIAS + ".bin")
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("made-up"))
        assertThrows(IOException::class.java) { store.save(SignInStore.Who(server, home, "person-2", "Sam"), "other") }
        assertThrows(IOException::class.java) { store.save(SignInStore.Who(server, "https://evil.example", "person-1", "Alex"), "other") }
        assertEquals("made-up-stay", store.stay())
        // Sealed for this server and person: with another address beside it, it opens for nobody.
        place(one).getSharedPreferences("gcai.signin", Context.MODE_PRIVATE).edit().putString("server", "https://evil.example").commit()
        assertThrows(IOException::class.java) { store.stay() }
        place(one).getSharedPreferences("gcai.signin", Context.MODE_PRIVATE).edit().putString("server", server).commit()
        file.copyTo(java.io.File(place(two).noBackupFilesDir, file.name), true)
        place(two).getSharedPreferences("gcai.signin", Context.MODE_PRIVATE).edit().putString("server", server).putString("issuer", home).putString("person", "person-1").commit()
        assertThrows("a copy opens in no other account", IOException::class.java) { SignInStore(place(two)).stay() }
        store.out()
        assertNull(store.stay()); assertTrue(Sessions.locked(place(one))); assertEquals("person-1", store.who()!!.person)
        Accounts.remove(app, one)
        assertNull("nothing is left", SignInStore(place(one)).who())
    }

    @Test fun theRealAnswerCountsAndNoOther() {
        begin(null)
        listOf("", "?state=wrong&code=one-time", "?error=access_denied&state=x").forEach { comesBack(it); Thread.sleep(400) }
        tools.runOnMainSync { assertEquals("a stranger's answer changes nothing", SigningIn.Now.BROWSER, SigningIn.now) }
        comesBack("?state=${state()}&code=one-time")
        until("the person") { SigningIn.got != null }
        tools.runOnMainSync { assertEquals("Alex", SigningIn.got!!.pass.name); SigningIn.cancel() }
        until("a sign-in that is not used is ended") { identity.revoked == listOf("made-up-stay-1") }
    }

    @Test fun itIsRenewedOnceForEverybodyAndEndsWhenIdentitySaysSo() {
        add(one)
        signIn(place(one))
        until("it is open") { !Sessions.locked(place(one)) }
        assertEquals("made-up-access-1", runBlocking { Sessions.fresh(place(one)) }.access)
        // As after a restart of the app: only what is sealed is left.
        Sessions.forget(one)
        assertEquals("made-up-access-2", runBlocking { Sessions.fresh(place(one)) }.access)
        assertEquals("the new one is kept", "made-up-stay-2", SignInStore(place(one)).stay())
        Sessions.forget(one); identity.away = true
        try { runBlocking { Sessions.fresh(place(one)) }; fail() } catch (failed: SignIn.Failed) { assertEquals(SignIn.Why.LATER, failed.why) }
        assertFalse("no connection is no reason to lock", Sessions.locked(place(one)))
        identity.away = false; identity.ended = true
        try { runBlocking { Sessions.fresh(place(one)) }; fail() } catch (failed: SignIn.Failed) { assertEquals(SignIn.Why.AGAIN, failed.why) }
        assertTrue(Sessions.locked(place(one)))
        assertTrue("a locked account does nothing by itself", Accounts.open(app).none { AccountSpace.id(it) == one })
        // Somebody else cannot open it.
        identity.ended = false; identity.person = "person-2"; identity.name = "Sam"
        signIn(place(one))
        until("somebody else is refused") { SigningIn.extra == SigningIn.Extra.OTHER_PERSON }
        assertTrue(Sessions.locked(place(one)))
        identity.person = "person-1"; identity.name = "Alex"
        signIn(place(one))
        until("the same person opens it") { !Sessions.locked(place(one)) }
        assertTrue("the browser had to ask this time", Uri.parse(browser).getQueryParameter("prompt") == "login")
        // A second time on the same phone.
        signIn(null)
        until("it is here already") { SigningIn.extra == SigningIn.Extra.ALREADY_HERE && SigningIn.name == "Alex" }
        val last = SignInStore(place(one)).stay()!!
        assertNull(runBlocking { Sessions.leave(place(one)) })
        assertTrue(Sessions.locked(place(one)))
        until("Identity hears of it") { identity.revoked.contains(last) }
    }

    /** Every step as a person sees it. The pictures are compared with the approved drawing. */
    @Test fun aPersonAddsAnAccountSignsOutAndComesBack() {
        OwnAi.kept(app).edit().putBoolean("welcomed", true).commit()
        tools.startActivitySync(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
        val screen = Accounts.screens[AccountSpace.FIRST]!!
        until("it is ready") { screen.ai != null }
        runBlocking { OwnAi.open(app).saveServer(server + "/v1", "made-up-token-made-up-token-made-up") }
        tools.runOnMainSync { screen.accountStep = AccountStep.SIGN_IN }
        Thread.sleep(1_200); picture("light-drawing-itself"); Thread.sleep(3_500); picture("light-ready")
        shell("cmd uimode night yes"); Thread.sleep(1_500); picture("dark-ready"); shell("cmd uimode night no"); Thread.sleep(1_000)
        identity.away = true
        tools.runOnMainSync { SigningIn.begin(app, server, null) { true } }
        until("no answer") { SigningIn.why == SignIn.Why.LATER }; picture("light-no-answer")
        identity.away = false
        begin(null); Thread.sleep(900); picture("light-browser")
        comesBack("?state=${state()}&code=one-time")
        until("the name can be changed") { screen.accountStep == AccountStep.NEW }; picture("light-name")
        tools.runOnMainSync { assertNull(screen.makeAccount("Alex", 0x3F4FA8, true, false, SigningIn.got)) }
        until("the new account is open") { Accounts.list(app).all.any { it.name == "Alex" && it.home == AccountList.Home.SERVER && Accounts.screens[it.id] != null } }
        val id = Accounts.list(app).all.first { it.name == "Alex" }.id
        val mine = Accounts.screens[id]!!
        tools.runOnMainSync { assertFalse(mine.locked); assertNull(SigningIn.got); mine.go(ConnectedChatActivity.Page.ACCOUNT) }
        picture("light-account")
        tools.runOnMainSync { mine.signOut() }
        until("it is locked") { mine.locked }
        shell("cmd uimode night yes"); Thread.sleep(4_500); picture("dark-signed-out"); shell("cmd uimode night no"); Thread.sleep(1_000)
        tools.runOnMainSync { mine.openAccounts() }; picture("light-signed-out-accounts"); tools.runOnMainSync { mine.accountsOpen = false }
        signIn(place(id))
        until("it is open again") { !mine.locked }
        picture("light-open-again")
        val last = SignInStore(place(id)).stay()!!
        tools.runOnMainSync { mine.removeAccount() }
        until("it is gone") { Accounts.list(app).all.none { it.id == id } }
        until("and signed out at Identity") { identity.revoked.contains(last) }
    }
}
