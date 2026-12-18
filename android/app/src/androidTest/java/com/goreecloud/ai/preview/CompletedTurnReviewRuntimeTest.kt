package com.goreecloud.ai.preview

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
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
        session.start("Synthetic review prompt", object : LocalTurnSession.ProviderCall {
            override fun start(prompt: String, listener: LocalTurnSession.Listener) {
                listener.onText("Synthetic review reply")
                listener.onComplete()
            }
            override fun requestStop() {}
        })
        val writes = AtomicInteger()
        val gate = CompletedTurnSave(session) { id, revision, prompt, reply ->
            check(id == 17L && revision == 3L)
            check(prompt == "Synthetic review prompt" && reply == "Synthetic review reply")
            writes.incrementAndGet()
        }
        val destination = PersonalConversationStore.Conversation(17, 3, "Synthetic destination")
        val shown = mutableStateOf<CompletedTurnSave.Review?>(null)
        val result = mutableStateOf("Not saved")
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun node(label: String): AccessibilityNodeInfo {
            val until = SystemClock.uptimeMillis() + 12000
            while (SystemClock.uptimeMillis() < until) {
                val root = inst.uiAutomation.rootInActiveWindow
                val found = root?.findAccessibilityNodeInfosByText(label)
                    ?.firstOrNull { it.text?.toString() == label }
                if (found != null) return found
                SystemClock.sleep(100)
            }
            throw AssertionError("Missing test label: $label")
        }
        fun click(label: String) {
            var item: AccessibilityNodeInfo? = node(label)
            while (item != null && !item.isClickable) item = item.parent
            assertNotNull("Clickable node missing: $label", item)
            assertTrue(item!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        try {
            inst.runOnMainSync {
                activity.setContent {
                    MaterialTheme {
                        Box {
                            val review = shown.value
                            if (review == null) {
                                if (result.value == "Saved") Text("Saved")
                                else TextButton(onClick = { shown.value = gate.prepare(17, 3) }) {
                                    Text("Review synthetic exchange")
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
            }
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
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
