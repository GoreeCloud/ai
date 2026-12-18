package com.goreecloud.ai.preview

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.test.platform.app.InstrumentationRegistry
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
        val stops = AtomicInteger()
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity

        fun awaitNode(label: String, search: (AccessibilityNodeInfo) -> AccessibilityNodeInfo?): AccessibilityNodeInfo {
            val limit = SystemClock.uptimeMillis() + 12_000L
            while (SystemClock.uptimeMillis() < limit) {
                inst.uiAutomation.rootInActiveWindow?.let(search)?.let { return it }
                SystemClock.sleep(100)
            }
            throw AssertionError("Missing synthetic control: $label")
        }
        fun text(label: String) = awaitNode(label) { root ->
            root.findAccessibilityNodeInfosByText(label).firstOrNull { it.text?.toString() == label }
        }
        fun click(label: String) {
            var item: AccessibilityNodeInfo? = text(label)
            while (item != null && !item.isClickable) item = item.parent
            assertNotNull("No clickable control: $label", item)
            assertTrue(item!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }

        try {
            inst.runOnMainSync {
                activity.setContent {
                    MaterialTheme {
                        LocalAssistantTurnPane {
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
            }
            val input = awaitNode("Prompt") { root ->
                root.findAccessibilityNodeInfosByViewId("local-assistant-prompt").firstOrNull()
            }
            val edit = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Synthetic prompt")
            }
            assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, edit))
            assertEquals(0, starts.get())
            click("Send to local assistant")
            text("Generating a reply…")
            assertEquals(1, starts.get())
            val callback = requireNotNull(listener.get())
            callback.onText("Synthetic partial reply")
            assertTrue(text("Synthetic partial reply").isVisibleToUser)
            click("Stop reply")
            text("Reply stopped. Any text below is incomplete.")
            callback.onText("Synthetic late reply")
            callback.onComplete()
            inst.waitForIdleSync()
            assertTrue(text("Synthetic partial reply").isVisibleToUser)
            assertNotNull(text("Reply stopped. Any text below is incomplete."))
            assertEquals(1, stops.get())
            assertEquals(1, starts.get())
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
