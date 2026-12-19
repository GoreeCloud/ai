package com.goreecloud.ai.preview

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.platform.ComposeView
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test

/** Only the instrumentation APK supplies a synthetic provider. */
class LocalAssistantTurnRuntimeTest {
    @Test fun explicitSendShowsPartialReplyAndStopRejectsLateText() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val listener = AtomicReference<LocalTurnSession.Listener>()
        val starts = AtomicInteger()
        val scopeKey = mutableStateOf<Any>(Any())
        val compositionReady = CountDownLatch(1)
        val stops = AtomicInteger()
        val failStop = AtomicBoolean(false)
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
                            LocalAssistantTurnPane(scopeKey.value, null) {
                                object : LocalTurnSession.ProviderCall {
                                    override fun start(prompt: String, target: LocalTurnSession.Listener) {
                                        check(prompt == "Synthetic prompt")
                                        starts.incrementAndGet()
                                        listener.set(target)
                                    }

                                    override fun requestStop() {
                                        stops.incrementAndGet()
                                        if (failStop.get()) error("Synthetic provider stop failed")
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
            val oversized = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    "x".repeat(LocalTurnController.MAX_PROMPT_CHARS + 1)
                )
            }
            assertTrue(awaitNode("prompt before rejected edit", ::editablePrompt)
                .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, oversized))
            text("That edit exceeded the prompt limit. Your previous draft is unchanged.")
            awaitNode("prompt retained after rejected paste") { nodes ->
                editablePrompt(nodes)?.takeIf { it.text?.toString() == "Synthetic prompt" }
            }
            fun sendButton(nodes: List<AccessibilityNodeInfo>) = nodes.singleOrNull {
                it.viewIdResourceName == "local-assistant-send" ||
                    it.viewIdResourceName == "$targetPackage:id/local-assistant-send"
            }
            val blockedSend = awaitNode("tagged Send action while limit notice is shown", ::sendButton)
            // Compose may describe an action on a disabled node; actually request the action and
            // verify that no provider is invoked. Test the button rather than its child label.
            if (blockedSend.isEnabled) {
                assertFalse("Blocked Send offered an actionable click",
                    blockedSend.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            } else {
                blockedSend.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            inst.waitForIdleSync()
            assertEquals(0, starts.get())
            text("That edit exceeded the prompt limit. Your previous draft is unchanged.")
            click("Dismiss prompt limit notice")
            awaitNode("tagged Send is available after dismissing prompt limit") { nodes ->
                sendButton(nodes)?.takeIf { button ->
                    button.isEnabled && button.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                }
            }
            assertEquals(0, starts.get())
            click("Send to local assistant")
            text("Generating a reply…")
            assertEquals(1, starts.get())
            val callback = requireNotNull(listener.get())
            callback.onText("Synthetic partial reply")
            assertTrue(text("Synthetic partial reply").isVisibleToUser)
            val nextDraft = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Next synthetic draft")
            }
            val empty = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
            }
            assertTrue(awaitNode("next-prompt editor while streaming", ::editablePrompt)
                .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, nextDraft))
            awaitNode("next draft stays unsent while streaming") { nodes ->
                editablePrompt(nodes)?.takeIf { field ->
                    field.text?.toString() == "Next synthetic draft" &&
                        nodes.none { it.viewIdResourceName?.endsWith("local-assistant-send") == true }
                }
            }
            assertEquals(1, starts.get())
            click("Stop reply")
            text("Reply updates stopped. Any text below is incomplete.")
            callback.onText("Synthetic late reply")
            callback.onComplete()
            inst.waitForIdleSync()
            assertTrue(text("Synthetic partial reply").isVisibleToUser)
            assertNotNull(text("Reply updates stopped. Any text below is incomplete."))
            val afterStop = requireNotNull(inst.uiAutomation.rootInActiveWindow)
            assertFalse(visibleOwnNodes(afterStop).any { it.text?.toString() == "Copy reply" })
            val partial = "Synthetic partial reply"
            val partialLabel = "Incomplete assistant reply"
            inst.runOnMainSync {
                val clipboard = requireNotNull(activity.getSystemService(ClipboardManager::class.java))
                assertFalse(clipboard.primaryClipDescription?.label?.toString() == partialLabel)
            }
            click("Copy incomplete reply")
            inst.runOnMainSync {
                val clipboard = requireNotNull(activity.getSystemService(ClipboardManager::class.java))
                val clip = requireNotNull(clipboard.primaryClip)
                assertEquals(partialLabel, clip.description.label.toString())
                assertEquals(1, clip.itemCount)
                assertEquals(partial, clip.getItemAt(0).text?.toString())
                assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
                clipboard.clearPrimaryClip()
            }
            assertEquals(1, stops.get())
            assertEquals(1, starts.get())
            val retained = awaitNode("next draft after stopping the reply") { nodes ->
                editablePrompt(nodes)?.takeIf { field ->
                    field.text?.toString() == "Next synthetic draft" &&
                        nodes.none { it.text?.toString() == "Use last prompt as draft" }
                }
            }
            assertEquals("Next synthetic draft", retained.text?.toString())
            click("Clear prompt draft")
            text("Clear this draft?")
            click("Keep draft")
            awaitNode("draft kept after canceling clear") { nodes ->
                editablePrompt(nodes)?.takeIf { it.text?.toString() == "Next synthetic draft" }
            }
            click("Clear prompt draft")
            text("Clear this draft?")
            click("Clear text")
            assertTrue(text("Synthetic partial reply").isVisibleToUser)
            assertEquals(1, starts.get())
            click("Use last prompt as draft")
            awaitNode("restored prompt without implicit send") { nodes ->
                editablePrompt(nodes)?.takeIf { inputNode ->
                    inputNode.text?.toString() == "Synthetic prompt" &&
                        nodes.none { it.text?.toString() == "Use last prompt as draft" }
                }
            }
            assertEquals(1, starts.get())
            assertTrue(text("Synthetic partial reply").isVisibleToUser)
            click("Clear reply from view")
            text("Reply cleared from this view.")
            callback.onText("Another stale fragment")
            callback.onComplete()
            awaitNode("cleared reply with draft preserved") { nodes ->
                editablePrompt(nodes)?.takeIf { inputNode ->
                    inputNode.text?.toString() == "Synthetic prompt" &&
                        nodes.none { node ->
                            val label = node.text?.toString()
                            label == "Synthetic partial reply" || label == "Another stale fragment" ||
                                label == "Clear reply from view" || label == "Use last prompt as draft"
                        }
                }
            }
            assertEquals(1, starts.get())
            assertEquals(1, stops.get())
            assertTrue(awaitNode("draft after reply dismissal", ::editablePrompt)
                .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, empty))
            click("Use last prompt as draft")
            awaitNode("restored prompt after clearing reply") { nodes ->
                editablePrompt(nodes)?.takeIf { field ->
                    field.text?.toString() == "Synthetic prompt" &&
                        nodes.none { it.text?.toString() == "Synthetic partial reply" }
                }
            }
            assertEquals(1, starts.get())
            click("Send to local assistant")
            text("Generating a reply…")
            assertEquals(2, starts.get())
            val next = requireNotNull(listener.get())
            assertNotSame(callback, next)
            val exactReply = "Fresh synthetic reply\nSecond line: café"
            next.onText(exactReply)
            next.onComplete()
            text("Reply complete")
            assertTrue(text(exactReply).isVisibleToUser)
            click("Copy reply")
            inst.waitForIdleSync()
            inst.runOnMainSync {
                val clipboard = requireNotNull(activity.getSystemService(ClipboardManager::class.java))
                val clip = requireNotNull(clipboard.primaryClip) { "Synthetic reply was not copied" }
                try {
                    assertEquals(1, clip.itemCount)
                    assertEquals(exactReply, clip.getItemAt(0).text?.toString())
                    assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
                } finally {
                    if (clip.itemCount == 1 && clip.getItemAt(0).text?.toString() == exactReply) {
                        clipboard.clearPrimaryClip()
                    }
                }
            }
            assertEquals(1, stops.get())

            click("Use last prompt as draft")
            awaitNode("third draft") { nodes ->
                editablePrompt(nodes)?.takeIf { it.text?.toString() == "Synthetic prompt" }
            }
            click("Send to local assistant")
            text("Generating a reply…")
            val outgoing = requireNotNull(listener.get())
            outgoing.onText("Partial reply before scope change")
            text("Partial reply before scope change")
            inst.runOnMainSync { scopeKey.value = Any() }
            awaitNode("empty new assistant scope") { nodes ->
                editablePrompt(nodes)?.takeIf { inputNode ->
                    inputNode.text?.toString() != "Synthetic prompt" &&
                        nodes.none {
                            it.text?.toString() in setOf("Partial reply before scope change", "Use last prompt as draft")
                        }
                }
            }
            inst.waitForIdleSync()
            assertEquals(2, stops.get())
            outgoing.onText("Stale reply from previous scope")
            outgoing.onComplete()
            text("Send to local assistant")
            val root = requireNotNull(inst.uiAutomation.rootInActiveWindow)
            assertFalse(visibleOwnNodes(root).any { it.text?.toString() == "Stale reply from previous scope" })
            assertEquals(3, starts.get())
            assertEquals(2, stops.get())

            failStop.set(true)
            val failurePrompt = awaitNode("prompt for stop failure", ::editablePrompt)
            assertTrue(failurePrompt.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, edit))
            awaitNode("draft for stop failure") { nodes ->
                editablePrompt(nodes)?.takeIf { it.text?.toString() == "Synthetic prompt" }
            }
            click("Send to local assistant")
            text("Generating a reply…")
            val failing = requireNotNull(listener.get())
            failing.onText("Partial reply when stop fails")
            text("Partial reply when stop fails")
            click("Stop reply")
            text("Reply updates stopped, but the local model may still be running. This reply is incomplete.")
            failing.onText("Late reply after failed stop")
            failing.onComplete()
            inst.waitForIdleSync()
            assertTrue(text("Partial reply when stop fails").isVisibleToUser)
            val afterFailure = requireNotNull(inst.uiAutomation.rootInActiveWindow)
            assertFalse(visibleOwnNodes(afterFailure).any {
                it.text?.toString()?.contains("Late reply after failed stop") == true ||
                    it.text?.toString() == "Review save to selected conversation"
            })
            click("Clear reply from view")
            text("The reply is hidden, but the local model may still be running.")
            text("Reply cleared from this view.")
            val afterHide = requireNotNull(inst.uiAutomation.rootInActiveWindow)
            assertFalse(visibleOwnNodes(afterHide).any {
                it.text?.toString() in setOf(
                    "Partial reply when stop fails", "Clear reply from view",
                    "Review save to selected conversation"
                )
            })
            assertEquals(4, starts.get())
            assertEquals(3, stops.get())

            fun sendRecoveredPrompt() {
                val send = awaitNode("Send enabled with recovered prompt") { nodes ->
                    val draftReady = editablePrompt(nodes)?.text?.toString() == "Synthetic prompt"
                    sendButton(nodes)?.takeIf { draftReady && it.isEnabled && it.isClickable }
                }
                assertTrue("Ready Send did not accept the synthetic tap",
                    send.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                text("Generating a reply…")
            }

            click("Use last prompt as draft")
            sendRecoveredPrompt()
            val failedBeforeReply = requireNotNull(listener.get())
            failedBeforeReply.onFailure()
            text("Couldn’t finish the local reply. Any text below is incomplete.")
            awaitNode("failed prompt returns as editable draft") { nodes ->
                editablePrompt(nodes)?.takeIf { it.text?.toString() == "Synthetic prompt" }
            }
            assertEquals(5, starts.get())

            sendRecoveredPrompt()
            val failedAfterDraft = requireNotNull(listener.get())
            assertTrue(awaitNode("editor while the next reply streams", ::editablePrompt)
                .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Keep my next draft")
                }))
            awaitNode("new draft ready before failure") { nodes ->
                editablePrompt(nodes)?.takeIf { it.text?.toString() == "Keep my next draft" }
            }
            failedAfterDraft.onFailure()
            text("Couldn’t finish the local reply. Any text below is incomplete.")
            awaitNode("failure does not replace next draft") { nodes ->
                editablePrompt(nodes)?.takeIf { it.text?.toString() == "Keep my next draft" }
            }
            assertEquals(6, starts.get())
            assertEquals(3, stops.get())
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
