package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.IOException
import java.util.Collections
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Connecting services on real Android, with a stand-in for the service's sign-in and without a browser. The way back, the sealed store, the pages and the rules are the app's own. Refuses any other target. */
class ToolServiceRuntimeTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val real = ToolSigning.net
    private lateinit var screen: ConnectedChatActivity

    /** Takes new apps, wants the proof, and gives a new stay each time. */
    private inner class Service(val server: String, val app0: String = "made-up-app", val entrance: Boolean = true) : ToolSignIn.Net {
        private val home = "https://login.example.org"
        var challenge = ""; var stay = ""; var turn = 0; var ended = false; var another: String? = null
        val revoked: MutableList<String> = Collections.synchronizedList(ArrayList())
        fun sees(address: String) = Uri.parse(address).let { challenge = it.getQueryParameter("code_challenge")!!; another = it.getQueryParameter("prompt"); assertEquals(server, it.getQueryParameter("resource")); assertEquals(app0, it.getQueryParameter("client_id")) }
        @Synchronized override fun ask(address: String, form: Map<String, String>?, json: String?): SignIn.Reply {
            if (json != null) { assertEquals("only a service that takes new apps is asked to", "made-up-app", app0); assertTrue(json.contains(SigningIn.back(app)) || json.contains(SigningIn.back(app).replace("/", "\\/"))); return SignIn.Reply(201, """{"client_id":"made-up-app","token_endpoint_auth_method":"none"}""") }
            // The AI server at the same address has a sign-in of its own, and answers when Mesh does not.
            if (!entrance && address.endsWith("/mesh/mcp")) return SignIn.Reply(404, "")
            if (!entrance && address.contains("oauth-protected-resource")) return SignIn.Reply(200, """{"resource":"${server.removeSuffix("/mesh/mcp")}","authorization_servers":["$home"],"scopes_supported":["ai.data.read"]}""")
            if (address.contains("oauth-protected-resource")) return SignIn.Reply(200, """{"resource":"$server","authorization_servers":["$home"],"scopes_supported":["user:read"]}""")
            if (form == null) return SignIn.Reply(200, """{"issuer":"$home","authorization_endpoint":"$home/ask","token_endpoint":"$home/token","registration_endpoint":"$home/apps","revocation_endpoint":"$home/end","code_challenge_methods_supported":["S256"]}""")
            if (address.endsWith("/end")) { revoked += form["token"]!!; return SignIn.Reply(200, "") }
            val good = form["resource"] == server && if (form["grant_type"] == "authorization_code") form["code"] == "one-time" && SignIn.challenge(form["code_verifier"]!!) == challenge else !ended && form["refresh_token"] == stay
            if (!good) return SignIn.Reply(400, """{"error":"invalid_grant"}""")
            stay = "made-up-stay-${++turn}"
            return SignIn.Reply(200, """{"access_token":"made-up-access-$turn","token_type":"bearer","expires_in":300,"refresh_token":"$stay"}""")
        }
    }
    private val service = Service(ToolService.CLOUDFLARE.endpoint)
    private var browser: String? = null

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(900); shell("mkdir -p /data/local/tmp/services"); shell("screencap -p /data/local/tmp/services/$name.png") }
    private fun holds(node: android.view.accessibility.AccessibilityNodeInfo?, words: String): Boolean = node != null && (node.text?.contains(words) == true || (0 until node.childCount).any { holds(node.getChild(it), words) })
    /** What a person or a screen reader finds on the page. */
    private fun seen(words: String) { repeat(300) { if (holds(tools.uiAutomation.rootInActiveWindow, words)) return; Thread.sleep(100) }; fail("Not on the page: $words") }
    private fun on(task: () -> Unit) = tools.runOnMainSync(task)
    private fun further(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean = node != null && (node.isScrollable && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) || (0 until node.childCount).any { further(node.getChild(it)) })
    /** On a page that is longer than a small screen. */
    private fun below(words: String) { repeat(6) { repeat(15) { if (holds(tools.uiAutomation.rootInActiveWindow, words)) return; Thread.sleep(100) }; further(tools.uiAutomation.rootInActiveWindow); Thread.sleep(600) }; seen(words) }
    private fun mine(one: ToolService) = screen.accountsOf(one)

    /** Rooms of this test, so that it needs nothing from the ones before. */
    private var rooms = emptyList<Long>()
    private fun build() {
        rooms = WorkspaceStore(app).use { all -> listOf("Kitchen remodel", "Garden").map { name -> all.create(name).also { all.update(it, 0, name, "", "", "", "folder", "#3D5FB3", "system") } } }
        app.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).commit()
        Accounts.change(app) { it.open(AccountSpace.FIRST) }
        app.startActivity(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
    }
    private fun clear() { if (::screen.isInitialized) on { screen.finish() }; until("the screen closes") { Accounts.screens.isEmpty() }; WorkspaceStore(app).use { all -> rooms.forEach { all.remove(it) } } }

    @Before fun open() {
        shell("settings put global hide_error_dialogs 1")
        on { ToolSigning.cancel(); ToolSigning.net = service }
        build()
        until("the app") { Accounts.screens[AccountSpace.FIRST]?.let { one -> one.shelf.servers != null && one.projects.orEmpty().count { it.id in rooms } == 2 } == true }
        screen = Accounts.screens[AccountSpace.FIRST]!!
    }
    @After fun close() {
        if (::screen.isInitialized) on { screen.shelf.servers.orEmpty().filter { it.service != null }.forEach { screen.shelf.remove(it) { } } }
        if (::screen.isInitialized) until("nothing is left") { screen.shelf.servers.orEmpty().none { it.service != null } }
        on { ToolSigning.cancel(); ToolSigning.net = real }
        clear()
        shell("cmd uimode night no")
    }

    private fun signIn(name: String, onlyIn: Set<Long>?, another: Boolean = false, rest: String? = null) {
        browser = null
        on { screen.startConnect(ToolService.CLOUDFLARE); ToolSigning.begin(app, ToolWish(AccountSpace.FIRST, ToolService.CLOUDFLARE, name, onlyIn ?: setOf(ToolPlaces.CHATS), ToolService.CLOUDFLARE.endpoint), null, another) { browser = it; service.sees(it); true } }
        until("the browser is asked for") { ToolSigning.now == ToolSigning.Now.BROWSER }
        assertEquals("login.example.org", ToolSigning.host)
        rest?.let { comesBack(it); Thread.sleep(500); on { assertEquals("a stranger's answer changes nothing", ToolSigning.Now.BROWSER, ToolSigning.now) } }
        comesBack("?state=" + Uri.parse(browser).getQueryParameter("state") + "&code=one-time")
        until("$name is connected") { mine(ToolService.CLOUDFLARE).any { it.account == name && it.server.on } && ToolSigning.now == ToolSigning.Now.READY }
    }
    private fun comesBack(rest: String) = app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SigningIn.back(app) + rest)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /** What a service would have answered, because this emulator has no connection. */
    private fun offers(one: ToolShelf.Shelved, vararg all: McpTool) {
        until("its first check is over") { one.place.id !in screen.shelf.checking && mine(one.service!!).any { it.place.id == one.place.id && it.server.problem != null } }
        McpToolStore(app).use { it.offered(one.place.id, McpClient.Listing(all.toList(), 0, false), System.currentTimeMillis()) }
        on { screen.shelf.load() }
        until("its tools") { screen.shelf.find(one.place.id)!!.server.tools.size == all.size }
    }
    private fun tool(name: String, title: String, about: String, reads: Boolean) = McpTool(name, title, about, """{"type":"object"}""", reads)

    @Test fun twoAccountsOfOneServiceStayApartAndGoOnlyWhereTheyMay() {
        val project = screen.projects!!.single { it.id == rooms[0] }
        val other = screen.projects!!.single { it.id == rooms[1] }
        signIn("Family", null, rest = "?state=wrong&code=one-time")
        signIn("Work", setOf(project.id), another = true)
        assertEquals("a second account asks who it is", "select_account", service.another)
        val (family, work) = mine(ToolService.CLOUDFLARE).let { all -> all.single { it.account == "Family" } to all.single { it.account == "Work" } }
        offers(family, tool("sites", "List websites", "Shows your websites and their addresses", true), tool("publish", "Publish a website", "Puts a new version online", false), tool("remove", "Delete a website", "It is gone for everyone", false))
        offers(work, tool("sites", "List websites", "Shows your websites and their addresses", true))
        fun offered(id: Long) = screen.shelf.offer(id).items.map { it.serverLabel }.filter { it.startsWith("Cloudflare") }.toSet()
        on {
            assertEquals(setOf("Cloudflare Pages Family"), offered(0))
            assertEquals("on in chats is not on in a project", setOf("Cloudflare Pages Work"), offered(project.id)); assertTrue("off at first", offered(other.id).isEmpty())
            screen.shelf.use(work.place.id, other.id, true)
        }
        until("turned on there") { screen.shelf.where.uses(work.place.id, other.id) }
        on { assertEquals("and nowhere else", setOf("Cloudflare Pages Work"), offered(other.id)); assertEquals(setOf("Cloudflare Pages Family"), offered(0)); screen.shelf.use(work.place.id, other.id, false) }

        // Sealed, one file for each account, and nothing of it can be read.
        val files = File(app.noBackupFilesDir, McpKeys.PASSES).listFiles()!!
        assertEquals(setOf("${family.place.id}.bin", "${work.place.id}.bin"), files.map { it.name }.toSet())
        files.forEach { assertFalse(String(it.readBytes(), Charsets.ISO_8859_1).contains("made-up")) }
        assertThrows("it opens for no other address", IOException::class.java) { ToolDoor.key(app, family.place.id, "https://evil.example/mcp") }

        on { screen.shelf.allow(family.place.id, family0().server.find("sites").tool, McpTool.Permission.ALWAYS); screen.shelf.allow(family.place.id, family0().server.find("remove").tool, McpTool.Permission.NEVER) }
        until("the choices") { family0().server.find("remove").permission == McpTool.Permission.NEVER }
        // A task runs while nobody is there: only accounts chosen for it, and of those only what is always allowed.
        val alone = ToolShelf(app)
        assertTrue(alone.offerAlone(0, emptySet()).isEmpty); assertTrue(alone.offerAlone(0, setOf(work.place.id)).isEmpty)
        assertEquals(listOf("List websites"), alone.offerAlone(0, setOf(family.place.id, work.place.id)).items.map { it.tool.title })
        val everything = ToolOffer(family0().server.tools.map { ToolOffer.Item(1, family.place.id, family.place.label, it.tool) })
        val turn = alone.Turn(everything, 0, alone = true)
        for (title in listOf("Publish a website", "Delete a website")) assertTrue(title, turn.run(listOf(ToolCalls.Call("c$title".take(9), everything.items.single { it.tool.title == title }.alias, "{}")))[0].contains("Nothing was sent"))
        assertTrue("nothing reached the service", turn.uses.size == 2 && turn.uses.none { it.reached() }); alone.close()
        val edit = TaskEdit(null, "Morning overview", "Which of my websites changed since yesterday?").apply { tell = false }
        on { screen.editTask(edit) }; below("May use"); below("1 tool that you always allow"); picture("task-tools")
        on { edit.tools = setOf(family.place.id); screen.saveTask(edit) }
        until("the task is kept") { screen.tasks.orEmpty().any { it.title == "Morning overview" } }
        val task = screen.tasks!!.single { it.title == "Morning overview" }; assertEquals(setOf(family.place.id), Tasks.accounts(app, task.uid))
        on { val again = TaskEdit(task); screen.editTask(again); assertEquals(setOf(family.place.id), again.tools); assertFalse(again.changed()); screen.deleteTask(task) }
        until("it is gone") { screen.tasks.orEmpty().none { it.uid == task.uid } }; assertTrue(Tasks.accounts(app, task.uid).isEmpty())
        on { screen.openPage(ConnectedChatActivity.Page.PLUGINS) }; seen("Other services"); picture("plugins")
        on { screen.openService(ToolService.CLOUDFLARE) }; seen("What may it do without asking?"); picture("service")
        on { screen.openServer(work.place.id) }; seen("Where may it be used?"); seen("Chats without a project"); picture("account")
        on { screen.startConnect(ToolService.GMAIL) }; Thread.sleep(500)
        on { screen.openProject(project.id); screen.openPage(ConnectedChatActivity.Page.PROJECT_TOOLS); screen.shelf.use(family.place.id, project.id, true) }; seen("Everything from Plugins is here."); until("both are on") { offered(project.id).size == 2 }; picture("project")
        shell("cmd uimode night yes"); Thread.sleep(1_500)
        screen = Accounts.screens[AccountSpace.FIRST]!!
        on { screen.openPage(ConnectedChatActivity.Page.PLUGINS) }; picture("plugins-dark")
        on { screen.openService(ToolService.CLOUDFLARE) }; picture("service-dark")
        shell("cmd uimode night no"); shell("settings put system font_scale 2.0"); Thread.sleep(1_500)
        screen = Accounts.screens[AccountSpace.FIRST]!!
        on { screen.openPage(ConnectedChatActivity.Page.PLUGINS) }; picture("plugins-large")
        shell("settings put system font_scale 1.0"); Thread.sleep(1_500)
        screen = Accounts.screens[AccountSpace.FIRST]!!
    }
    /** One tap sets every tool of an account. What could do more harm goes on asking, and Never stays. */
    @Test fun oneChoiceCoversEveryToolUpToItsRisk() {
        fun press(words: String) { fun find(node: android.view.accessibility.AccessibilityNodeInfo?): Boolean = node != null && (holds(node, words) && node.isClickable && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) || (0 until node.childCount).any { find(node.getChild(it)) })
            repeat(100) { if (find(tools.uiAutomation.rootInActiveWindow)) return; Thread.sleep(100) }; fail("Cannot be pressed: $words") }
        fun set() = family0().server.tools.associate { it.tool.name to it.permission.name }
        signIn("Family", null)
        val one = family0()
        offers(one, tool("list_sites", "List websites", "Shows your websites and their addresses", true), tool("add_note", "Add a note", "Writes a note to a website", false), tool("publish_site", "Publish a website", "Puts a new version online", false), tool("delete_site", "Delete a website", "It is gone for everyone", false))
        on { assertNull(family0().level); assertEquals("nothing is allowed at first", setOf("ASK"), set().values.toSet()); screen.openService(ToolService.CLOUDFLARE) }
        seen("What may it do without asking?"); press("Medium risk")
        until("up to medium") { set() == mapOf("list_sites" to "ALWAYS", "add_note" to "ALWAYS", "publish_site" to "ASK", "delete_site" to "ASK") && family0().level == ToolRisk.MEDIUM }; picture("risk")
        on { screen.openTools(one.place.id) }; seen("Each tool"); below("Critical risk"); picture("risk-tools")
        on { screen.shelf.allow(one.place.id, family0().server.find("publish_site").tool, McpTool.Permission.NEVER); screen.shelf.allow(one.place.id, family0().server.find("list_sites").tool, McpTool.Permission.ASK) }
        until("single changes") { set()["publish_site"] == "NEVER" && family0().differ == 1 }
        on { screen.openService(ToolService.CLOUDFLARE) }; below("1 is set otherwise")
        // The highest choice asks once more, and saying no changes nothing.
        press("Critical risk"); seen("Nothing asks you first"); picture("risk-warning"); press("Keep asking"); Thread.sleep(800); on { assertEquals(ToolRisk.MEDIUM, family0().level) }
        press("Critical risk"); seen("Nothing asks you first"); press("Allow everything")
        until("everything but Never") { set() == mapOf("list_sites" to "ALWAYS", "add_note" to "ALWAYS", "publish_site" to "NEVER", "delete_site" to "ALWAYS") && family0().level == ToolRisk.CRITICAL }
        // A tool that changed asks again, whatever was chosen, and so does a new one.
        McpToolStore(app).use { it.offered(one.place.id, McpClient.Listing(family0().server.tools.map { it.tool }.filter { it.name != "add_note" } + tool("add_note", "Add a note", "Now it also mails it", false) + tool("get_visits", "Count visits", "", true), 0, false), System.currentTimeMillis()) }
        on { screen.shelf.load() }; until("they ask") { set()["add_note"] == "ASK" && set()["get_visits"] == "ASK" && family0().differ == 2 }
        press("Ask every time"); until("back to asking") { set().filterKeys { it != "publish_site" }.values.toSet() == setOf("ASK") && set()["publish_site"] == "NEVER" && family0().level == null }
        // Another page of the app finds the same, and nothing of it stays when the account is gone.
        on { screen.shelf.level(family0(), ToolRisk.LOW) }; until("kept") { family0().level == ToolRisk.LOW }
        on { screen.shelf.remove(family0()) { } }; until("gone") { mine(ToolService.CLOUDFLARE).isEmpty() }
        assertTrue(app.getSharedPreferences("gcai_tool_places", Context.MODE_PRIVATE).all.keys.none { it == "level." + one.place.id })
    }

    private fun family0() = mine(ToolService.CLOUDFLARE).single { it.account == "Family" }

    @Test fun meshIsReachedThroughTheServerOfTheAccountAndOnlyThere() {
        val server = "https://ai.example.home"
        on { assertNull("an account on the phone alone has no Mesh", screen.shelf.mesh()); screen.openPage(ConnectedChatActivity.Page.PLUGINS) }
        seen("Needs an account on your GoreeCloud server")
        SignInStore(app).save(SignInStore.Who(server, "https://id.example.home/realms/family", "person-1", "Alex"), "made-up-stay")
        try {
            on { assertEquals("$server/mesh/mcp", screen.shelf.mesh()); screen.shelf.load(); screen.startConnect(ToolService.MESH) }
            picture("connect-mesh"); below("It only looks things up")
            // A server without the entrance says so, and nobody is signed in to anything else instead.
            fun ask(net: Service) = on { ToolSigning.cancel(); ToolSigning.net = net; ToolSigning.begin(app, ToolWish(AccountSpace.FIRST, ToolService.MESH, "", setOf(ToolPlaces.CHATS), "$server/mesh/mcp"), ToolService.MESH_APP, false) { browser = it; net.sees(it); true } }
            browser = null
            ask(Service("$server/mesh/mcp", ToolService.MESH_APP, entrance = false))
            until("it says so") { ToolSigning.now == ToolSigning.Now.TROUBLE && ToolSigning.why == SignIn.Why.NONE }
            assertNull(browser); seen("Your server has no entrance to Mesh.")
            ask(Service("$server/mesh/mcp", ToolService.MESH_APP))
            until("the browser") { ToolSigning.now == ToolSigning.Now.BROWSER }
            comesBack("?state=" + Uri.parse(browser).getQueryParameter("state") + "&code=one-time")
            until("Mesh is connected") { mine(ToolService.MESH).size == 1 && ToolSigning.now == ToolSigning.Now.READY }
            val mesh = mine(ToolService.MESH).single()
            assertEquals("GoreeCloud Mesh", mesh.place.label); assertEquals("GoreeCloud Mesh", mesh.account)
            offers(mesh, tool("find", "Find", "Search every connected app for a capability", true), tool("read", "Read", "Run a read-only capability", true))
            on { assertEquals(setOf("GoreeCloud Mesh"), screen.shelf.offer(0).items.map { it.serverLabel }.filter { it.startsWith("GoreeCloud") }.toSet()); screen.openPage(ConnectedChatActivity.Page.PLUGINS) }
            seen("Works through GoreeCloud Mesh"); picture("plugins-mesh")
            on { screen.shelf.remove(mesh) { } }
            until("it is gone") { mine(ToolService.MESH).isEmpty() }
        } finally { app.getSharedPreferences("gcai.signin", Context.MODE_PRIVATE).edit().clear().commit(); on { screen.shelf.load() } }
    }

    @Test fun aSignInIsRenewedOnceAndEndsWhenTheServiceSaysSo() {
        signIn("Family", null)
        val one = family0()
        val key = ToolDoor.key(app, one.place.id, one.place.endpoint)!!
        assertEquals("made-up-access-1", key.concatToString())
        assertEquals("not renewed without a reason", "made-up-access-1", ToolDoor.key(app, one.place.id, one.place.endpoint)!!.concatToString())
        assertEquals("made-up-access-2", ToolDoor.key(app, one.place.id, one.place.endpoint, key)!!.concatToString())
        assertEquals("somebody else renewed it already", "made-up-access-2", ToolDoor.key(app, one.place.id, one.place.endpoint, key)!!.concatToString())
        service.ended = true
        try { ToolDoor.key(app, one.place.id, one.place.endpoint, "made-up-access-2".toCharArray()); fail() } catch (failed: SignIn.Failed) { assertEquals(SignIn.Why.AGAIN, failed.why) }
        on { screen.shelf.remove(one) { } }
        until("it is gone here") { mine(ToolService.CLOUDFLARE).isEmpty() }
        assertFalse(McpKeys.passes(app).has(one.place.id))
        until("and at the service") { service.revoked == listOf("made-up-stay-2") }
    }

    @Test fun anAccountThatCannotBeKeptLeavesNothingBehind() {
        signIn("Family", null)
        // The same name again: refused, and the new sign-in is ended at the service.
        on { ToolSigning.begin(app, ToolWish(AccountSpace.FIRST, ToolService.CLOUDFLARE, "family", setOf(ToolPlaces.CHATS), ToolService.CLOUDFLARE.endpoint), null, true) { browser = it; service.sees(it); true } }
        until("the browser") { ToolSigning.now == ToolSigning.Now.BROWSER }
        comesBack("?state=" + Uri.parse(browser).getQueryParameter("state") + "&code=one-time")
        until("it is refused") { screen.shelf.problem == "You already have an account with that name" && ToolSigning.got == null }
        until("and ended") { service.revoked == listOf("made-up-stay-2") }
        on { assertEquals(1, mine(ToolService.CLOUDFLARE).size) }
        // A key instead of a sign-in, only for one project.
        val project = screen.projects!!.single { it.id == rooms[0] }
        var made = 0L
        on { screen.shelf.connect(ToolService.GITHUB, "GoreeCloud", setOf(project.id), "made-up-key".toCharArray(), null, { made = it }) }
        until("it is there") { made != 0L && mine(ToolService.GITHUB).size == 1 }
        on { val hub = mine(ToolService.GITHUB).single(); assertTrue(hub.hasKey && !hub.signedIn); assertFalse(screen.shelf.uses(hub, 0)); assertTrue(screen.shelf.uses(hub, project.id)) }
    }

    /** Builds up to 34 had a second page for servers of a project. What was saved there could not be used by any chat. */
    @Test fun aServerThatWasSavedInsideAProjectIsUsedThere() {
        val (kitchen, garden) = rooms
        fun save(project: Long, name: String, address: String) = WorkspaceStore(app).use { all -> McpDefinitionStore(app, all).use { it.add(project, it.list(project).revision, name, address, "general") } }
        save(kitchen, "GitHub", ToolService.GITHUB.endpoint)
        on { screen.shelf.load() }
        until("it is in Plugins") { mine(ToolService.GITHUB).singleOrNull()?.server?.on == true }
        on { val hub = mine(ToolService.GITHUB).single(); assertTrue(screen.shelf.uses(hub, kitchen)); assertFalse(screen.shelf.uses(hub, garden)); assertFalse(screen.shelf.uses(hub, 0)) }
        // It cannot be reached here, and the chat says so instead of seeming not to know it.
        on { screen.shelf.check(mine(ToolService.GITHUB).single().place.id) }
        until("the reason is known") { screen.shelf.missing(kitchen).singleOrNull()?.second == "It is not answering." && screen.shelf.missing(garden).isEmpty() }
        on { screen.newChatIn(kitchen); screen.openPage(ConnectedChatActivity.Page.CHAT) }
        // The person's own server answers without tools, so there is nothing to miss when it is the only one.
        var own = false; on { own = screen.own() }
        if (!own) { seen("GitHub cannot be used now. It is not answering."); picture("missing") }
        // The other project wanted the same service. It gets the account that is already there, once.
        save(garden, "My GitHub", ToolService.GITHUB.endpoint)
        on { screen.shelf.load() }
        until("the garden too") { mine(ToolService.GITHUB).singleOrNull()?.let { screen.shelf.uses(it, garden) && screen.shelf.uses(it, kitchen) && !screen.shelf.uses(it, 0) } == true }
    }

    /** One server that never answers used to hold up every switch on the page. */
    @Test fun aServerThatDoesNotAnswerHoldsNothingUp() {
        val before = ToolShelf.client; val free = java.util.concurrent.CountDownLatch(1)
        ToolShelf.client = { address, key -> McpClient(address, key) { free.await(); throw IOException("Nobody") } }
        try {
            var made = 0L
            on { screen.shelf.connect(ToolService.GITHUB, "Slow", setOf(ToolPlaces.CHATS), "made-up-key".toCharArray(), null, { made = it }) }
            until("it is being asked") { made != 0L && made in screen.shelf.checking }
            for (now in listOf(false, true, false)) { on { screen.shelf.turn(made, now) }; until("the switch moves at once", 5) { screen.shelf.find(made)?.server?.on == now } }
            on { screen.shelf.use(made, rooms[0], true) }; until("it was off as a whole, so it comes back only there", 5) { screen.shelf.where.of(made) == setOf(rooms[0]) && screen.shelf.find(made)?.server?.on == true }
            on { assertTrue("it is still being asked", made in screen.shelf.checking) }
            free.countDown()
            until("then it says why, and the choices stay") { made !in screen.shelf.checking && screen.shelf.find(made)!!.let { it.server.problem == "It is not answering." && it.server.on } && screen.shelf.where.of(made) == setOf(rooms[0]) }
            // Removed while it is asked: nothing of it comes back afterwards.
            val again = java.util.concurrent.CountDownLatch(1); ToolShelf.client = { address, key -> McpClient(address, key) { again.await(); throw IOException("Nobody") } }
            on { screen.shelf.check(made); screen.shelf.remove(screen.shelf.find(made)!!) { } }; until("it is gone", 5) { screen.shelf.find(made) == null }
            again.countDown(); until("the question ended") { made !in screen.shelf.checking }; assertNull(screen.shelf.find(made)); assertEquals(0L, McpToolStore(app).use { it.read(made).checkedAt })
        } finally { free.countDown(); ToolShelf.client = before }
    }

    /** Chat and activity in one view: what was done folds into one line, opens in place, and what went wrong stays in view. */
    @Test fun whatWasDoneStandsInTheChatItself() {
        fun press(node: android.view.accessibility.AccessibilityNodeInfo?, words: String): Boolean = node != null && (holds(node, words) && node.isClickable && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) || (0 until node.childCount).any { press(node.getChild(it), words) })
        fun gone(words: String) { repeat(50) { if (!holds(tools.uiAutomation.rootInActiveWindow, words)) return; Thread.sleep(100) }; fail("Still on the page: $words") }
        val good = ToolUse("Gmail Family", "Search mail", ToolUse.Outcome.ALWAYS, "Query: tiles", "Two messages", false, 1_000); val bad = ToolUse("GitHub Work", "Merge a pull request", ToolUse.Outcome.NOT_NOW, "Number: 7", "", false, 2_000)
        fun chat(title: String, vararg used: ToolUse) = ChatLibrary.newId().also { id -> ChatLibrary(app).save(id, title, System.currentTimeMillis(), OpenRouterHistory.empty().append(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "What is new about the tiles?", "They arrive on **Tuesday**, says $title.", null),
            OpenRouterRun("synthetic/example-model", 900, 60, 0.003, 12_400), emptyList(), used.toList())) }
        val all = listOf(chat("Made-up steps", good, good), chat("Made-up trouble", good, bad), chat("Made-up words"))
        try {
            on { screen.refreshChats() }; until("the chats") { screen.chats.count { it.id in all } == 3 }
            fun open(id: String) { on { screen.openChat(screen.chats.single { it.id == id }, ConnectedChatActivity.Page.HOME) }; seen("They arrive on Tuesday, says ${screen.chats.single { it.id == id }.title}.") }
            open(all[0]); seen("GoreeCloud AI"); seen("2 steps in 12.4 s"); assertFalse("folded", holds(tools.uiAutomation.rootInActiveWindow, "Search mail")); picture("one-view")
            assertTrue(press(tools.uiAutomation.rootInActiveWindow, "2 steps in 12.4 s")); seen("Gmail Family, always allowed"); picture("one-view-open")
            assertTrue(press(tools.uiAutomation.rootInActiveWindow, "Search mail")); seen("Two messages")
            assertTrue(press(tools.uiAutomation.rootInActiveWindow, "2 steps in 12.4 s")); gone("Search mail")
            open(all[1]); seen("2 steps in 12.4 s"); seen("GitHub Work, you chose Not now"); assertFalse("only what went wrong", holds(tools.uiAutomation.rootInActiveWindow, "Search mail")); picture("one-view-trouble")
            open(all[2]); gone("steps in 12.4 s"); gone("Not now"); picture("one-view-simple")
            shell("cmd uimode night yes"); Thread.sleep(1_500); screen = Accounts.screens[AccountSpace.FIRST]!!; open(all[1]); picture("one-view-dark")
        } finally { shell("cmd uimode night no"); all.forEach { try { ChatLibrary(app).remove(it) } catch (_: IOException) { } } }
    }

    @Test fun aHundredToolsCanBeOnAndEachIsStillAsked() {
        signIn("Family", null)
        val one = family0()
        offers(one, tool("list_sites", "List websites", "Shows your websites and their addresses", true), *Array(120) { tool("other_$it", "Other $it", "Something else", false) })
        on { screen.shelf.allow(one.place.id, family0().server.find("other_7").tool, McpTool.Permission.NEVER) }; until("one is never allowed") { family0().server.find("other_7").permission == McpTool.Permission.NEVER }
        var offer = ToolOffer.NONE; on { offer = screen.shelf.offer(0) }
        assertTrue(offer.looks); assertTrue(offer.items.size >= 120); assertTrue("the model does not hear of it", offer.items.none { it.tool.name == "other_7" })
        val shelf = ToolShelf(app); val turn = shelf.Turn(offer, 0, alone = true)
        fun ask(name: String, input: Map<String, Any?>) = turn.run(listOf(ToolCalls.Call("c", name, Json.write(input))))[0]
        val found = ask(ToolOffer.FIND, mapOf("query" to "list my websites")); val alias = Json.`object`(found.lines()[0])["tool"] as String
        assertEquals("List websites", offer.find(alias).tool.title); assertTrue("looking is not using", turn.uses.isEmpty())
        // Found or not, the person's permission decides. Nobody is there, and it asks, so nothing is sent.
        assertTrue(ask(ToolOffer.USE, mapOf("tool" to alias, "input" to emptyMap<String, Any?>())).contains("Nobody is there to allow this tool"))
        assertTrue(turn.uses.single().let { it.tool == "List websites" && !it.reached() })
        assertTrue(ask(ToolOffer.USE, mapOf("tool" to "s1_other_7", "input" to emptyMap<String, Any?>())).contains("no tool with that name")); assertTrue(ask(ToolOffer.USE, mapOf("input" to "{}")).contains("Say which tool"))
        shelf.close()
    }

    /** Only the page with a field for a key is protected from being captured. */
    @Test fun thePageForConnectingSaysWhatWillHappen() {
        on { screen.startConnect(ToolService.DESKTOP) }
        Thread.sleep(1_000)
        picture("connect")
        on { screen.startConnect(ToolService.GMAIL) }; Thread.sleep(600)
        picture("connect-google")
    }
}
