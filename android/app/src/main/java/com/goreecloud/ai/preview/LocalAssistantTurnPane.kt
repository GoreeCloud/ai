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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
        BoundAssistantTurnPane(saveBinding, null, selectCall,
            initialPrompt = initialPrompt, onReturnDraft = onReturnDraft)
    }
}

internal class QualificationHistoryBinding(
    val rejection: (String, LocalTurnController.Snapshot) -> String?,
    val call: (String, LocalTurnController.Snapshot) -> LocalTurnSession.ProviderCall
)

/** Only an isolated development caller opts into the gateway's narrower prompt policy. */
@Composable
internal fun LocalAssistantQualificationPane(
    promptIssue: (String) -> String?,
    historyBinding: QualificationHistoryBinding?,
    selectCall: (String) -> LocalTurnSession.ProviderCall
) {
    BoundAssistantTurnPane(null, promptIssue, selectCall, qualification = true, historyBinding = historyBinding)
}

@Composable
private fun BoundAssistantTurnPane(
    saveBinding: AssistantSaveBinding?,
    promptIssue: ((String) -> String?)?,
    selectCall: (String) -> LocalTurnSession.ProviderCall,
    qualification: Boolean = false,
    historyBinding: QualificationHistoryBinding? = null,
    initialPrompt: String = "",
    onReturnDraft: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val clipboard = remember(context) { context.getSystemService(ClipboardManager::class.java) }
    val session = remember { LocalTurnSession() }
    val gate = remember(session, saveBinding) { saveBinding?.let { CompletedTurnSave(session, it.append) } }
    var saveReview by remember { mutableStateOf<AssistantSaveReview?>(null) }
    var saveStatus by remember { mutableStateOf<String?>(null) }
    var readingDestination by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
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
    var selectedPreviousId by remember { mutableStateOf<Long?>(null) }
    var reviewPreviousId by remember { mutableStateOf<Long?>(null) }
    var priorRegenerationReply by remember { mutableStateOf<String?>(null) }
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
        if (qualification && shown.phase == LocalTurnController.Phase.COMPLETE) {
            priorRegenerationReply = null
        }
        if (qualification && prompt.isEmpty() && (shown.isClosedQualificationSession() ||
                shown.failure == LocalTurnController.Failure.GATEWAY_REQUEST_REJECTED ||
                shown.failure == LocalTurnController.Failure.GATEWAY_GENERATION_FAILED)) {
            prompt = shown.prompt
        }
    }

    LaunchedEffect(shown.id, shown.phase) {
        // The test session keeps its own request-specific recovery rules.
        if (!qualification && shown.phase == LocalTurnController.Phase.FAILED &&
            prompt.isEmpty() && !rejectedOversizedEdit
        ) {
            prompt = shown.prompt
        }
    }

    val sessionClosed = qualification && shown.isClosedQualificationSession()
    val running = shown.phase == LocalTurnController.Phase.RUNNING
    val previous = shown.takeIf { historyBinding != null && it.phase == LocalTurnController.Phase.COMPLETE }
    val selectedPrevious = previous?.takeIf { it.id == selectedPreviousId }
    val reviewedPrevious = previous?.takeIf { it.id == reviewPreviousId }
    val draftIssue = if (prompt.isEmpty()) null else
        promptIssue?.invoke(prompt) ?: selectedPrevious?.let { historyBinding?.rejection?.invoke(prompt, it) }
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
            label = { Text(if (!qualification && running) "Next prompt draft" else "Prompt") },
            isError = rejectedOversizedEdit || draftIssue != null,
            supportingText = (if (rejectedOversizedEdit) {
                "That edit exceeded the prompt limit. Your previous draft is unchanged."
            } else draftIssue)?.let { message ->
                { Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            },
            minLines = 2,
            maxLines = 5,
            enabled = (!qualification || !running || priorRegenerationReply != null) &&
                !readingDestination && saveReview == null && draftClearReview == null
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
                    enabled = prompt.isNotBlank() && !rejectedOversizedEdit && draftIssue == null &&
                        !readingDestination && saveReview == null && draftClearReview == null &&
                        reviewPreviousId == null && !sessionClosed,
                    onClick = {
                        val live = session.snapshot()
                        val submitted = prompt
                        val selection = selectedPreviousId
                        if ((!qualification || !live.isClosedQualificationSession()) &&
                            submitted.isNotBlank() && !rejectedOversizedEdit &&
                            promptIssue?.invoke(submitted) == null && !readingDestination &&
                            saveReview == null && draftClearReview == null &&
                            reviewPreviousId == null && live.phase != LocalTurnController.Phase.RUNNING &&
                            (selection == null || (historyBinding != null && live.id == selection &&
                                live.phase == LocalTurnController.Phase.COMPLETE &&
                                historyBinding.rejection(submitted, live) == null))
                        ) {
                            gate?.cancel()
                            saveStatus = null
                            couldNotStart = false
                            stopRequestFailed = false
                            try {
                                val call = if (selection == null) selectCall(submitted)
                                    else requireNotNull(historyBinding).call(submitted, live)
                                session.start(submitted, call)
                                if (!qualification) lastSubmittedPrompt = submitted
                                priorRegenerationReply = null
                                selectedPreviousId = null
                                prompt = ""
                                rejectedOversizedEdit = false
                            } catch (_: RuntimeException) {
                                session.clear()
                                selectedPreviousId = null
                                couldNotStart = true
                            }
                            shown = session.snapshot()
                        }
                    }
                ) { Text("Send to local assistant") }
            }
        }

        if (sessionClosed) ClosedQualificationDraftCopy(prompt)

        if (previous != null && !readingDestination && saveReview == null) {
            OutlinedButton(onClick = {
                val current = session.snapshot()
                if (current.id == previous.id && current.phase == LocalTurnController.Phase.COMPLETE) {
                    if (selectedPreviousId == current.id) selectedPreviousId = null
                    else {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        reviewPreviousId = current.id
                    }
                }
            }) {
                Text(if (selectedPrevious != null) "Remove previous exchange" else "Review previous exchange")
            }
            if (selectedPrevious != null) Text(
                "Previous exchange selected for the next send.",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
        }

        if (qualification && shown.phase == LocalTurnController.Phase.COMPLETE) {
            val renderedTurnId = shown.id
            OutlinedButton(
                enabled = selectedPreviousId == null && reviewPreviousId == null,
                onClick = {
                    val current = session.snapshot()
                    if (current.id == renderedTurnId && current.phase == LocalTurnController.Phase.COMPLETE &&
                        selectedPreviousId == null && reviewPreviousId == null &&
                        promptIssue?.invoke(current.prompt) == null
                    ) {
                        try {
                            session.start(current.prompt, selectCall(current.prompt))
                            priorRegenerationReply = current.reply
                            couldNotStart = false
                        } catch (_: RuntimeException) {
                            couldNotStart = true
                        }
                        shown = session.snapshot()
                    }
                }
            ) { Text("Regenerate without history") }
            Text("Resends the last prompt alone and keeps your draft.",
                style = MaterialTheme.typography.bodySmall)
        }

        if (reviewedPrevious != null) {
            AlertDialog(
                onDismissRequest = { reviewPreviousId = null },
                title = { Text("Include this exchange?") },
                text = {
                    Column(
                        Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("These messages go to the local assistant only when you send your next prompt.")
                        Text("Previous prompt", style = MaterialTheme.typography.labelLarge)
                        Text(reviewedPrevious.prompt)
                        Text("Previous reply", style = MaterialTheme.typography.labelLarge)
                        Text(reviewedPrevious.reply)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val current = session.snapshot()
                        if (current.id == reviewedPrevious.id && current.phase == LocalTurnController.Phase.COMPLETE) {
                            selectedPreviousId = current.id
                        }
                        reviewPreviousId = null
                    }) { Text("Include exchange") }
                },
                dismissButton = {
                    TextButton(onClick = { reviewPreviousId = null }) { Text("Cancel review") }
                }
            )
        }

        if (rejectedOversizedEdit) {
            TextButton(onClick = { rejectedOversizedEdit = false }) { Text("Dismiss prompt limit notice") }
        }

        if (!qualification && !running && !readingDestination && saveReview == null && prompt.isNotEmpty()) {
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
            LocalTurnController.Phase.CANCELLED -> when {
                qualification -> "Reply updates stopped. This doesn’t confirm the model stopped."
                stopRequestFailed -> "Reply updates stopped, but the local model may still be running. This reply is incomplete."
                else -> "Reply updates stopped. Any text below is incomplete."
            }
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
        if (qualification && shown.phase != LocalTurnController.Phase.COMPLETE) {
            priorRegenerationReply?.let { previousReply ->
                Text(if (running) "Previous reply while regenerating" else "Previous reply, not regenerated",
                    style = MaterialTheme.typography.labelLarge)
                Text(previousReply)
            }
        }
        val reusablePrompt = lastSubmittedPrompt
        if (!qualification && !running && !readingDestination && saveReview == null &&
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
            if (!qualification && !running && !readingDestination && saveReview == null) {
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
            if (!qualification && (shown.phase == LocalTurnController.Phase.COMPLETE || canCopyIncomplete) &&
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

private fun LocalTurnController.Snapshot.isClosedQualificationSession(): Boolean =
    phase == LocalTurnController.Phase.FAILED &&
        (failure == LocalTurnController.Failure.GATEWAY_SESSION_EXPIRED ||
            failure == LocalTurnController.Failure.GATEWAY_SESSION_STOPPED ||
            failure == LocalTurnController.Failure.GATEWAY_RATE_LIMITED)

private fun localTurnFailureText(reason: LocalTurnController.Failure?): String = when (reason) {
    LocalTurnController.Failure.AUTHORIZATION_REJECTED -> "The local gateway rejected access."
    LocalTurnController.Failure.GATEWAY_REQUEST_REJECTED ->
        "The local gateway rejected this request. Review the draft before trying again."
    LocalTurnController.Failure.GATEWAY_GENERATION_FAILED ->
        "The local model did not return a reply. Review the draft before trying again."
    LocalTurnController.Failure.GATEWAY_RATE_LIMITED ->
        "This local session reached its request limit. Start a new session before sending again."
    LocalTurnController.Failure.GATEWAY_UNAVAILABLE -> "The local gateway is unavailable."
    LocalTurnController.Failure.GATEWAY_SESSION_EXPIRED -> "This local session expired. Start a new session before sending again."
    LocalTurnController.Failure.GATEWAY_SESSION_STOPPED -> "This local session was stopped. Start a new session before sending again."
    LocalTurnController.Failure.TIMEOUT -> "The local gateway timed out. Any text below is incomplete."
    LocalTurnController.Failure.INVALID_REPLY -> "The local gateway sent an invalid reply. Any text below is incomplete."
    LocalTurnController.Failure.INCOMPLETE_REPLY -> "The reply ended early. Any text below is incomplete."
    LocalTurnController.Failure.EMPTY_REPLY -> "The local assistant returned no reply."
    LocalTurnController.Failure.REPLY_LIMIT -> "The reply reached its size limit. Any text below is incomplete."
    else -> "Couldn’t finish the local reply. Any text below is incomplete."
}
