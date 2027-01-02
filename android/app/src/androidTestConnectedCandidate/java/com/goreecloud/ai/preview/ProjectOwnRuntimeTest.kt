package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** The page of a project and what belongs to it: memory, cache, prompts. With the app's own storage. Refuses any other target. */
class ProjectOwnRuntimeTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private lateinit var screen: ConnectedChatActivity
    private var rooms = emptyList<Long>()

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(900); shell("mkdir -p /data/local/tmp/services"); shell("screencap -p /data/local/tmp/services/$name.png") }
    private fun on(task: () -> Unit) = tools.runOnMainSync(task)
    private fun holds(node: android.view.accessibility.AccessibilityNodeInfo?, words: String): Boolean = node != null && (node.text?.contains(words) == true || (0 until node.childCount).any { holds(node.getChild(it), words) })
    private fun seen(words: String) { repeat(300) { if (holds(tools.uiAutomation.rootInActiveWindow, words)) return; Thread.sleep(100) }; fail("Not on the page: $words") }
    // Project pages scroll. A title can enter the viewport before its subtitle.
    private fun scrollForward(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false
        if (node.isScrollable && node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return true
        return (0 until node.childCount).any { scrollForward(node.getChild(it)) }
    }
    private fun pageSeen(words: String) {
        repeat(5) {
            repeat(20) {
                if (holds(tools.uiAutomation.rootInActiveWindow, words)) return
                Thread.sleep(100)
            }
            if (!scrollForward(tools.uiAutomation.rootInActiveWindow)) {
                seen(words)
                return
            }
            Thread.sleep(600)
        }
        seen(words)
    }
    private fun back(node: AccessibilityNodeInfo?): Boolean = node != null && (node.contentDescription?.toString() == "Back" && node.isVisibleToUser || (0 until node.childCount).any { back(node.getChild(it)) })
    private fun stored() = MemoryStore(app).use { it.facts() to it.rules() }

    @Before fun open() {
        shell("settings put global hide_error_dialogs 1")
        rooms = WorkspaceStore(app).use { all -> listOf("Home lab", "Garden").map { name -> all.create(name).also { all.update(it, 0, name, "Servers, backups and the network at home", "Explain it simply, name the way back", "", "folder", "#1F7A55", "system") } } }
        app.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).remove("chat_reach").commit()
        Accounts.change(app) { it.open(AccountSpace.FIRST) }
        app.startActivity(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
        until("the app") { Accounts.screens[AccountSpace.FIRST]?.let { one -> one.projects.orEmpty().count { it.id in rooms } == 2 && one.memory.ready } == true }
        screen = Accounts.screens[AccountSpace.FIRST]!!
    }
    @After fun close() {
        on { screen.finish() }; until("the screen closes") { Accounts.screens.isEmpty() }
        MemoryStore(app).use { all -> rooms.forEach { all.leave(it) }; all.clear(ProjectMemory.SHARED) }
        WorkspaceStore(app).use { all -> rooms.forEach { all.remove(it) } }
        shell("cmd uimode night no")
    }

    @Test fun aLostProjectComesBackWithWhatItRemembersAndItsTasks() {
        val uid = ChatLibrary.newId(); val task = ChatLibrary.newId(); val pass = "synthetic passphrase".toCharArray()
        val rules = ProjectMemory.Rules(false, true, "LONG", 60, false)
        val file = java.io.ByteArrayOutputStream().also { out -> ChatBackup.write(out, pass, listOf(
            ChatBackup.room(ChatBackup.Room(uid, "Synthetic loft", "", "", "", "folder", "#0B5C7A", "system", emptyList())), ChatBackup.rules(uid, rules),
            ChatBackup.fact(ProjectMemory.Fact(ChatLibrary.newId(), 77, "The loft is 3 m high", 5), uid), ChatBackup.fact(ProjectMemory.Fact(ChatLibrary.newId(), ProjectMemory.SHARED, "Uses metric", 6), ""),
            ChatBackup.task(task, AccountThings.Job("Loft ideas", "One idea", Schedule(Schedule.Repeat.DAILY, 0, 0, null, java.time.LocalTime.of(8, 0)), uid, true, false, "")))) }.toByteArray()
        fun restore(): String { val back = screen.Restoring(null); WorkspaceStore(app).use { back.store = it; ChatBackup.read(java.io.ByteArrayInputStream(file), pass, back) }; assertFalse(back.needsLook()); return back.said(null) }
        var loft = 0L
        try {
            assertEquals("1 project, 1 scheduled task and 2 remembered things restored. Scheduled tasks are off until you turn them on.", restore())
            loft = WorkspaceStore(app).use { it.find(uid) }; assertTrue(loft != 0L && loft != 77L)
            val now = stored(); assertEquals(setOf("The loft is 3 m high" to loft, "Uses metric" to ProjectMemory.SHARED), now.first.map { it.words to it.project }.toSet()); assertEquals(rules, now.second[loft])
            val back = TaskStore(app).use { it.find(task) }!!; assertFalse(back.on); assertEquals(loft, back.project)
            // What was decided here since then stays, and nothing comes twice.
            MemoryStore(app).use { it.rules(loft, ProjectMemory.Rules.FIRST) }
            assertEquals("Nothing new to restore. 1 project, 1 scheduled task and 2 remembered things already here.", restore())
            assertEquals(ProjectMemory.Rules.FIRST, stored().second[loft]); assertEquals(2, stored().first.size)
        } finally {
            TaskStore(app).use { it.remove(task) }
            if (loft != 0L) { MemoryStore(app).use { it.leave(loft) }; WorkspaceStore(app).use { it.remove(loft) } }
        }
    }

    @Test fun aProjectRemembersForItselfAndForgetsWhenAsked() {
        val (lab, garden) = rooms
        on { screen.memory.learn(1, lab, "Fine.\n\n```remember\nBackups run at 3 AM\nThe Home Server is a laptop\n```", false) }
        until("two facts") { screen.memory.mine(lab).size == 2 && screen.memory.fresh?.first == 1L }
        assertEquals("another project does not know them", "", screen.memory.told(garden)); assertEquals("nor a chat without one", "", screen.memory.told(0))
        assertTrue(screen.memory.told(lab).contains("- Backups run at 3 AM"))
        // The file on the phone does not show the words.
        val raw = app.getDatabasePath(MemoryStore.DATABASE).readBytes().toString(Charsets.ISO_8859_1); assertFalse("Backups run" in raw)
        on { screen.memory.learn(2, lab, "```remember\nfrom a page\n```", true); screen.memory.learn(3, 0, "```remember\nno project\n```", false) }; Thread.sleep(800); assertEquals(2, stored().first.size)
        on { screen.memory.undo() }; until("taken back") { screen.memory.mine(lab).isEmpty() && screen.memory.fresh == null }; assertTrue(stored().first.isEmpty())

        on { screen.memory.change(lab, ProjectMemory.Rules.FIRST.here(false)) }; until("shared") { !screen.memory.rules(lab).here }
        on { screen.memory.learn(4, lab, "```remember\nAlex likes plain words\n```", false) }; until("one for all") { screen.memory.facts.size == 1 }
        assertTrue(screen.memory.told(0).contains("plain words")); assertEquals("a project that keeps to itself does not read them either", "", screen.memory.told(garden))
        on { screen.memory.change(lab, screen.memory.rules(lab).remember(false)) }; until("off") { !screen.memory.rules(lab).remember }
        assertEquals("", screen.memory.told(lab)); on { screen.memory.learn(5, lab, "```remember\nnot this\n```", false) }; Thread.sleep(800); assertEquals(1, stored().first.size)
        on { screen.memory.change(lab, ProjectMemory.Rules.FIRST.reach("LONG")) }; until("long") { screen.memory.rules(lab).reach == "LONG" }
        assertEquals("LONG", stored().second[lab]!!.reach); assertNull("nothing is written for the other", stored().second[garden])
    }

    @Test fun thePagesAreAsDrawnAndEverythingLeadsSomewhere() {
        val lab = rooms[0]
        MemoryStore(app).use { all -> all.add(List(14) { ProjectMemory.Fact(ChatLibrary.newId(), lab, "Fact number ${it + 1}", 1_000L + it) }) }
        on { screen.memory.load(); screen.refreshPrompts() }; until("facts") { screen.memory.mine(lab).size == 14 && screen.prompts.size >= 2 }
        on {
            val wanted = screen.prompts.take(2)
            wanted.forEach { screen.choosePrompt(lab, it, true) }
            assertEquals("Exactly the chosen prompt IDs belong to this project", wanted.map { it.uid }.toSet(), screen.promptsOf(lab).map { it.uid }.toSet())
            screen.openProject(lab)
        }
        seen("Instructions"); picture("own-project")
        for (line in listOf("Explain it simply", "Files", "Tools", "Prompts", "2 prompts, one tap away", "Memory and cache", "Remembers 14 things, only here", "New chat in Home lab")) pageSeen(line)
        on { screen.openPage(ConnectedChatActivity.Page.PROJECT_MEMORY) }; seen("Remember things from here"); picture("own-memory")
        for (line in listOf("Keep them in this project", "14 things", "How far back it reads", "Up to 65,000 tokens. Longer costs more.", "Reuse what was just read")) pageSeen(line)
        repeat(4) { scrollForward(tools.uiAutomation.rootInActiveWindow); Thread.sleep(400) }
        assertTrue("Back stays on a scrolled page", back(tools.uiAutomation.rootInActiveWindow)); picture("own-memory-scrolled")
        on { screen.openPage(ConnectedChatActivity.Page.PROJECT_FACTS) }; pageSeen("Fact number 14"); picture("own-facts")
        on { screen.openPage(ConnectedChatActivity.Page.PROJECT_PROMPTS) }; seen(screen.prompts.first().title); picture("own-prompts")
        on { screen.openProject(lab, ConnectedChatActivity.Tab.INSTRUCTIONS) }; pageSeen("Every chat in this project follows these."); picture("own-instructions")
        on { screen.openProject(lab, ConnectedChatActivity.Tab.FILES) }; pageSeen("Add files"); picture("own-files")
        // As with a connection: without one a new chat says that instead, see StillRuntimeTest.
        on { Signal.pretend = true; screen.newChatIn(lab) }; seen("What are you working on?"); on { Signal.pretend = null }; seen(screen.prompts.first().title); assertEquals(lab, screen.chatProject); Thread.sleep(2_500); picture("own-new-chat")
        on { screen.openPage(ConnectedChatActivity.Page.PROMPTS) }; seen("Where to use one"); pageSeen("As a scheduled task"); picture("own-prompt-library")
        shell("cmd uimode night yes"); Thread.sleep(1_500); screen = Accounts.screens[AccountSpace.FIRST]!!
        on { screen.openProject(lab) }; pageSeen("Memory and cache"); picture("own-project-dark"); on { screen.openPage(ConnectedChatActivity.Page.PROJECT_MEMORY) }; pageSeen("Cache"); picture("own-memory-dark")
    }
}
