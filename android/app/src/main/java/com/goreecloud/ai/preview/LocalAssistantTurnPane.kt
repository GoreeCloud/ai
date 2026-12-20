package com.goreecloud.ai.preview

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Explicit caller-owned destination. Not an account authorization boundary. */
internal class AssistantSaveBinding(
    val conversationId: Long,
    val readSelected: () -> PersonalConversationStore.Conversation,
    val append: CompletedTurnSave.Destination
) {
    init { require(conversationId > 0) }
}

private data class AssistantSaveReview(
    val destination: PersonalConversationStore.Conversation,
    val review: CompletedTurnSave.Review
)

/** The original volatile path remains available without any storage binding. */
@Composable
internal fun LocalAssistantTurnPane(selectCall: (String) -> LocalTurnSession.ProviderCall) {
    LocalAssistantTurnPane(null, selectCall)
}

/** Fixed-scope callers only; switching callers must use the explicit scope overload. */
@Composable
internal fun LocalAssistantTurnPane(
    saveBinding: AssistantSaveBinding?,
    selectCall: (String) -> LocalTurnSession.ProviderCall
) {
    LocalAssistantTurnPane(Unit, saveBinding, selectCall = selectCall)
}

/** Pass a stable, opaque scope key that changes with the selected context or provider configuration.
 * Replacing the scope drops volatile state, cancels work, and invalidates pending save review.
 * This is a UI lifecycle boundary, not authenticated account isolation.
 */
@Composable
internal fun LocalAssistantTurnPane(
    scopeKey: Any,
    saveBinding: AssistantSaveBinding?,
    initialPrompt: String = "",
    onReturnDraft: ((String) -> Unit)? = null,
    selectCall: (String) -> LocalTurnSession.ProviderCall
) {
    key(scopeKey, saveBinding) {
        BoundAssistantTurnPane(saveBinding, initialPrompt, onReturnDraft, selectCall)
    }
}

@Composable
private fun BoundAssistantTurnPane(
    saveBinding: AssistantSaveBinding?,
    initialPrompt: String,
    onReturnDraft: ((String) -> Unit)?,
    selectCall: (String) -> LocalTurnSession.ProviderCall
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val session = remember { LocalTurnSession() }
    val gate = remember(session, saveBinding) { saveBinding?.let { CompletedTurnSave(session, it.append) } }
    var saveReview by remember { mutableStateOf<AssistantSaveReview?>(null) }
    var saveStatus by remember { mutableStateOf<String?>(null) }
    var readingDestination by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Caller supplies a one-time copy for this scope, never a request.
    var prompt by remember { mutableStateOf(initialPrompt.takeIf {
        it.length <= LocalTurnController.MAX_PROMPT_CHARS
    }.orEmpty()) }
    var draftClearReview by remember { mutableStateOf<String?>(null) }
    // Reply dismissal does not discard the last submitted prompt in this live scope.
    var lastSubmittedPrompt by remember { mutableStateOf("") }
    var rejectedOversizedEdit by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(session.snapshot()) }
    var couldNotStart by remember { mutableStateOf(false) }
    var stopRequestFailed by remember { mutableStateOf(false) }

    DisposableEffect(session) {
        onDispose {
            gate?.cancel()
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

    LaunchedEffect(shown.id, shown.phase) {
        // Don't overwrite a next draft or resend a failed exchange.
        if (shown.phase == LocalTurnController.Phase.FAILED && prompt.isEmpty() && !rejectedOversizedEdit) {
            prompt = shown.prompt
        }
    }

    val running = shown.phase == LocalTurnController.Phase.RUNNING
    Column(
        Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Local assistant", style = MaterialTheme.typography.headlineSmall)
        Text(if (saveBinding == null) "This view doesn’t save your exchange."
            else "Your exchange stays in memory until you explicitly review and save it.",
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = prompt,
            onValueChange = { text ->
                rejectedOversizedEdit = text.length > LocalTurnController.MAX_PROMPT_CHARS
                if (!rejectedOversizedEdit) prompt = text
            },
            modifier = Modifier.fillMaxWidth().testTag("local-assistant-prompt"),
            label = { Text(if (running) "Next prompt draft" else "Prompt") },
            isError = rejectedOversizedEdit,
            supportingText = if (rejectedOversizedEdit) {
                {
                    Text(
                        "That edit exceeded the prompt limit. Your previous draft is unchanged.",
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            } else null,
            minLines = 2,
            maxLines = 5,
            enabled = !readingDestination && saveReview == null && draftClearReview == null
        )
        if (onReturnDraft != null && !running && prompt.isNotBlank() && prompt != initialPrompt &&
            !rejectedOversizedEdit && !readingDestination && saveReview == null && draftClearReview == null) {
            OutlinedButton(
                modifier = Modifier.testTag("local-assistant-return-draft"),
                onClick = {
                    if (session.snapshot().phase != LocalTurnController.Phase.RUNNING &&
                        prompt.isNotBlank() && prompt != initialPrompt && !rejectedOversizedEdit) onReturnDraft(prompt)
                }
            ) { Text("Use edit on Home") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running) {
                OutlinedButton(onClick = {
                    stopRequestFailed =
                        session.cancel(shown.id) == LocalTurnSession.Cancellation.PROVIDER_STOP_FAILED
                    shown = session.snapshot()
                }) { Text("Stop reply") }
            } else {
                Button(
                    modifier = Modifier.testTag("local-assistant-send"),
                    enabled = prompt.isNotBlank() && !rejectedOversizedEdit && !readingDestination &&
                        saveReview == null && draftClearReview == null,
                    onClick = {
                        // Guard a repeated tap before Compose publishes the next button state.
                        if (prompt.isNotBlank() && !rejectedOversizedEdit && !readingDestination && saveReview == null &&
                            draftClearReview == null && session.snapshot().phase != LocalTurnController.Phase.RUNNING
                        ) {
                            gate?.cancel()
                            saveStatus = null
                            couldNotStart = false
                            stopRequestFailed = false
                            try {
                                val submitted = prompt
                                session.start(submitted, selectCall(submitted))
                                lastSubmittedPrompt = submitted
                                prompt = ""
                                rejectedOversizedEdit = false
                                shown = session.snapshot()
                            } catch (_: RuntimeException) {
                                session.clear()
                                shown = session.snapshot()
                                couldNotStart = true
                            }
                        }
                    }
                ) { Text("Send to local assistant") }
            }
        }

        if (rejectedOversizedEdit) {
            TextButton(onClick = { rejectedOversizedEdit = false }) { Text("Dismiss prompt limit notice") }
        }

        if (!running && !readingDestination && saveReview == null && prompt.isNotEmpty()) {
            TextButton(
                enabled = draftClearReview == null,
                onClick = {
                    if (draftClearReview == null && !readingDestination && saveReview == null &&
                        session.snapshot().phase != LocalTurnController.Phase.RUNNING && prompt.isNotEmpty()
                    ) {
                        draftClearReview = prompt
                    }
                }
            ) { Text("Clear prompt draft") }
        }

        val status = if (couldNotStart) "Couldn’t start the local assistant." else when (shown.phase) {
            LocalTurnController.Phase.RUNNING -> "Generating a reply…"
            LocalTurnController.Phase.COMPLETE -> "Reply complete"
            LocalTurnController.Phase.CANCELLED -> if (stopRequestFailed)
                "Reply updates stopped, but the local model may still be running. This reply is incomplete."
            else "Reply updates stopped. Any text below is incomplete."
            LocalTurnController.Phase.FAILED -> localTurnFailureText(shown.failure)
            LocalTurnController.Phase.IDLE -> if (stopRequestFailed)
                "The reply is hidden, but the local model may still be running."
            else null
        }
        if (status != null) {
            Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (saveBinding != null && gate != null && gate.canReview(shown.id)) {
            OutlinedButton(
                enabled = saveReview == null && !readingDestination,
                modifier = Modifier.testTag("review-assistant-save"),
                onClick = {
                    if (!readingDestination && saveReview == null) {
                        readingDestination = true
                        val turnId = shown.id
                        scope.launch {
                            try {
                                val destination = withContext(Dispatchers.IO) { saveBinding.readSelected() }
                                require(destination.id == saveBinding.conversationId)
                                check(gate.canReview(turnId))
                                val review = gate.prepare(destination.id, destination.revision)
                                saveReview = AssistantSaveReview(destination, review)
                                saveStatus = null
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: RuntimeException) {
                                gate.cancel()
                                saveStatus = "Cannot review this exchange. Check the selected conversation and storage limits."
                            } finally {
                                readingDestination = false
                            }
                        }
                    }
                }
            ) { Text("Review save to selected conversation") }
        }
        if (readingDestination) Text("Reading selected conversation…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        saveStatus?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        val reusablePrompt = lastSubmittedPrompt
        if (!running && !readingDestination && saveReview == null &&
            !rejectedOversizedEdit && prompt.isEmpty() && reusablePrompt.isNotEmpty()
        ) {
            OutlinedButton(onClick = {
                val current = session.snapshot()
                if (current.id == shown.id && current.phase != LocalTurnController.Phase.RUNNING &&
                    !readingDestination && saveReview == null && !rejectedOversizedEdit &&
                    prompt.isEmpty() && lastSubmittedPrompt == reusablePrompt
                ) {
                    prompt = reusablePrompt
                }
            }) { Text("Use last prompt as draft") }
        }
        if (shown.reply.isNotEmpty()) {
            // Announce phase changes, not every arriving fragment.
            if (!running && !readingDestination && saveReview == null) {
                OutlinedButton(onClick = {
                    val current = session.snapshot()
                    if (current.id == shown.id && current.reply.isNotEmpty() &&
                        current.phase != LocalTurnController.Phase.RUNNING &&
                        !readingDestination && saveReview == null
                    ) {
                        gate?.cancel()
                        session.clear()
                        shown = session.snapshot()
                        saveStatus = "Reply cleared from this view."
                    }
                }) { Text("Clear reply from view") }
            }
            Text(shown.reply, modifier = Modifier.testTag("local-assistant-reply"))
            val canCopyIncomplete = shown.phase == LocalTurnController.Phase.CANCELLED ||
                shown.phase == LocalTurnController.Phase.FAILED
            if ((shown.phase == LocalTurnController.Phase.COMPLETE || canCopyIncomplete) &&
                clipboard != null && !readingDestination && saveReview == null
            ) {
                val replyId = shown.id
                val replyPhase = shown.phase
                val clipLabel = if (canCopyIncomplete) "Incomplete assistant reply" else "Assistant reply"
                OutlinedButton(onClick = {
                    val current = session.snapshot()
                    if (current.id == replyId && current.phase == replyPhase &&
                        current.reply.isNotEmpty() && !readingDestination && saveReview == null
                    ) {
                        val clip = ClipData.newPlainText(clipLabel, current.reply)
                        clip.description.extras = PersistableBundle().apply {
                            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                        try {
                            clipboard.setPrimaryClip(clip)
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                Toast.makeText(context, if (canCopyIncomplete) "Incomplete reply copied" else "Reply copied",
                                    Toast.LENGTH_SHORT).show()
                            }
                        } catch (_: RuntimeException) {
                            Toast.makeText(context, "Couldn’t copy the reply", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text(if (canCopyIncomplete) "Copy incomplete reply" else "Copy reply") }
            }
        }
    }
    val draftToClear = draftClearReview
    if (draftToClear != null) {
        AlertDialog(
            onDismissRequest = { draftClearReview = null },
            title = { Text("Clear this draft?") },
            text = { Text("Only the unsent prompt will be cleared. Your reply and saved conversations won’t change.") },
            confirmButton = {
                TextButton(onClick = {
                    if (draftClearReview == draftToClear && prompt == draftToClear) {
                        prompt = ""
                        rejectedOversizedEdit = false
                    }
                    draftClearReview = null
                }) { Text("Clear text") }
            },
            dismissButton = {
                TextButton(onClick = { draftClearReview = null }) { Text("Keep draft") }
            }
        )
    }

    val activeReview = saveReview
    if (activeReview != null && gate != null) {
        CompletedTurnReviewDialog(gate, activeReview.review, activeReview.destination) { saved ->
            saveReview = null
            saveStatus = when {
                saved -> "Exchange saved to selected conversation."
                gate.outcomeOf(activeReview.review) == CompletedTurnSave.Outcome.SAVE_UNCONFIRMED ->
                    "Save not confirmed. Reopen the conversation to check."
                else -> null
            }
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
