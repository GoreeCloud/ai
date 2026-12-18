package com.goreecloud.ai.preview

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.platform.ComposeView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** Synthetic provider and in-memory destination are confined to the instrumentation APK. */
class LocalAssistantSaveRuntimeTest {
    @Test fun completedReplyRequiresExplicitReviewAndOneSave() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val listener = AtomicReference<LocalTurnSession.Listener>()
        val starts = AtomicInteger()
        val compositionReady = CountDownLatch(1)
        val stops = AtomicInteger()
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        val binding = AssistantSaveBinding(
            17,
            { reads.incrementAndGet(); PersonalConversationStore.Conversation(17, 3, "Synthetic save destination") },
            CompletedTurnSave.Destination { id, revision, prompt, reply ->
                check(id == 17L && revision == 3L)
                check(prompt == "Synthetic prompt" && reply == "Synthetic completed reply")
                writes.incrementAndGet()
            }
        )
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity

        val targetPackage = inst.targetContext.packageName
        fun visibleOwnNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            val result = mutableListOf<AccessibilityNodeInfo>()
            queue.addLast(root)
            var remaining = 256
            while (queue.isNotEmpty() && remaining-- > 0) {
                val node = queue.removeFirst()
                if (node.packageName?.toString() == targetPackage && node.isVisibleToUser) result.add(node)
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }
            check(queue.isEmpty()) { "Synthetic accessibility fixture exceeded its node bound" }
            return result
        }
        fun awaitNode(label: String, select: (List<AccessibilityNodeInfo>) -> AccessibilityNodeInfo?): AccessibilityNodeInfo {
            val limit = SystemClock.uptimeMillis() + 12_000L
            var foreground = "none"
            var exposed = "no own visible nodes"
            while (SystemClock.uptimeMillis() < limit) {
                val root = inst.uiAutomation.rootInActiveWindow
                foreground = root?.packageName?.toString() ?: "none"
                if (root != null && foreground == targetPackage) {
                    val nodes = visibleOwnNodes(root)
                    select(nodes)?.let { return it }
                    // Counts only; never dump the text of unrelated app nodes.
                    exposed = "visible=${nodes.size}, texts=${nodes.count { !it.text.isNullOrEmpty() }}," +
                        " editable=${nodes.count { it.isEditable }}, clickable=${nodes.count { it.isClickable }}"
                }
                SystemClock.sleep(100)
            }
            throw AssertionError("Missing synthetic control: $label (foreground: $foreground; $exposed)")
        }
        fun editablePrompt(nodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? = nodes.singleOrNull { node ->
            node.isEnabled && node.isEditable &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        }
        // Inspect virtual Compose descendants directly instead of framework text or ID searches.
        fun text(label: String) = awaitNode(label) { nodes ->
            nodes.singleOrNull { it.text?.toString() == label }
        }
        fun click(label: String) {
            var item: AccessibilityNodeInfo? = text(label)
            while (item != null && !item.isClickable) item = item.parent
            assertNotNull("No clickable control: $label", item)
            assertTrue(item!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }

        try {
            inst.runOnMainSync {
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                        MaterialTheme {
                            SideEffect { compositionReady.countDown() }
                            LocalAssistantTurnPane(binding) {
                                object : LocalTurnSession.ProviderCall {
                                    override fun start(prompt: String, target: LocalTurnSession.Listener) {
                                        check(prompt == "Synthetic prompt")
                                        starts.incrementAndGet()
                                        listener.set(target)
                                    }

                                    override fun requestStop() {
                                        stops.incrementAndGet()
                                    }
                                }
                            }
                        }
                    }
                })
            }
            assertTrue("Assistant composition never mounted", compositionReady.await(12, TimeUnit.SECONDS))
            text("Local assistant")
            val input = awaitNode("editable Prompt", ::editablePrompt)
            val edit = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Synthetic prompt")
            }
            assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, edit))
            awaitNode("entered synthetic prompt") { root ->
                editablePrompt(root)?.takeIf { it.text?.toString() == "Synthetic prompt" }
            }
            assertEquals(0, starts.get())
            click("Send to local assistant")
            text("Generating a reply…")
            assertEquals(1, starts.get())
            val callback = requireNotNull(listener.get())
            callback.onText("Synthetic partial reply")
            assertTrue(text("Synthetic partial reply").isVisibleToUser)
            assertEquals(0, reads.get())
            assertEquals(0, writes.get())
            callback.onText(" not saved")
            click("Stop reply")
            text("Reply stopped. Any text below is incomplete.")
            callback.onComplete()
            inst.waitForIdleSync()
            assertEquals(0, reads.get())
            assertEquals(0, writes.get())
            assertEquals(1, stops.get())
            val second = awaitNode("second prompt", ::editablePrompt)
            assertTrue(second.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, edit))
            awaitNode("second entered prompt") { root ->
                editablePrompt(root)?.takeIf { it.text?.toString() == "Synthetic prompt" }
            }
            click("Send to local assistant")
            text("Generating a reply…")
            val completed = requireNotNull(listener.get())
            completed.onText("Synthetic completed reply")
            completed.onComplete()
            text("Reply complete")
            assertEquals(2, starts.get())
            assertEquals(0, reads.get())
            assertEquals(0, writes.get())
            click("Review save to selected conversation")
            text("Synthetic save destination")
            text("Synthetic completed reply")
            assertEquals(1, reads.get())
            assertEquals(0, writes.get())
            click("Cancel")
            text("Review save to selected conversation")
            assertEquals(0, writes.get())
            click("Review save to selected conversation")
            text("Synthetic save destination")
            click("Save exchange")
            text("Exchange saved to selected conversation.")
            assertEquals(2, reads.get())
            assertEquals(1, writes.get())
            inst.waitForIdleSync()
            val active = inst.uiAutomation.rootInActiveWindow
            assertNotNull(active)
            assertFalse(visibleOwnNodes(active!!).any {
                it.text?.toString() == "Review save to selected conversation"
            })
            assertEquals(1, writes.get())
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
