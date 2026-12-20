package com.goreecloud.ai.preview

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.ui.unit.dp
import com.goreecloud.ui.material3.GoreeCloudExpressiveTheme
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

/** Separate-package operator candidate. No real user data or credential persistence. */
class ConnectedChatActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val stopper = Executors.newSingleThreadScheduledExecutor()
    private val session = LocalTurnSession()
    private var lease: EphemeralOpenRouterCredential? = null
    private var apiKey by mutableStateOf(TextFieldState())
    private var foreground by mutableStateOf(false)
    private var pending by mutableStateOf<OpenRouterRequest?>(null)
    private var prompt by mutableStateOf("")
    private var reviewedPrompt by mutableStateOf("")
    private var shown by mutableStateOf(session.snapshot())
    private var failure by mutableStateOf<String?>(null)

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        // None of the sensitive controls use rememberSaveable or a Bundle.
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(transparent)
                    else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            GoreeCloudExpressiveTheme(customAccent = Color(0xFF2563EB), darkTheme = dark, reduceMotion = true) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                    Chat()
                }
            }
        }
    }

    override fun onStart() { super.onStart(); foreground = true }
    override fun onStop() {
        foreground = false
        clearReview()
        apiKey = TextFieldState()
        stopTurn()
        super.onStop()
    }
    override fun onDestroy() {
        stopTurn()
        worker.shutdownNow()
        stopper.shutdown()
        super.onDestroy()
    }

    private fun clearReview() { pending = null; reviewedPrompt = "" }
    private fun stopTurn() {
        session.cancel(session.snapshot().id)
        lease?.close()
        lease = null
        shown = session.snapshot()
    }

    private fun approve(review: OpenRouterRequest) {
        if (!foreground || pending !== review || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        val submitted = reviewedPrompt
        clearReview()
        try {
            review.requirePrompt(prompt)
            val entered = apiKey.text
            val oneUse = EphemeralOpenRouterCredential(CharArray(entered.length) { entered[it] })
            apiKey = TextFieldState()
            lease?.close()
            lease = oneUse
            session.start(submitted, OpenRouterTurnCall(review, oneUse, worker, stopper))
            shown = session.snapshot()
            if (shown.phase == LocalTurnController.Phase.FAILED) {
                lease?.close(); lease = null
            }
            failure = null
        } catch (_: RuntimeException) {
            lease?.close(); lease = null
            apiKey = TextFieldState()
            failure = "Could not start. Check the reviewed request and key format."
        }
    }

    @Composable private fun Chat() {
        var model by remember { mutableStateOf("") }
        var provider by remember { mutableStateOf("") }
        var tokens by remember { mutableStateOf("512") }
        var settingsOpen by remember { mutableStateOf(true) }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val running = shown.phase == LocalTurnController.Phase.RUNNING

        LaunchedEffect(shown.id, shown.phase) {
            while (shown.phase == LocalTurnController.Phase.RUNNING) {
                delay(100)
                shown = session.snapshot()
            }
            if (shown.phase != LocalTurnController.Phase.RUNNING) {
                lease?.close(); lease = null
            }
        }
        BackHandler {
            clearReview(); apiKey = TextFieldState(); stopTurn(); finish()
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { clearReview(); apiKey = TextFieldState(); stopTurn(); finish() }) { Text("Back") }
                Column(Modifier.weight(1f)) {
                    Text("OpenRouter", style = MaterialTheme.typography.titleMedium)
                    Text("Personal test session", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { settingsOpen = !settingsOpen }, enabled = !running) {
                    Text(if (settingsOpen) "Hide" else "Model")
                }
            }
            Text("Connected development candidate · Synthetic prompts only", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (settingsOpen) {
                    Text("Choose a model and provider", style = MaterialTheme.typography.titleMedium)
                    Text("Use exact OpenRouter identifiers. No automatic model or provider fallback.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(model, { if (it.length <= 128) model = it }, label = { Text("Model ID") },
                        singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth().testTag("connected-model"))
                    OutlinedTextField(provider, { if (it.length <= 80) provider = it }, label = { Text("Provider slug") },
                        singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth().testTag("connected-provider"))
                    OutlinedTextField(tokens, { if (it.length <= 4 && it.all(Char::isDigit)) tokens = it },
                        label = { Text("Maximum output tokens (1–4096)") }, singleLine = true, enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("connected-token-limit"))
                    OutlinedSecureTextField(state = apiKey, label = { Text("OpenRouter API key") },
                        enabled = !running, textObfuscationMode = TextObfuscationMode.Hidden,
                        inputTransformation = InputTransformation.maxLengthReject(512),
                        modifier = Modifier.fillMaxWidth().testTag("connected-key"))
                    Text("One request only. The key is not saved and is cleared when leaving or submitting. Your keyboard may still access entered text.",
                        style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                }
                if (shown.phase == LocalTurnController.Phase.IDLE) {
                    Text("Start a test conversation", style = MaterialTheme.typography.headlineSmall)
                    Text("Only your reviewed message is sent. No project context, saved history, tools, attachments, or memory are included.",
                        style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(shown.prompt, style = MaterialTheme.typography.bodyLarge)
                    Text("OpenRouter", style = MaterialTheme.typography.titleMedium)
                    Text(when (shown.phase) {
                        LocalTurnController.Phase.RUNNING -> "Generating…"
                        LocalTurnController.Phase.COMPLETE -> "Reply complete"
                        LocalTurnController.Phase.CANCELLED -> "Stopped locally · Reply may be incomplete"
                        LocalTurnController.Phase.FAILED -> when (shown.failure) {
                            LocalTurnController.Failure.AUTHORIZATION_REJECTED -> "Provider rejected credentials or access."
                            LocalTurnController.Failure.GATEWAY_RATE_LIMITED -> "Provider rate limit."
                            LocalTurnController.Failure.GATEWAY_UNAVAILABLE -> "Provider unavailable."
                            LocalTurnController.Failure.TIMEOUT -> "Request timed out."
                            LocalTurnController.Failure.INVALID_REPLY -> "Unsupported or invalid provider response."
                            LocalTurnController.Failure.INCOMPLETE_REPLY -> "Response ended early."
                            LocalTurnController.Failure.EMPTY_REPLY -> "No visible reply."
                            LocalTurnController.Failure.REPLY_LIMIT -> "Reply size limit."
                            else -> "Request failed. Any partial reply is incomplete."
                        }
                        else -> ""
                    }, style = MaterialTheme.typography.labelMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (shown.reply.isNotEmpty()) Text(shown.reply, style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("connected-reply"))
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(prompt, { if (it.length <= OpenRouterRequest.MAX_PROMPT_BYTES) prompt = it },
                        placeholder = { Text("Write a synthetic test message…") }, enabled = !running,
                        minLines = 1, maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("connected-prompt"),
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("OpenRouter · No fallback", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        if (running) Button(onClick = { stopTurn() }) { Text("Stop") }
                        else Button(enabled = foreground && apiKey.text.isNotBlank() && prompt.isNotBlank(), onClick = {
                            focus.clearFocus(); keyboard?.hide()
                            failure = null
                            try {
                                // Preparing a review does not acquire credentials or transmit anything.
                                val request = OpenRouterRequest.approved(model, provider, tokens.toIntOrNull() ?: 0, prompt, true)
                                reviewedPrompt = prompt
                                pending = request
                            } catch (_: RuntimeException) {
                                failure = "Check the model, provider, output limit and message."
                            }
                        }, modifier = Modifier.testTag("connected-review")) { Text("Review") }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        pending?.let { review ->
            var chargeAccepted by remember(review) { mutableStateOf(false) }
            AlertDialog(onDismissRequest = { clearReview() },
                title = { Text("Review external request") },
                text = {
                    Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Destination: openrouter.ai")
                        Text("Model: " + review.model)
                        Text("Provider: " + review.provider)
                        Text("Output limit: " + review.maxTokens)
                        Text("Zero-retention routing requested; upstream policy is not independently verified. No fallback.")
                        Text("Message", style = MaterialTheme.typography.titleSmall)
                        Text(reviewedPrompt)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = chargeAccepted, onCheckedChange = { chargeAccepted = it })
                            Text("I authorize this synthetic message and accept that my OpenRouter account may be charged.")
                        }
                    }
                },
                confirmButton = { TextButton(enabled = chargeAccepted && foreground, onClick = {
                    if (chargeAccepted) { settingsOpen = false; approve(review) }
                }) { Text("Send to OpenRouter") } },
                dismissButton = { TextButton(onClick = { clearReview() }) { Text("Cancel") } })
        }
    }
}
