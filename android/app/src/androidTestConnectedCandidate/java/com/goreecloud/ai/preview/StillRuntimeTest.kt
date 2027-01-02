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

/** What the app shows while something is on its way, and while nothing can be answered. The test phone has no network. Refuses any other target. */
class StillRuntimeTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private lateinit var screen: ConnectedChatActivity

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(900); shell("mkdir -p /data/local/tmp/services"); shell("screencap -p /data/local/tmp/services/$name.png") }
    private fun on(task: () -> Unit) = tools.runOnMainSync(task)
    private fun find(node: AccessibilityNodeInfo?, words: String): AccessibilityNodeInfo? = node?.let { if (it.text?.contains(words) == true || it.contentDescription?.contains(words) == true) it else (0 until it.childCount).firstNotNullOfOrNull { i -> find(it.getChild(i), words) } }
    private fun now(words: String) = find(tools.uiAutomation.rootInActiveWindow, words)
    private fun seen(words: String): AccessibilityNodeInfo { repeat(200) { now(words)?.let { return it }; Thread.sleep(100) }; throw AssertionError("Not on the page: $words") }
    private fun gone(words: String) { repeat(100) { if (now(words) == null) return; Thread.sleep(100) }; fail("Still on the page: $words") }
    private fun button(words: String): AccessibilityNodeInfo { var at: AccessibilityNodeInfo? = seen(words); while (at != null && !at.isClickable && at.className != "android.widget.Button") at = at.parent; return at ?: seen(words) }

    @Before fun open() {
        shell("settings put global hide_error_dialogs 1")
        app.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE).edit().putBoolean("welcomed", true).commit()
        Accounts.change(app) { it.open(AccountSpace.FIRST) }
        app.startActivity(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
        until("the app") { Accounts.screens[AccountSpace.FIRST]?.let { it.ai?.state != null && it.foreground } == true }; screen = Accounts.screens[AccountSpace.FIRST]!!
    }
    @After fun close() {
        on { Signal.pretend = null; Signal.look(app); if (::screen.isInitialized) screen.finish() }; until("the screen closes") { Accounts.screens.isEmpty() }
        shell("cmd uimode night no"); shell("settings put system font_scale 1.0")
    }
    private fun again() { Thread.sleep(1_500); screen = Accounts.screens[AccountSpace.FIRST]!! }

    @Test fun withoutAConnectionNothingIsLostAndNothingIsSent() {
        val own = screen.own()
        on { Signal.pretend = false; if (own) screen.serverThere = false; screen.newChat(); screen.openPage(ConnectedChatActivity.Page.CHAT) }
        seen("You are not connected"); seen("Read your chats"); seen("What you write stays here"); picture("no-net")
        on { screen.prompt = "How much grout do I need?" }
        seen("Not connected. Your words stay here until you can send them"); assertFalse("it cannot be sent now", button("Send when connected").isEnabled); picture("no-net-words")
        shell("cmd uimode night yes"); again(); on { if (own) screen.serverThere = false }; seen("You are not connected"); picture("no-net-dark"); shell("cmd uimode night no"); again()
        shell("settings put system font_scale 2.0"); again(); on { if (own) screen.serverThere = false }; seen("You are not connected"); picture("no-net-large"); shell("settings put system font_scale 1.0"); again()
        // Back by itself, with every word, and still nothing was sent.
        on { Signal.pretend = true; if (own) screen.serverThere = true }
        gone("You are not connected"); gone("Your words stay here"); seen("How much grout do I need?")
        on { assertEquals("How much grout do I need?", screen.prompt); assertEquals(LocalTurnController.Phase.IDLE, screen.shown.phase); assertTrue(screen.history.exchanges().isEmpty()); screen.prompt = "" }
    }

    @Test fun aLostAnswerSaysWhatWasDoneAndRepeatsNothing() {
        if (screen.own()) return // The person's own server has words of its own for this.
        on { Signal.pretend = false; screen.newChat(); screen.openPage(ConnectedChatActivity.Page.CHAT); screen.ownNow = false
            screen.shown = LocalTurnController.Snapshot(77, LocalTurnController.Phase.FAILED, "When do the tiles arrive?", "", LocalTurnController.Failure.TRANSPORT) }
        seen("The connection was lost"); seen("nothing is repeated without you"); assertFalse("not while there is no connection", button("Ask again").isEnabled); picture("lost")
        on { Signal.pretend = true }; until("it can be asked again") { true }; repeat(50) { if (button("Ask again").isEnabled) return@repeat; Thread.sleep(100) }; assertTrue(button("Ask again").isEnabled)
        assertTrue(button("Edit").performAction(AccessibilityNodeInfo.ACTION_CLICK)); until("the words are back in the box") { screen.prompt == "When do the tiles arrive?" }
        on { screen.prompt = ""; screen.shown = LocalTurnController.Snapshot(77, LocalTurnController.Phase.FAILED, "When do the tiles arrive?", "They come on", LocalTurnController.Failure.TRANSPORT) }
        seen("The answer is not complete"); seen("They come on"); picture("lost-half")
        on { screen.newChat() }
    }

    @Test fun theOutlineOfAChatAppearsOnlyWhenOpeningTakesLong() {
        val chat = ChatLibrary.newId()
        ChatLibrary(app).save(chat, "Made-up long chat", System.currentTimeMillis(), OpenRouterHistory.empty().append(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Is it here?", "It is here.", null)))
        try {
            on { screen.refreshChats() }; until("the chat") { screen.chats.any { it.id == chat } }; val one = screen.chats.single { it.id == chat }
            on { screen.opening = one }; seen("Opening Made-up long chat"); seen("GoreeCloud AI"); picture("loading-chat")
            shell("cmd uimode night yes"); again(); on { screen.opening = one }; seen("Opening Made-up long chat"); picture("loading-chat-dark"); shell("cmd uimode night no"); again()
            on { screen.opening = null }; gone("Opening Made-up long chat")
            on { screen.openChat(one, ConnectedChatActivity.Page.HOME) }; until("it ends with the chat") { screen.opening == null && screen.chatId == chat }; seen("It is here.")
        } finally { ChatLibrary(app).remove(chat) }
    }

    @Test fun aServerThatDoesNotAnswerIsNotCalledAMissingConnection() {
        if (!screen.own()) { on { assertNull("OpenRouter is not asked whether it is there", screen.serverThere); Signal.pretend = true; assertNull(screen.gone()); Signal.pretend = false; assertEquals(Gone.NET, screen.gone()) }; return }
        on { Signal.pretend = true; screen.newChat(); screen.openPage(ConnectedChatActivity.Page.CHAT) }
        seen("Your server does not answer"); seen("This phone is connected."); seen("Look at the server"); picture("no-server")
        on { assertEquals(Gone.SERVER, screen.gone()) }
    }
}
