package com.goreecloud.ai.preview

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import com.goreecloud.ui.material3.GoreeAiProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** The choice about providers that collect data, tapped as a person does. Nothing is sent. Refuses any other target. */
class DataRuleRuntimeTest {
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app: Context = tools.targetContext.also { assertEquals("disposable-connected-chats", InstrumentationRegistry.getArguments().getString("gcConnectedFixture")); assertTrue(it.packageName.endsWith(".connected")) }
    private val library = ChatLibrary(app)
    private val id = ChatLibrary.newId()
    private lateinit var screen: ConnectedChatActivity
    /** What was connected before, from other tests or the walk. It is put back. */
    private var chosen: GoreeAiProvider? = null
    private var hadKey = false

    private fun until(what: String, seconds: Int = 30, yes: () -> Boolean) { repeat(seconds * 10) { var is1 = false; tools.runOnMainSync { is1 = yes() }; if (is1) return; Thread.sleep(100) }; fail("Not seen: $what") }
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { String(it.readBytes()) }
    private fun picture(name: String) { Thread.sleep(900); shell("mkdir -p /data/local/tmp/services"); shell("screencap -p /data/local/tmp/services/$name.png") }
    private fun on(task: () -> Unit) = tools.runOnMainSync(task)
    private fun find(node: AccessibilityNodeInfo?, yes: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? = node?.let { if (yes(it)) it else (0 until it.childCount).firstNotNullOfOrNull { i -> find(it.getChild(i), yes) } }
    private fun words(said: String): (AccessibilityNodeInfo) -> Boolean = { it.text?.contains(said) == true }
    private fun seen(said: String): AccessibilityNodeInfo { repeat(300) { find(tools.uiAutomation.rootInActiveWindow, words(said))?.let { return it }; Thread.sleep(100) }; throw AssertionError("Not on the page: $said") }
    private fun tap(said: String) { var node: AccessibilityNodeInfo? = seen(said); while (node != null && !node.isClickable) node = node.parent; assertTrue("$said cannot be tapped", node!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)); Thread.sleep(400) }
    private fun saved() = app.getSharedPreferences("gcai.connected.settings", Context.MODE_PRIVATE)

    @Before fun open() {
        shell("settings put global hide_error_dialogs 1")
        // Somebody who had the switch of an earlier version on starts at Never too, because it came without the warning.
        saved().edit().putBoolean("welcomed", true).putBoolean("free_keeps_data", true).remove(DataRule.KEPT).commit()
        // With a server of one's own chosen, no provider is asked and the line rightly stays away. This is about OpenRouter.
        runBlocking {
            val ai = OwnAi.open(app); chosen = ai.state.chosen; hadKey = GoreeAiProvider.OpenRouter in ai.state.saved
            if (!hadKey) assertTrue(ai.saveOpenRouter("sk-or-v1-" + "MadeUpForThisTestOnly00000"))
            assertTrue(ai.choose(GoreeAiProvider.OpenRouter)); assertEquals(GoreeAiProvider.OpenRouter, ai.state.chosen)
        }
        library.save(id, "Names for a sailboat", System.currentTimeMillis(), OpenRouterHistory.empty().appendNext(LocalTurnController.Snapshot(1, LocalTurnController.Phase.COMPLETE, "Give me five names for a small sailboat.", "Five that are easy to call over the water:\n\n1. Windward\n2. Little Heron\n3. Second Tide\n4. Marigold\n5. Slow Friday", null), OpenRouterRun("vendor/model", 20, 40, 0.0001, 1_900, true)))
        Accounts.change(app) { it.open(AccountSpace.FIRST) }
        app.startActivity(Intent(app, ConnectedChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Accounts.ACCOUNT, AccountSpace.FIRST))
        until("the app") { Accounts.screens[AccountSpace.FIRST]?.let { one -> one.hasAi() && one.chats.any { it.id == id } } == true }
        screen = Accounts.screens[AccountSpace.FIRST]!!
    }
    @After fun close() {
        runBlocking { val ai = OwnAi.open(app); if (!hadKey) ai.remove(GoreeAiProvider.OpenRouter); ai.choose(chosen) }
        on { screen.finish() }; until("the screen closes") { Accounts.screens.isEmpty() }
        saved().edit().remove(DataRule.KEPT).remove("free_keeps_data").commit(); library.remove(id); shell("cmd uimode night no")
    }

    @Test fun nothingIsTurnedOnWithoutTheWarningAndTheCheckMark() {
        assertEquals(DataRule.NEVER, screen.dataRule); on { assertFalse(screen.mayBeKept()) }
        on { screen.openData() }; seen("Private chats never go to them"); picture("data-pick")
        tap("With every model"); seen("They may keep what you send"); seen("Nobody can take it back"); picture("data-warn")
        assertEquals("a tap alone changes nothing", DataRule.NEVER, screen.dataRule)
        find(tools.uiAutomation.rootInActiveWindow, words("Turn it on")).let { var node = it; while (node != null && !node.isClickable) node = node.parent; assertTrue("the button waits for the check mark", node == null || !node.isEnabled) }
        tap("Keep it off"); seen("Only with free models"); assertEquals(DataRule.NEVER, screen.dataRule); assertNull(saved().getString(DataRule.KEPT, null))

        tap("With every model"); tap("I understand. I will send nothing that has to stay private"); picture("data-warn-ticked"); tap("Turn it on")
        until("it is on") { screen.dataRule == DataRule.ALL && screen.dataWanted == null }; assertEquals("ALL", saved().getString(DataRule.KEPT, null)); on { assertTrue(screen.mayBeKept()) }; assertFalse(saved().contains("free_keeps_data"))
        on { screen.openChat(screen.chats.single { it.id == id }, ConnectedChatActivity.Page.HOME) }; seen("The provider may keep what you send"); seen("May keep data, 1.9 s"); picture("data-chat")
        // From more to less there is no question, and the line is gone at once.
        tap("Change"); tap("Only with free models"); until("less at once") { screen.dataRule == DataRule.FREE }; tap("Never"); until("off at once") { screen.dataRule == DataRule.NEVER }
        on { screen.openChat(screen.chats.single { it.id == id }, ConnectedChatActivity.Page.HOME); assertFalse(screen.mayBeKept()) }; seen("May keep data, 1.9 s"); assertNull(find(tools.uiAutomation.rootInActiveWindow, words("The provider may keep")))
        shell("cmd uimode night yes"); Thread.sleep(1_500); screen = Accounts.screens[AccountSpace.FIRST]!!; on { screen.openData(); screen.chooseData(DataRule.FREE) }; seen("They can train on it"); picture("data-warn-dark")
    }
}
