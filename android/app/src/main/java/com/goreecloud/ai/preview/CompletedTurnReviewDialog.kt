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
    var outcome by remember(review) { mutableStateOf<CompletedTurnSave.Outcome?>(null) }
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
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Review local save")
                val errorText = when (outcome) {
                    CompletedTurnSave.Outcome.REVIEW_EXPIRED -> "This review expired. Nothing was saved."
                    CompletedTurnSave.Outcome.SAVE_UNCONFIRMED ->
                        "Save not confirmed. Reopen the conversation to check before any further action."
                    else -> null
                }
                if (errorText != null) Text(errorText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error)
            }
        },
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
            }
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.testTag("confirm-completed-turn-save"),
                enabled = !attempted,
                onClick = {
                    if (!attempted) {
                        attempted = true
                        val result = gate.confirmForReview(review)
                        outcome = result
                        if (result == CompletedTurnSave.Outcome.SAVED) onClosed(true)
                    }
                }
            ) { Text("Save exchange") }
        },
        dismissButton = {
            TextButton(onClick = dismiss, modifier = Modifier.testTag("cancel-completed-turn-save")) {
                Text(if (attempted) "Close" else "Cancel")
            }
        }
    )
}
