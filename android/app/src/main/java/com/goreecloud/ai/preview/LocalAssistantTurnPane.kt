package com.goreecloud.ai.preview

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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

/** One explicitly supplied provider and optional explicitly selected destination; no discovery or fallback.
 *  Callers must replace the binding when the account or destination scope changes.
 */
@Composable
internal fun LocalAssistantTurnPane(
    saveBinding: AssistantSaveBinding?,
    selectCall: (String) -> LocalTurnSession.ProviderCall
) {
    key(saveBinding) {
        BoundAssistantTurnPane(saveBinding, null, selectCall)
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
    historyBinding: QualificationHistoryBinding? = null
) {
    val session = remember { LocalTurnSession() }
    val gate = remember(session, saveBinding) { saveBinding?.let { CompletedTurnSave(session, it.append) } }
    var saveReview by remember { mutableStateOf<AssistantSaveReview?>(null) }
    var saveStatus by remember { mutableStateOf<String?>(null) }
    var readingDestination by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var prompt by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf(session.snapshot()) }
    var couldNotStart by remember { mutableStateOf(false) }
    var selectedPreviousId by remember { mutableStateOf<Long?>(null) }
    var reviewPreviousId by remember { mutableStateOf<Long?>(null) }
    var priorRegenerationReply by remember { mutableStateOf<String?>(null) }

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
                if (text.length <= LocalTurnController.MAX_PROMPT_CHARS) prompt = text
            },
            modifier = Modifier.fillMaxWidth().testTag("local-assistant-prompt"),
            label = { Text("Prompt") },
            isError = draftIssue != null,
            supportingText = draftIssue?.let { message ->
                { Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            },
            minLines = 2,
            maxLines = 5,
            enabled = (!running || (qualification && priorRegenerationReply != null)) &&
                !readingDestination && saveReview == null
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running) {
                OutlinedButton(onClick = {
                    session.cancel(shown.id)
                    shown = session.snapshot()
                }) { Text("Stop reply") }
            } else {
                Button(enabled = prompt.isNotBlank() && draftIssue == null && !readingDestination && saveReview == null && reviewPreviousId == null && !sessionClosed, onClick = {
                    // Guard a repeated tap before Compose publishes the next button state.
                    val live = session.snapshot()
                    if ((!qualification || !live.isClosedQualificationSession()) && prompt.isNotBlank() && promptIssue?.invoke(prompt) == null && !readingDestination && saveReview == null && reviewPreviousId == null && live.phase != LocalTurnController.Phase.RUNNING) {
                        gate?.cancel()
                        saveStatus = null
                        couldNotStart = false
                        try {
                            val submitted = prompt
                            val selection = selectedPreviousId
                            val current = session.snapshot()
                            if (selection == null || (historyBinding != null &&
                                    current.id == selection && current.phase == LocalTurnController.Phase.COMPLETE &&
                                    historyBinding.rejection(submitted, current) == null)
                            ) {
                                val call = if (selection == null) selectCall(submitted)
                                    else requireNotNull(historyBinding).call(submitted, current)
                                session.start(submitted, call)
                                priorRegenerationReply = null
                                selectedPreviousId = null
                                prompt = ""
                            }
                            shown = session.snapshot()
                        } catch (_: RuntimeException) {
                            session.clear()
                            selectedPreviousId = null
                            shown = session.snapshot()
                            couldNotStart = true
                        }
                    }
                }) { Text("Send to local assistant") }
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

        val status = if (couldNotStart) "Couldn’t start the local assistant." else when (shown.phase) {
            LocalTurnController.Phase.RUNNING -> "Generating a reply…"
            LocalTurnController.Phase.COMPLETE -> "Reply complete"
            LocalTurnController.Phase.CANCELLED -> if (qualification)
                "Reply updates stopped. This doesn’t confirm the model stopped."
            else "Reply stopped. Any text below is incomplete."
            LocalTurnController.Phase.FAILED -> localTurnFailureText(shown.failure)
            else -> null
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
        if (shown.reply.isNotEmpty()) {
            // Announce phase changes, not every arriving fragment.
            Text(shown.reply, modifier = Modifier.testTag("local-assistant-reply"))
        }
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
