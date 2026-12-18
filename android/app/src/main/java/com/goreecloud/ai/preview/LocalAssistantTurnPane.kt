package com.goreecloud.ai.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** One in-memory turn with a caller-selected local provider. No storage, discovery or fallback. */
@Composable
internal fun LocalAssistantTurnPane(selectCall: (String) -> LocalTurnSession.ProviderCall) {
    val session = remember { LocalTurnSession() }
    var prompt by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(session.snapshot()) }
    var couldNotStart by remember { mutableStateOf(false) }

    DisposableEffect(session) {
        onDispose {
            session.cancel(session.snapshot().id)
            session.clear()
        }
    }
    LaunchedEffect(shown.id, shown.phase) {
        while (shown.phase == LocalTurnController.Phase.RUNNING) {
            delay(100)
            shown = session.snapshot()
        }
    }

    val running = shown.phase == LocalTurnController.Phase.RUNNING
    Column(
        Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Local assistant", style = MaterialTheme.typography.headlineSmall)
        Text("This view doesn’t save your exchange.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = prompt,
            onValueChange = { text ->
                if (text.length <= LocalTurnController.MAX_PROMPT_CHARS) prompt = text
            },
            modifier = Modifier.fillMaxWidth().testTag("local-assistant-prompt"),
            label = { Text("Prompt") },
            minLines = 2,
            maxLines = 5,
            enabled = !running
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running) {
                OutlinedButton(onClick = {
                    session.cancel(shown.id)
                    shown = session.snapshot()
                }) { Text("Stop reply") }
            } else {
                Button(enabled = prompt.isNotBlank(), onClick = {
                    // Guard a repeated tap before Compose publishes the next button state.
                    if (prompt.isNotBlank() && session.snapshot().phase != LocalTurnController.Phase.RUNNING) {
                        couldNotStart = false
                        try {
                            val submitted = prompt
                            session.start(submitted, selectCall(submitted))
                            prompt = ""
                            shown = session.snapshot()
                        } catch (_: RuntimeException) {
                            session.clear()
                            shown = session.snapshot()
                            couldNotStart = true
                        }
                    }
                }) { Text("Send to local assistant") }
            }
        }

        val status = if (couldNotStart) "Couldn’t start the local assistant." else when (shown.phase) {
            LocalTurnController.Phase.RUNNING -> "Generating a reply…"
            LocalTurnController.Phase.COMPLETE -> "Reply complete"
            LocalTurnController.Phase.CANCELLED -> "Reply stopped. Any text below is incomplete."
            LocalTurnController.Phase.FAILED -> localTurnFailureText(shown.failure)
            else -> null
        }
        if (status != null) {
            Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (shown.reply.isNotEmpty()) {
            // Announce phase changes, not every arriving fragment.
            Text(shown.reply, modifier = Modifier.testTag("local-assistant-reply"))
        }
    }
}

private fun localTurnFailureText(reason: LocalTurnController.Failure?): String = when (reason) {
    LocalTurnController.Failure.AUTHORIZATION_REJECTED -> "The local gateway rejected access."
    LocalTurnController.Failure.GATEWAY_RATE_LIMITED -> "The local gateway is limiting requests. Try again later."
    LocalTurnController.Failure.GATEWAY_UNAVAILABLE -> "The local gateway is unavailable."
    LocalTurnController.Failure.TIMEOUT -> "The local gateway timed out. Any text below is incomplete."
    LocalTurnController.Failure.INVALID_REPLY -> "The local gateway sent an invalid reply. Any text below is incomplete."
    LocalTurnController.Failure.INCOMPLETE_REPLY -> "The reply ended early. Any text below is incomplete."
    LocalTurnController.Failure.EMPTY_REPLY -> "The local assistant returned no reply."
    LocalTurnController.Failure.REPLY_LIMIT -> "The reply reached its size limit. Any text below is incomplete."
    else -> "Couldn’t finish the local reply. Any text below is incomplete."
}
