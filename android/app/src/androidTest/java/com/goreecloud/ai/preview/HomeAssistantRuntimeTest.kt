package com.goreecloud.ai.preview

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** Drives the original Home UI. The only supplied provider is a disposable synthetic fixture. */
class HomeAssistantRuntimeTest {
    @Test fun opensADraftWithoutSendingAndKeepsItAfterClosing() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val pkg = inst.targetContext.packageName
        val draft = "Synthetic Home prompt"
        val listener = AtomicReference<LocalTurnSession.Listener>()
        val starts = AtomicInteger()
        val stopped = CountDownLatch(1)
        val context = inst.targetContext
        val title = "Synthetic selected save destination"
        val store = PersonalConversationStore(context)
        val other = store.create("Synthetic unselected destination")
        val selected = store.create(title)
        var current = store.read(selected)
        store.appendCompleted(selected, current.revision, "Prior prompt must stay local", "Prior synthetic reply")
        current = store.read(selected)
        val openedRevision = current.revision
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity

        fun nodes(): List<AccessibilityNodeInfo> {
            val root = inst.uiAutomation.rootInActiveWindow ?: return emptyList()
            if (root.packageName?.toString() != pkg) return emptyList()
            val result = mutableListOf<AccessibilityNodeInfo>()
            val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
            var visits = 0
            while (queue.isNotEmpty() && visits++ < 384) {
                val node = queue.removeFirst()
                if (node.packageName?.toString() == pkg && node.isVisibleToUser) result.add(node)
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
            }
            check(queue.isEmpty()) { "Accessibility nodes exceeded fixture limit" }
            return result
        }
        fun await(label: String, predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
            val limit = SystemClock.uptimeMillis() + 12_000
            while (SystemClock.uptimeMillis() < limit) {
                nodes().firstOrNull(predicate)?.let { return it }
                SystemClock.sleep(100)
            }
            throw AssertionError("Missing synthetic Home assistant control: $label")
        }
        fun tagged(node: AccessibilityNodeInfo, tag: String) =
            node.viewIdResourceName?.substringAfterLast('/') == tag
        fun byTag(tag: String, predicate: (AccessibilityNodeInfo) -> Boolean = { true }) =
            await(tag) { tagged(it, tag) && predicate(it) }
        fun click(node: AccessibilityNodeInfo) {
            var current: AccessibilityNodeInfo? = node
            while (current != null && !current.isClickable) current = current.parent
            assertNotNull("Expected a clickable control", current)
            assertTrue(current!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        try {
            byTag("home-draft-editor") { it.isEditable }
            assertFalse(nodes().any { tagged(it, "home-open-local-assistant") })
            val newPrompt = "New synthetic prompt only"
            val newReply = "New synthetic reply to save"
            for (attempt in 0 until 3) {
                if (nodes().any { tagged(it, "open-personal-conversations") }) break
                val list = byTag("conversation-home")
                if (!list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
                SystemClock.sleep(300)
            }
            click(byTag("open-personal-conversations"))
            click(await("selected conversation") { it.text?.toString() == title })
            byTag("conversation-title") { it.text?.toString() == title }
            assertFalse(nodes().any { tagged(it, "conversation-open-local-assistant") })
            inst.runOnMainSync {
                activity.bindHomeAssistant {
                    object : LocalTurnSession.ProviderCall {
                        override fun start(prompt: String, target: LocalTurnSession.Listener) {
                            check(prompt == newPrompt)
                            target.onText(newReply)
                            target.onComplete()
                        }
                        override fun requestStop() = Unit
                    }
                }
            }
            click(byTag("conversation-open-local-assistant") { it.isEnabled })
            byTag("assistant-save-destination") { it.text?.toString() == "Save destination: $title" }
            val saveInput = byTag("local-assistant-prompt") { it.isEditable }
            assertTrue(saveInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newPrompt)
            }))
            click(byTag("local-assistant-send") { it.isEnabled })
            await("completed reply") { it.text?.toString() == "Reply complete" }
            assertEquals(openedRevision, store.read(selected).revision)
            click(byTag("review-assistant-save") { it.isEnabled })
            await("save review") { it.text?.toString() == "Review local save" }
            click(byTag("cancel-completed-turn-save") { it.isEnabled })
            assertEquals(openedRevision, store.read(selected).revision)
            click(byTag("review-assistant-save") { it.isEnabled })
            click(byTag("confirm-completed-turn-save") { it.isEnabled })
            await("save confirmation") { it.text?.toString() == "Exchange saved to selected conversation." }
            assertEquals(1, store.turns(selected, store.read(selected).revision).count { it.prompt == newPrompt && it.reply == newReply })
            assertTrue(store.turns(other, store.read(other).revision).isEmpty())
            // Provider loss must leave the saved conversation visible with its latest confirmed exchange.
            inst.runOnMainSync { activity.bindHomeAssistant(null) }
            byTag("conversation-title") { it.text?.toString() == title }
            assertFalse(nodes().any { tagged(it, "conversation-open-local-assistant") })
            for (attempt in 0 until 4) {
                if (nodes().any { it.text?.toString() == newReply }) break
                if (!byTag("personal-conversations").performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
                SystemClock.sleep(300)
            }
            await("newly saved history") { it.text?.toString() == newReply }
            for (attempt in 0 until 4) {
                if (nodes().any { it.text?.toString() == "All conversations" }) break
                if (!byTag("personal-conversations").performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) break
                SystemClock.sleep(300)
            }
            click(await("All conversations") { it.text?.toString() == "All conversations" })
            click(await("Home") { it.text?.toString() == "Home" })
            byTag("home-draft-editor") { it.isEditable }
            inst.runOnMainSync {
                activity.bindHomeAssistant {
                    object : LocalTurnSession.ProviderCall {
                        override fun start(prompt: String, target: LocalTurnSession.Listener) {
                            check(prompt == draft)
                            starts.incrementAndGet()
                            listener.set(target)
                        }
                        override fun requestStop() { stopped.countDown() }
                    }
                }
            }
            // A blank Home draft can open a new local session, but cannot send.
            click(byTag("home-open-local-assistant") { it.isEnabled })
            val blank = byTag("local-assistant-prompt") { it.isEditable }
            byTag("local-assistant-send") { !it.isEnabled }
            assertEquals("Opening an empty session must not send", 0, starts.get())
            assertTrue(blank.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, draft)
            }))
            click(byTag("local-assistant-return-draft") { it.isEnabled })
            await("use prompt review") { it.text?.toString() == "Use prompt on Home?" }
            click(await("confirm use prompt") { it.text?.toString() == "Confirm" })
            byTag("home-draft-editor") { it.text?.toString() == draft }
            assertEquals("Returning the first draft must not send", 0, starts.get())
            click(byTag("home-open-local-assistant") { it.isEnabled })
            byTag("local-assistant-prompt") { it.text?.toString() == draft }
            assertEquals("Opening must not send the draft", 0, starts.get())
            click(byTag("local-assistant-send") { it.isEnabled })
            await("generating") { it.text?.toString() == "Generating a reply…" }
            assertEquals(1, starts.get())
            checkNotNull(listener.get()).onText("Synthetic partial")
            await("partial") { it.text?.toString() == "Synthetic partial" }
            click(byTag("assistant-return-home"))
            await("review") { it.text?.toString() == "Return to Home?" }
            click(await("confirm return") { it.text?.toString() == "Confirm" })
            assertTrue("Closing must request provider stop", stopped.await(12, TimeUnit.SECONDS))
            checkNotNull(listener.get()).onText("Rejected late text")
            byTag("home-draft-editor") { it.text?.toString() == draft }
            assertFalse(nodes().any { it.text?.toString() == "Rejected late text" })
            click(byTag("home-open-local-assistant") { it.isEnabled })
            val copy = byTag("local-assistant-prompt") { it.text?.toString() == draft }
            assertFalse(nodes().any { tagged(it, "local-assistant-return-draft") })
            val edited = "Edited unsent Home prompt"
            assertTrue(copy.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, edited)
            }))
            click(byTag("local-assistant-return-draft") { it.isEnabled })
            await("replacement review") { it.text?.toString() == "Replace Home draft?" }
            click(await("cancel replacement") { it.text?.toString() == "Cancel" })
            byTag("local-assistant-prompt") { it.text?.toString() == edited }
            click(byTag("local-assistant-return-draft") { it.isEnabled })
            await("replacement review") { it.text?.toString() == "Replace Home draft?" }
            click(await("confirm replacement") { it.text?.toString() == "Confirm" })
            byTag("home-draft-editor") { it.text?.toString() == edited }
            assertEquals("Returning an edit must not send it", 1, starts.get())
        } finally {
            inst.runOnMainSync { activity.finish() }
            try {
                store.remove(selected, store.read(selected).revision)
                store.remove(other, store.read(other).revision)
            } finally {
                store.close()
            }
        }
    }
}
