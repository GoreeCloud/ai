package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Choosing several chats, the archive, and taking it back, with the app's own storage and pages. Refuses any other target. */
class ChatListTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val library = ChatLibrary(app)
    private val names = listOf("Names for the new switch", "Read this error for me", "What is left for December", "Birthday ideas for Mom")
    private val made = names.map { ChatLibrary.newId() }
    private lateinit var screen: ConnectedChatActivity

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(900); shell("mkdir -p /data/local/tmp/services"); shell("screencap -p /data/local/tmp/services/$name.png") }
    private fun on(task: () -> Unit) = tools.runOnMainSync(task)
    private fun talk(vararg words: String) = words.fold(OpenRouterHistory.empty()) { all, one -> all.appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Question about $one", "Answer about $one", null)) }
    private fun chat(id: String) = library.list().chats.single { it.id == id }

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
        val day = 86_400_000L
        val now = System.currentTimeMillis()
        made.forEachIndexed { i, id -> library.save(id, names[i], now - i * day, talk(names[i])) }
        build()
        until("the app") { Accounts.screens[AccountSpace.FIRST]?.let { one -> one.projects.orEmpty().count { it.id in rooms } == 2 && made.all { id -> one.chats.any { it.id == id } } } == true }
        screen = Accounts.screens[AccountSpace.FIRST]!!
    }
    @After fun close() {
        clear()
        val here = library.list().chats.mapTo(HashSet()) { it.id }
        made.filter { it in here }.forEach { library.remove(it) }
        shell("cmd uimode night no")
    }

    @Test fun anArchivedChatStaysWholeAndComesBackWithTheNextMessage() {
        library.pin(made[0], true)
        val before = library.load(made[0])
        assertTrue(library.archive(made[0], true).archived)
        assertFalse("an archived chat is not pinned", chat(made[0]).pinned)
        assertTrue(ChatLibrary.same(before, library.load(made[0])))
        assertFalse("nobody else is archived", chat(made[1]).archived)
        // Renaming and moving leave it where it is.
        assertTrue(library.rename(made[0], "Another name").archived)
        assertTrue(library.move(made[0], screen.projects!!.single { it.id == rooms[0] }.id).archived)
        val more = talk(names[0], "one more")
        library.keep(made[0], "Another name", System.currentTimeMillis(), 0, false, before, more)
        assertFalse(chat(made[0]).archived)
        assertEquals(2, library.load(made[0]).exchanges().size)
        assertTrue(library.archive(made[0], true).archived)
        assertFalse("pinning takes it out", library.pin(made[0], true).archived)
    }

    @Test fun severalChatsAreArchivedMovedAndDeletedTogetherAndCanComeBack() {
        val room = screen.projects!!.single { it.id == rooms[0] }
        on { screen.pinChat(screen.chats.single { it.id == made[1] }) }
        until("it is pinned") { screen.chats.single { it.id == made[1] }.pinned }
        on { screen.openPage(ConnectedChatActivity.Page.RECENT) }
        on { screen.picking = setOf(made[0], made[1], made[2]) }; picture("picks")
        on { screen.archiveChats(screen.picked(), true) }
        until("three are away") { screen.undo?.said == "3 chats are in the archive" && screen.picking == null && screen.chats.count { it.archived } == 3 }
        picture("archived")
        assertEquals(3, library.list().chats.count { it.archived })
        on { screen.undo!!.back!!.invoke() }
        until("all are back, with the pin") { screen.chats.none { it.archived } && screen.chats.single { it.id == made[1] }.pinned }
        assertTrue(chat(made[1]).pinned)

        on { screen.picking = setOf(made[0], made[2]); screen.movePicked(room.id) }
        until("they moved") { screen.undo != null && made.count { id -> screen.chats.single { it.id == id }.project == room.id } == 2 }
        on { screen.undo!!.back!!.invoke() }
        until("and moved back") { screen.undo == null && made.all { id -> screen.chats.single { it.id == id }.project == 0L } }

        on { screen.archiveChats(screen.chats.filter { it.id == made[3] }, true) }
        until("one is away") { screen.chats.single { it.id == made[3] }.archived }
        on { screen.openPage(ConnectedChatActivity.Page.ARCHIVE) }; picture("archive")
        shell("cmd uimode night yes"); Thread.sleep(1_500)
        screen = Accounts.screens[AccountSpace.FIRST]!!
        on { screen.openPage(ConnectedChatActivity.Page.RECENT); screen.picking = setOf(made[0], made[2]) }; picture("picks-dark")
        on { screen.deletingPicked = true }; picture("delete-dark")
        on { screen.deletePicked() }
        until("two are gone") { screen.chats.none { it.id == made[0] || it.id == made[2] } && screen.undo?.back == null }
        val left = library.list().chats.mapTo(HashSet()) { it.id }
        assertFalse(made[0] in left || made[2] in left); assertTrue(made[1] in left && made[3] in left)
    }
}
