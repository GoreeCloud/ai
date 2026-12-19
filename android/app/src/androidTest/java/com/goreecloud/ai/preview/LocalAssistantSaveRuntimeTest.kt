package com.goreecloud.ai.preview

import android.content.Intent
import android.os.Bundle
import android.os.Looper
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

/** Disposable hosted fixture: synthetic provider, actual SQLite, no real user data. */
class LocalAssistantSaveRuntimeTest {
    @Test fun completedReplyRequiresExplicitReviewAndOneSave() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val listener = AtomicReference<LocalTurnSession.Listener>()
        val starts = AtomicInteger()
        val compositionReady = CountDownLatch(1)
        val stops = AtomicInteger()
        val reads = AtomicInteger()
        val writes = AtomicInteger()
        PersonalConversationStore(inst.targetContext).use { store ->
            // Only admit the exact synthetic state left by PersonalConversationRuntimeTest.
            // Never enumerate or mutate an existing personal library as a test destination.
            val seed = store.conversations().singleOrNull()
            check(seed != null && seed.title == "Synthetic B" && seed.revision == 1L) {
                "Requires the exact disposable conversation seed"
            }
            fun verifySeed(reader: PersonalConversationStore) {
                val current = reader.read(seed.id)
                check(current.title == "Synthetic B" && current.revision == 1L)
                val pair = reader.turns(seed.id, 1).singleOrNull()
                check(pair != null && pair.prompt == "First B" && pair.reply == "Reply B") {
                    "Disposable reference conversation changed"
                }
            }
            verifySeed(store)
            val destinationId = store.create("Synthetic save destination")
            check(destinationId != seed.id)
            fun verifyUnwritten() {
                assertEquals(0L, store.read(destinationId).revision)
                assertTrue(store.turns(destinationId, 0).isEmpty())
                verifySeed(store)
            }
            val binding = AssistantSaveBinding(
                destinationId,
                {
                    check(Looper.myLooper() != Looper.getMainLooper())
                    reads.incrementAndGet()
                    store.read(destinationId)
                },
                CompletedTurnSave.Destination { id, revision, prompt, reply ->
                    check(Looper.myLooper() != Looper.getMainLooper())
                    check(id == destinationId && revision == 0L)
                    check(prompt == "Synthetic prompt" && reply == "Synthetic completed reply")
                    writes.incrementAndGet()
                    store.appendCompleted(id, revision, prompt, reply)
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
                text("Reply updates stopped. Any text below is incomplete.")
                callback.onComplete()
                inst.waitForIdleSync()
                assertEquals(0, reads.get())
                assertEquals(0, writes.get())
                assertEquals(1, stops.get())
                verifyUnwritten()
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
                verifyUnwritten()
                click("Cancel")
                text("Review save to selected conversation")
                assertEquals(0, writes.get())
                verifyUnwritten()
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
                // Open a separate helper and verify the committed pair, not just a callback count.
                PersonalConversationStore(inst.targetContext).use { reopened ->
                    val saved = reopened.read(destinationId)
                    assertEquals(1L, saved.revision)
                    val pair = reopened.turns(destinationId, saved.revision).single()
                    assertEquals("Synthetic prompt", pair.prompt)
                    assertEquals("Synthetic completed reply", pair.reply)
                    verifySeed(reopened)
                    // Retire only the fixture's own newly created row using its exact revision.
                    reopened.remove(destinationId, saved.revision)
                    assertEquals(listOf(seed.id), reopened.conversations().map { it.id })
                    verifySeed(reopened)
                    // Only after the isolation assertions: stage the real recovery UI fixture.
                    val attempts = reopened.recoveryAttempts(seed.id)
                    check(attempts.size == 1 && attempts.single().saved == null) {
                        "Requires the exact disposable unknown save attempt"
                    }
                    val confirmed = reopened.appendRecoverable(seed.id, 1, "Confirmed fixture prompt", "Confirmed fixture reply")
                    val staged = reopened.recoveryAttempts(seed.id)
                    assertEquals(2, staged.size)
                    assertEquals(1, staged.count { it.saved == null })
                    assertEquals(confirmed.turnId, staged.single { it.saved != null }.saved!!.turnId)
                    assertEquals(2, reopened.turns(seed.id, 2).size)
                }
            } finally {
                inst.runOnMainSync { activity.finish() }
            }
        }
    }
}
