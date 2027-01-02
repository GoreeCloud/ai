package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URL
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * An account kept on a server, on real Android: two accounts of one person stand for two phones, with the app's own storage,
 * locks and network code. The server is a stand-in with the rules of docs/SERVER-ACCOUNTS.md, and for one test the real program. Refuses any other target.
 */
class KeepingTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val here = "00000000000000f1"
    private val there = "00000000000000f2"
    private fun place(id: String) = AccountSpace.of(app, id)
    private val address = "https://ai.example.home"
    /** Where scripts/qa_account_server.py can be reached, or null. */
    private val real: String? = InstrumentationRegistry.getArguments().getString("gcAccountServer")
    private val identity = "https://id.example.home/realms/family"

    private class Row(var revision: Long, var seq: Long, var value: String?)
    /** Knows one person. Files are taken only when they are what they say, and nothing is saved over something newer. */
    private inner class Server : Thread("keep-server"), AutoCloseable {
        private val door = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val at = "http://127.0.0.1:${door.localPort}"
        val rows = LinkedHashMap<String, Row>(); val files = HashMap<String, ByteArray>(); var newest = 0L
        @Volatile var says = 0; @Volatile var pages = 500; @Volatile var pass = ""; @Volatile var posts = 0; @Volatile var memory = true
        init { isDaemon = true; start() }
        override fun run() { while (true) { val one = try { door.accept() } catch (_: SocketException) { return }
            try { one.use { socket ->
                val from = socket.getInputStream(); val head = StringBuilder()
                while (!head.endsWith("\r\n\r\n")) { val c = from.read(); if (c < 0) return@use; head.append(c.toChar()) }
                val size = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                val body = ByteArray(size); var got = 0
                while (got < size) { val n = from.read(body, got, size - got); if (n < 0) break; got += n }
                val (method, path) = head.lineSequence().first().split(" ")
                val (code, out) = if ("authorization: bearer $pass\r\n" !in head.toString().lowercase()) 401 to "{}".toByteArray() else if (says != 0) says to "{}".toByteArray() else synchronized(rows) { answer(method, path.removePrefix("/v1/account"), body) }
                socket.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush() }
            } } catch (_: IOException) { } } }
        private fun data(of: Map<String, Any?>) = 200 to Json.write(mapOf("data" to of)).toByteArray()
        private fun no(code: Int, type: String) = code to "{\"error\":{\"type\":\"$type\",\"message\":\"x\"}}".toByteArray()
        private fun answer(method: String, path: String, body: ByteArray): Pair<Int, ByteArray> {
            if (method == "PUT") { val sha = path.removePrefix("/files/"); if (AccountSync.hex(body) != sha) return no(400, ""); files[sha] = body; return data(mapOf("saved" to true)) }
            if (path.startsWith("/files/") && method == "GET") return files[path.removePrefix("/files/")]?.let { 200 to it } ?: no(404, "missing")
            if (path == "/files/missing") return data(mapOf("missing" to Json.list(Json.`object`(String(body))["files"]).filter { it !in files }))
            if (method == "GET" && path.isEmpty()) return data(mapOf("epoch" to "one") + if (memory) mapOf("kinds" to listOf("chat", "memory")) else emptyMap())
            if (method == "GET") {
                var after = Regex("after=(\\d+)").find(path)!!.groupValues[1].toLong(); val out = ArrayList<Any?>(); var more = false
                for ((key, row) in rows.entries.sortedBy { it.value.seq }) if (row.seq > after) {
                    if (out.size == pages) { more = true; break }
                    after = row.seq
                    out += mapOf("kind" to key.substringBefore('/'), "id" to key.substringAfter('/'), "revision" to row.revision) + (row.value?.let { mapOf("value" to Json.parse(it)) } ?: mapOf("deleted" to true))
                }
                return data(mapOf("records" to out, "next" to after, "more" to more, "epoch" to "one"))
            }
            posts++
            val changes = Json.list(Json.`object`(String(body))["changes"]).map { Json.`object`(it) }
            for (one in changes) {
                if (one["kind"] == "memory" && !memory) return no(400, "")
                if (Json.write(one["base"]).toLong() != (rows["${one["kind"]}/${one["id"]}"]?.revision ?: 0L)) return no(409, "conflict")
                if (one["files"]?.let { Json.list(it) }.orEmpty().any { it !in files }) return no(404, "missing")
                if (!(one["id"] as String).matches(Regex("[A-Za-z0-9_-]{1,64}"))) return no(400, "")
            }
            return data(mapOf("saved" to changes.map { one -> val row = rows.getOrPut("${one["kind"]}/${one["id"]}") { Row(0, 0, null) }; row.revision++; row.seq = ++newest; row.value = if (one["deleted"] == true) null else Json.write(one["value"]); mapOf("kind" to one["kind"], "id" to one["id"], "revision" to row.revision) }))
        }
        override fun close() = door.close()
    }
    private lateinit var server: Server
    private val opens = AccountLine.opens

    private fun pass() = SignIn.Pass(identity, "person-1", "Alex", server.pass, "made-up-stay", System.currentTimeMillis() + 600_000)
    @Before fun begin() {
        server = Server().also { it.pass = InstrumentationRegistry.getArguments().getString("gcAccountPass") ?: "made-up-access" }
        AccountLine.opens = { place -> if (!place.toString().startsWith("$address/v1/account/") && place.toString() != "$address/v1/account") throw IOException("Not its own server: $place"); URL((real ?: server.at) + place.path + (place.query?.let { "?$it" } ?: "")).openConnection() as HttpURLConnection }
        for ((id, name) in listOf(here to "First phone", there to "Second phone")) {
            Accounts.change(app) { it.add(AccountList.Account(id, name, 0x3F4FA8, AccountList.Home.SERVER)) }
            assertTrue(runBlocking { Sessions.open(place(id), address, pass()) })
        }
    }
    @After fun remove() {
        tools.runOnMainSync { Accounts.screens.values.toList().forEach { it.finish() } }
        until("the screens close") { Accounts.screens.isEmpty() }
        AccountLine.opens = opens; server.close()
        listOf(here, there).forEach { if (Accounts.list(app).all.any { one -> one.id == it }) Accounts.remove(app, it) }
        shell("cmd uimode night no")
    }

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(900); shell("mkdir -p /data/local/tmp/keeping"); shell("screencap -p /data/local/tmp/keeping/$name.png") }
    private fun keep(id: String) = assertEquals(AccountSync.Result.DONE, Keeping.run(place(id)))
    private fun both() { keep(here); keep(there); keep(here) }
    private fun all(id: String): Map<String, String> = SyncStore(place(id)).use { AccountPhone(place(id), it).now().also { all -> assertTrue(all.unreadable.isEmpty()) }.things.mapValues { (_, one) -> one.value() } }
    private fun same() { val one = all(here); val two = all(there); assertEquals(one.keys, two.keys); one.forEach { (key, value) -> assertEquals(key, value, two[key]) } }
    private fun say(to: OpenRouterHistory, vararg words: String, given: List<Attachment> = emptyList()) = words.toList().chunked(2).fold(to) { all, (asked, said) -> all.appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, asked, said, null), OpenRouterRun("google/gemini-flash", 10, 20, 0.0000123, 900), given) }
    private fun asked(id: String, chat: String) = ChatLibrary(place(id)).load(chat).exchanges().map { it.prompt }
    private val photo: ByteArray get() = ByteArray(5_000) { it.toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte() }

    /** Something of every kind. Gives the chat with the picture and the project. */
    private fun fill(id: String): Pair<String, Long> {
        val at = place(id)
        val room = WorkspaceStore(at).use { all -> all.create("Garden").also { all.update(it, 0, "Garden", "Plants", "Be brief", "", "folder", "#0E5C40", "system"); all.saveDraft(it, "A draft") } }
        ProjectFiles(at).add(room, "plants.md", "md", "# Ferns\nThey like shade.\n", true)
        val chat = ChatLibrary.newId()
        val picture = Attachment.picture("Boat.jpg", photo, 800, 600)
        ChatFiles(at).put(chat, picture, photo)
        ChatLibrary(at).save(chat, "Boat trip", 1_800_000_000_000, room, true, say(say(OpenRouterHistory.empty(), "What is this", "A boat", given = listOf(picture)), "And now", "Still a boat \u26f5"))
        ChatLibrary(at).save(ChatLibrary.newId(), "Dinner", 1_800_000_001_000, say(OpenRouterHistory.empty(), "Dinner?", "Soup"))
        PromptStore(at).use { it.save(PromptStore.Prompt(ChatLibrary.newId(), "Kind reply", "Write to [name]", "Writing", false)) }
        DocStore(at).put(DocStore.Saved(DocStore.newId(), "Packing", "# Warm things\n- socks\n", 1_800_000_000_500))
        TaskStore(at).use { it.save(ChatLibrary.newId(), "Morning", "What is new", Schedule(Schedule.Repeat.DAILY, 0, 0, null, LocalTime.of(7, 30)), room, false, true, true, System.currentTimeMillis()) }
        WorkspaceStore(at).use { rooms -> McpDefinitionStore(at, rooms).use { it.add(McpDefinitionStore.PERSONAL, 0, "Home", "https://tools.example/mcp", "general") } }
        MemoryStore(at).use { it.add(listOf(ProjectMemory.Fact(ChatLibrary.newId(), room, "The bed is 2 m long", 5), ProjectMemory.Fact(ChatLibrary.newId(), ProjectMemory.SHARED, "Uses metric", 6))); it.rules(room, ProjectMemory.Rules(true, true, "LONG", 60, true)) }
        OwnAi.kept(at).edit().putInt("router_day_limit", 75).putBoolean("glass", false).putString("project_pins", "").putLong("router_spent", 5).commit()
        return chat to room
    }

    @Test fun aSecondPhoneHasEverythingAndNothingIsSentTwice() {
        val (chat, _) = fill(here)
        keep(here)
        val sent = server.posts
        server.pages = 3
        keep(there)
        same()
        assertEquals("the second phone sends nothing back", sent, server.posts)
        val at = place(there)
        val talk = ChatLibrary(at).list().chats.single { it.id == chat }
        assertTrue(talk.pinned); assertEquals("Garden", WorkspaceStore(at).use { it.read(talk.project).name }); assertEquals(listOf("A draft"), WorkspaceStore(at).use { all -> all.drafts(talk.project).map { it.text } })
        val picture = ChatLibrary(at).load(chat).exchanges()[0].given.single()
        assertArrayEquals(photo, ChatFiles(at).get(chat, picture))
        assertEquals("# Ferns\nThey like shade.\n", ProjectFiles(at).let { files -> files.text(files.list(talk.project).items.single()) })
        val task = TaskStore(at).use { it.list().single() }
        assertFalse("two phones never ask the same", task.on); assertEquals(talk.project, task.project); assertTrue(TaskStore(place(here)).use { it.list().single().on })
        assertEquals(75, OwnAi.kept(at).getInt("router_day_limit", 0)); assertFalse("what a phone spent stays with it", OwnAi.kept(at).contains("router_spent"))
        assertTrue(server.rows.keys.none { it.startsWith("secret/") }); assertTrue(server.rows.values.none { "made-up" in it.value.orEmpty() })
        both(); same(); assertEquals(sent, server.posts)
        SyncStore(place(here)).use { assertTrue(AccountSync(AccountPhone(place(here), it), AccountLine(place(here), address), it).differs().isEmpty()) }
    }

    @Test fun whatProjectsRememberIsTheSameEverywhereAndGoesWithThem() {
        val (_, room) = fill(here)
        fun facts(id: String) = MemoryStore(place(id)).use { it.facts() }
        // A server from before keeps everything else, and memory stays here.
        server.memory = false; both(); assertTrue(facts(there).isEmpty()); assertEquals(2, facts(here).size); assertTrue(server.rows.keys.any { it.startsWith("task/") })
        server.memory = true; both(); same()
        val far = WorkspaceStore(place(there)).use { it.projects().single().id }
        assertEquals(setOf("The bed is 2 m long" to far, "Uses metric" to ProjectMemory.SHARED), facts(there).map { it.words to it.project }.toSet()); assertEquals("LONG", MemoryStore(place(there)).use { it.rules()[far]!!.reach })
        // Both decided something else: it remembers only when both want it.
        MemoryStore(place(here)).use { it.rules(room, ProjectMemory.Rules(false, true, "SHORT", 0, false)) }; MemoryStore(place(there)).use { it.rules(far, ProjectMemory.Rules(true, false, "", 10, true)) }
        both(); keep(there); same(); assertFalse(MemoryStore(place(there)).use { it.rules()[far]!!.remember }); assertTrue(MemoryStore(place(here)).use { it.rules()[room]!!.here })
        // Both changed the same fact: no words are lost.
        val one = facts(here).single { it.project == ProjectMemory.SHARED }
        MemoryStore(place(here)).use { it.add(listOf(ProjectMemory.Fact(one.id, 0, "Uses meters", 7))) }; MemoryStore(place(there)).use { it.add(listOf(ProjectMemory.Fact(one.id, 0, "Uses feet", 8))) }
        both(); keep(there); same(); assertEquals(setOf("Uses meters", "Uses feet"), facts(here).filter { it.project == 0L }.map { it.words }.toSet())
        // The project goes on one phone, and what it remembered goes on both.
        ChatLibrary(place(there)).list().chats.filter { it.project == far }.forEach { ChatLibrary(place(there)).move(it.id, 0) }
        ProjectFiles(place(there)).removeAll(far); TaskStore(place(there)).use { it.leave(far) }; MemoryStore(place(there)).use { it.leave(far) }; WorkspaceStore(place(there)).use { it.remove(far) }
        both(); same(); assertTrue(facts(here).all { it.project == ProjectMemory.SHARED }); assertTrue(MemoryStore(place(here)).use { it.rules() }.isEmpty())
    }

    @Test fun twoPhonesWriteInOneChatWithoutAConnection() {
        val (chat, _) = fill(here)
        both()
        val one = ChatLibrary(place(here)); val two = ChatLibrary(place(there))
        one.keep(chat, "", 1_800_000_002_000, 0, false, one.load(chat), say(one.load(chat), "From one", "1"))
        two.keep(chat, "", 1_800_000_003_000, 0, false, two.load(chat), say(two.load(chat), "From two", "2", "Two again", "3"))
        two.rename(chat, "Boat trip in May"); one.pin(chat, false)
        both(); same()
        assertEquals(5, asked(here, chat).size); assertEquals(asked(here, chat), asked(there, chat)); assertEquals("What is this", asked(here, chat)[0]); assertTrue(asked(here, chat).containsAll(listOf("From one", "From two", "Two again")))
        assertEquals("the chat that was used last says its name", "Boat trip in May", one.list().chats.single { it.id == chat }.title)
        // Asked again on one phone: the answer before goes away on both.
        one.keep(chat, "", 1_800_000_004_000, 0, false, one.load(chat), say(one.load(chat).withoutLatest(), "Better", "4"))
        both(); same(); assertEquals(5, asked(there, chat).size); assertTrue("Better" in asked(there, chat))
    }

    @Test fun deletingGoesEverywhereAndNewWordsWin() {
        val (chat, room) = fill(here)
        both()
        val other = ChatLibrary(place(there)).list().chats.first { it.id != chat }.id
        // Deleted here and used there in the meantime.
        ChatLibrary(place(here)).remove(other); ChatLibrary(place(there)).let { it.keep(other, "", 1_800_000_005_000, 0, false, it.load(other), say(it.load(other), "Dessert?", "Fruit")) }
        ChatFiles(place(there)).removeAll(chat); ChatLibrary(place(there)).remove(chat)
        both(); same()
        assertEquals("what was new is not lost", listOf("Dessert?"), asked(here, other).takeLast(1))
        assertTrue(ChatLibrary(place(here)).list().chats.none { it.id == chat }); assertTrue("its picture went too", place(here).noBackupFilesDir.resolve(ChatFiles.ALIAS).list().orEmpty().none { it.startsWith(chat) })
        // A project goes, and what was in it stays without it.
        ChatLibrary(place(here)).move(other, room); both(); same()
        val far = WorkspaceStore(place(there)).use { it.projects().single().id }
        ChatLibrary(place(there)).move(other, 0); ProjectFiles(place(there)).removeAll(far); TaskStore(place(there)).use { it.leave(far) }; WorkspaceStore(place(there)).use { it.remove(far) }
        both(); same()
        assertTrue(WorkspaceStore(place(here)).use { it.projects() }.isEmpty()); assertEquals(0L, ChatLibrary(place(here)).list().chats.single().project); assertEquals(0L, TaskStore(place(here)).use { it.list().single().project })
        // Both changed the same document. One text cannot be two, so both are kept.
        val paper = DocStore(place(here)).list().documents.single()
        DocStore(place(here)).put(DocStore.Saved(paper.id, paper.title, "Mine", 5)); DocStore(place(there)).put(DocStore.Saved(paper.id, paper.title, "Theirs", 6))
        both(); keep(there); same(); assertEquals(setOf("Mine", "Theirs"), DocStore(place(here)).list().documents.map { it.body }.toSet())
    }

    @Test fun withoutAConnectionOrASignInNothingIsLost() {
        fill(here)
        server.says = 503
        assertEquals(AccountSync.Result.LATER, Keeping.run(place(here)))
        until("it says how much waits") { Keeping.of(place(here)).let { it.trouble == AccountSync.Result.LATER && it.waits >= 8 } }
        assertTrue(server.rows.isEmpty())
        server.says = 507; assertEquals(AccountSync.Result.FULL, Keeping.run(place(here)))
        server.says = 403; assertEquals(AccountSync.Result.NOT_ALLOWED, Keeping.run(place(here)))
        server.says = 0; keep(here)
        until("everything is saved") { Keeping.of(place(here)).let { it.trouble == null && it.waits == 0 && it.savedAt > 0 } }
        // Signed out elsewhere: the server does not take the pass, and Identity gives no new one.
        val before = all(here)
        val real = SigningIn.net
        SigningIn.net = object : SignIn.Net { override fun ask(address: String, form: Map<String, String>?): SignIn.Reply = if (form == null) SignIn.Reply(200, """{"issuer":"$identity","authorization_endpoint":"$identity/auth","token_endpoint":"$identity/token","revocation_endpoint":"$identity/revoke","code_challenge_methods_supported":["S256"]}""") else SignIn.Reply(400, """{"error":"invalid_grant"}""") }
        try {
            server.pass = "another-access"
            assertEquals(AccountSync.Result.SIGN_IN, Keeping.run(place(here)))
            assertTrue(Sessions.locked(place(here))); assertEquals(before, all(here))
        } finally { SigningIn.net = real }
    }

    @Test fun whenEverythingIsGoneItAsks() {
        repeat(4) { ChatLibrary(place(here)).save(ChatLibrary.newId(), "Chat $it", 5, say(OpenRouterHistory.empty(), "Question $it", "Answer")) }
        both()
        ChatLibrary(place(here)).let { all -> all.list().chats.forEach { all.remove(it.id) } }
        assertEquals(AccountSync.Result.ASK_FIRST, Keeping.run(place(here)))
        keep(there); assertEquals(4, ChatLibrary(place(there)).list().chats.size)
        tools.runOnMainSync { Keeping.getBack(place(here)) }
        until("it is back") { ChatLibrary(place(here)).list().chats.size == 4 }
    }

    /** The same with the real server program. It runs only when that is there, and the script asks the server afterwards what it holds. */
    @Test fun theRealServerKeepsTheSame() {
        assumeTrue("The real server is not running", real != null)
        val (chat, _) = fill(here)
        keep(here); keep(there); same()
        assertArrayEquals(photo, ChatFiles(place(there)).get(chat, ChatLibrary(place(there)).load(chat).exchanges()[0].given.single()))
        SyncStore(place(there)).use { assertTrue(AccountSync(AccountPhone(place(there), it), AccountLine(place(there), address), it).differs().isEmpty()) }
        val one = ChatLibrary(place(here)); val two = ChatLibrary(place(there))
        one.keep(chat, "", 1_800_000_002_000, 0, false, one.load(chat), say(one.load(chat), "From one", "1"))
        two.keep(chat, "", 1_800_000_003_000, 0, false, two.load(chat), say(two.load(chat), "From two", "2"))
        two.list().chats.first { it.id != chat }.let { two.remove(it.id) }
        both(); keep(there); same()
        assertEquals(4, asked(here, chat).size); assertEquals(1, one.list().chats.size)
        assertEquals("the real server keeps memory", setOf("The bed is 2 m long", "Uses metric"), MemoryStore(place(there)).use { it.facts() }.map { it.words }.toSet())
        assertTrue("nothing went to the stand-in", server.rows.isEmpty())
    }

    /** The open chat, the account page and the move, as a person sees them. */
    @Test fun anOpenChatLosesNothingThatAnotherPhoneWrote() {
        val (chat, _) = fill(here)
        both()
        OwnAi.kept(place(here)).edit().putBoolean("welcomed", true).commit()
        tools.startActivitySync(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, here))
        val screen = Accounts.screens[here]!!
        until("the chats") { screen.chats.size == 2 && !screen.locked }
        tools.runOnMainSync { screen.openChat(screen.chats.single { it.id == chat }, ConnectedChatActivity.Page.HOME) }
        until("the chat is open") { screen.showing(chat) }
        // Another phone writes. It arrives here without this screen hearing of it, and then the screen saves an answer of its own.
        ChatLibrary(place(there)).let { it.keep(chat, "", 1_800_000_006_000, 0, false, it.load(chat), say(it.load(chat), "From two", "2")) }
        keep(there)
        val mine = say(ChatLibrary(place(here)).load(chat), "From one", "1")
        tools.runOnMainSync { Accounts.screens.remove(here) }
        keep(here); tools.waitForIdleSync(); Thread.sleep(500)
        assertEquals(3, asked(here, chat).size)
        tools.runOnMainSync { Accounts.screens[here] = screen; assertEquals(1, screen.takesAnswer(chat, 2, mine)) }
        until("both are there") { asked(here, chat) == listOf("What is this", "And now", "From two", "From one") }
        until("it is not busy") { !Keeping.of(place(here)).works }
        keep(here); keep(there); same()
        // This time the screen hears of it.
        ChatLibrary(place(there)).let { it.keep(chat, "", 1_800_000_007_000, 0, false, it.load(chat), say(it.load(chat), "Once more", "3")) }
        keep(there); keep(here)
        picture("light-chat")
        tools.runOnMainSync { screen.go(ConnectedChatActivity.Page.ACCOUNT) }
        picture("light-account"); shell("cmd uimode night yes"); Thread.sleep(1_200); picture("dark-account"); shell("cmd uimode night no"); Thread.sleep(1_000)
        server.says = 503; ChatLibrary(place(here)).let { it.keep(chat, "", 1_800_000_008_000, 0, false, it.load(chat), say(it.load(chat), "Waits", "4")) }; Keeping.run(place(here))
        tools.runOnMainSync { screen.go(ConnectedChatActivity.Page.HOME) }
        picture("light-home-waits"); tools.runOnMainSync { screen.openAccounts() }; picture("light-accounts"); tools.runOnMainSync { screen.accountsOpen = false }
        server.says = 0
        tools.runOnMainSync { screen.accountStep = AccountStep.MOVE; Keeping.move(place(here)) }
        until("it was compared") { Keeping.of(place(here)).differs == 0 }
        picture("light-moved")
    }
}
