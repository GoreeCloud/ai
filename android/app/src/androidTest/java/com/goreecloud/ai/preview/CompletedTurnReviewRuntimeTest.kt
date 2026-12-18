package com.goreecloud.ai.preview

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.platform.ComposeView
import androidx.compose.runtime.SideEffect
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

/** Test APK only. Synthetic in-memory destination, never an actual user's database. */
class CompletedTurnReviewRuntimeTest {
    @Test fun reviewShowsExactExchangeAndRequiresExplicitApproval() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val session = LocalTurnSession()
        val longReply = (1..100).joinToString("\n") { "Synthetic long response line $it" }
        fun complete(reply: String) {
            session.start("Synthetic review prompt", object : LocalTurnSession.ProviderCall {
                override fun start(prompt: String, listener: LocalTurnSession.Listener) {
                    listener.onText(reply)
                    listener.onComplete()
                }
                override fun requestStop() {}
            })
        }
        complete("Synthetic review reply")
        val writes = AtomicInteger()
        val gate = CompletedTurnSave(session) { id, revision, prompt, reply ->
            check(id == 17L && revision == 3L)
            check(prompt == "Synthetic review prompt")
            writes.incrementAndGet()
            if (reply == longReply) throw IllegalStateException("Synthetic unconfirmed write")
            check(reply == "Synthetic review reply")
        }
        val destination = PersonalConversationStore.Conversation(17, 3, "Synthetic destination")
        val shown = mutableStateOf<CompletedTurnSave.Review?>(null)
        val result = mutableStateOf("Not saved")
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val mounted = CountDownLatch(1)
        val targetPackage = inst.targetContext.packageName
        fun node(label: String): AccessibilityNodeInfo {
            val until = SystemClock.uptimeMillis() + 12000
            var foreground = "none"
            var visible = 0
            while (SystemClock.uptimeMillis() < until) {
                val root = inst.uiAutomation.rootInActiveWindow
                foreground = root?.packageName?.toString() ?: "none"
                if (root != null && foreground == targetPackage) {
                    val queue = ArrayDeque<AccessibilityNodeInfo>()
                    queue.addLast(root)
                    var remaining = 256
                    visible = 0
                    while (queue.isNotEmpty() && remaining-- > 0) {
                        val current = queue.removeFirst()
                        if (current.packageName?.toString() == targetPackage && current.isVisibleToUser) {
                            visible++
                            if (current.text?.toString() == label) return current
                        }
                        for (i in 0 until current.childCount) current.getChild(i)?.let(queue::addLast)
                    }
                    check(queue.isEmpty()) { "Synthetic review accessibility traversal exceeded bound" }
                }
                SystemClock.sleep(100)
            }
            throw AssertionError("Missing synthetic test label: $label (foreground: $foreground; visible nodes: $visible)")
        }
        fun click(label: String) {
            var item: AccessibilityNodeInfo? = node(label)
            while (item != null && !item.isClickable) item = item.parent
            assertNotNull("Clickable node missing: $label", item)
            assertTrue(item!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        try {
            inst.runOnMainSync {
                activity.setContentView(ComposeView(activity).apply {
                    setContent {
                    MaterialTheme {
                        SideEffect { mounted.countDown() }
                        Column {
                            val review = shown.value
                            if (review == null) {
                                if (result.value == "Saved") {
                                    Text("Saved")
                                    TextButton(onClick = {
                                        complete(longReply)
                                        shown.value = gate.prepare(17, 3)
                                    }) { Text("Review long synthetic exchange") }
                                } else {
                                    TextButton(onClick = { shown.value = gate.prepare(17, 3) }) {
                                        Text("Review synthetic exchange")
                                    }
                                }
                            } else {
                                CompletedTurnReviewDialog(gate, review, destination) { saved ->
                                    shown.value = null
                                    result.value = if (saved) "Saved" else "Not saved"
                                }
                            }
                        }
                    }
                    }
                })
            }
            assertTrue("Review composition never mounted", mounted.await(12, TimeUnit.SECONDS))
            click("Review synthetic exchange")
            node("Synthetic destination")
            node("Synthetic review prompt")
            node("Synthetic review reply")
            assertEquals(0, writes.get())
            click("Cancel")
            node("Review synthetic exchange")
            assertEquals(0, writes.get())
            click("Review synthetic exchange")
            click("Save exchange")
            node("Saved")
            assertEquals(1, writes.get())
            click("Review long synthetic exchange")
            click("Save exchange")
            val status = node("Save not confirmed. Reopen the conversation to check before any further action.")
            assertTrue("Status was not visible without scrolling", status.isVisibleToUser)
            assertEquals(2, writes.get())
            click("Close")
            node("Review synthetic exchange")
            assertEquals(2, writes.get())
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
