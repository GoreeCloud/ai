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

/** Review only a caller-selected, completed response; no provider or history discovery. */
@Composable
internal fun CompletedTurnReviewDialog(
    gate: CompletedTurnSave,
    review: CompletedTurnSave.Review,
    destination: PersonalConversationStore.Conversation,
    onClosed: (saved: Boolean) -> Unit
) {
    require(destination.id == review.conversationId && destination.revision == review.revision)
    var failed by remember(review) { mutableStateOf(false) }
    var attempted by remember(review) { mutableStateOf(false) }
    DisposableEffect(gate, review) {
        onDispose { gate.cancel(review) }
    }
    val dismiss = {
        gate.cancel(review)
        onClosed(false)
    }
    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true }.testTag("completed-turn-review"),
        onDismissRequest = dismiss,
        title = { Text("Review local save") },
        text = {
            Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Destination", style = MaterialTheme.typography.labelMedium)
                Text(destination.title, style = MaterialTheme.typography.titleMedium)
                Text("Your prompt", style = MaterialTheme.typography.labelMedium)
                Text(review.prompt)
                HorizontalDivider()
                Text("Completed assistant response", style = MaterialTheme.typography.labelMedium)
                Text(review.reply)
                Text("Saves only this exchange on this device. No automatic history collection.",
                    style = MaterialTheme.typography.bodySmall)
                if (failed) Text("Save not confirmed. Reopen the conversation to check before any further action.",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("confirm-completed-turn-save"),
                enabled = !attempted,
                onClick = {
                    attempted = true
                    val saved = try {
                        gate.confirm(review)
                        true
                    } catch (_: RuntimeException) {
                        failed = true
                        false
                    }
                    if (saved) onClosed(true)
                }
            ) { Text("Save exchange") }
        },
        dismissButton = {
            TextButton(onClick = dismiss, modifier = Modifier.testTag("cancel-completed-turn-save")) {
                Text(if (failed) "Close" else "Cancel")
            }
        }
    )
}
