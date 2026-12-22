package com.goreecloud.ai.preview

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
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
    private val sessionKey = ForegroundOpenRouterCredential()
    private var sessionKeyReady by mutableStateOf(false)
    private var rememberKeyReview by mutableStateOf(false)
    private var apiKey by mutableStateOf(TextFieldState())
    private var foreground by mutableStateOf(false)
    private var pending by mutableStateOf<OpenRouterRequest?>(null)
    private var prompt by mutableStateOf("")
    private var reviewedPrompt by mutableStateOf("")
    private var shown by mutableStateOf(session.snapshot())
    private var failure by mutableStateOf<String?>(null)
    private var history by mutableStateOf(OpenRouterHistory.empty())
    private var historyFull by mutableStateOf(false)
    private val archive by lazy { OpenRouterArchiveStore(applicationContext) }
    private var archiveRevision by mutableStateOf<String?>(null)
    private var archiveReady by mutableStateOf(false)
    private var archiveBusy by mutableStateOf(false)
    private var archiveAction by mutableStateOf<String?>(null)
    private var archiveStatus by mutableStateOf<String?>(null)
    private var recordedId = 0L
    private var rejectedKeyTurnId = 0L
    private var includeHistory by mutableStateOf(false)
    private var resetReview by mutableStateOf(false)
    private var catalogCall: OpenRouterCatalogCall? = null
    private var catalogLoading by mutableStateOf(false)
    private var catalog by mutableStateOf<List<OpenRouterCatalog.Model>>(emptyList())
    private var catalogStatus by mutableStateOf<String?>(null)
    private var catalogReview by mutableStateOf(false)
    private var catalogOpen by mutableStateOf(false)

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

    override fun onStart() {
        super.onStart()
        foreground = true
        if (!archiveBusy) refreshArchive()
    }
    override fun onStop() {
        foreground = false
        stopCatalog()
        catalogReview = false
        resetReview = false
        archiveAction = null
        includeHistory = false
        catalogOpen = false
        catalog = emptyList()
        catalogStatus = null
        clearReview()
        clearKey()
        stopTurn()
        super.onStop()
    }
    override fun onDestroy() {
        clearKey()
        stopTurn()
        worker.shutdownNow()
        stopper.shutdown()
        super.onDestroy()
    }

    private fun clearReview() { pending = null; reviewedPrompt = "" }

    private fun clearKey() {
        sessionKey.close()
        sessionKeyReady = false
        apiKey = TextFieldState()
        rememberKeyReview = false
    }

    private fun rememberKey() {
        rememberKeyReview = false
        if (!foreground || catalogLoading || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        try {
            val entered = apiKey.text
            sessionKey.remember(CharArray(entered.length) { entered[it] })
            sessionKeyReady = sessionKey.configured()
            failure = null
        } catch (_: RuntimeException) {
            failure = "Check the OpenRouter key format."
        } finally {
            apiKey = TextFieldState()
        }
    }

    private fun requestKey(): EphemeralOpenRouterCredential {
        check(foreground)
        if (sessionKeyReady) return sessionKey.lease()
        val entered = apiKey.text
        return try {
            EphemeralOpenRouterCredential(CharArray(entered.length) { entered[it] })
        } finally { apiKey = TextFieldState() }
    }

    private fun stopCatalog() {
        val old = catalogCall
        catalogCall = null
        catalogLoading = false
        if (old != null) { old.cancel(); stopper.execute { old.close() } }
    }

    private fun fetchCatalog() {
        if (!foreground || archiveBusy || catalogLoading || shown.phase == LocalTurnController.Phase.RUNNING) return
        catalogReview = false
        try {
            val oneUse = requestKey()
            val call = OpenRouterCatalogCall(oneUse)
            catalogCall = call
            catalogLoading = true
            catalog = emptyList()
            catalogStatus = null
            worker.execute {
                val result = try { call.fetch() } catch (_: Exception) { null }
                runOnUiThread {
                    if (foreground && catalogCall === call) {
                        catalogCall = null
                        catalogLoading = false
                        if (result == null) {
                            clearKey()
                            catalogStatus = "Catalog unavailable. Enter the key to retry."
                        }
                        else {
                            catalog = result
                            catalogOpen = true
                            catalogStatus = if (result.isEmpty()) "No compatible catalog entries." else "Catalog loaded."
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            apiKey = TextFieldState()
            stopCatalog()
            clearKey()
            catalogStatus = "Check the OpenRouter key format."
        }
    }
    private fun refreshArchive() {
        try {
            archiveRevision = archive.revision()
            archiveReady = true
        } catch (_: Exception) {
            archiveReady = false
            archiveStatus = "Saved conversation storage unavailable. Do not retry until reviewed."
        }
    }

    private fun manageArchive(action: String) {
        archiveAction = null
        if (!foreground || archiveBusy || !archiveReady || catalogLoading ||
            session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        refreshTurn()
        val expected = archiveRevision
        val snapshot = history
        if (action == "save" && (historyFull || snapshot.exchanges().isEmpty())) return
        if (action != "save" && expected == null) return
        archiveBusy = true
        archiveStatus = null
        try {
            worker.execute {
                var restored: OpenRouterHistory? = null
                var message = ""
                try {
                    when (action) {
                        "save" -> { archive.save(snapshot, expected); message = "Encrypted conversation saved." }
                        "load" -> { restored = archive.load(expected); message = "Saved conversation opened locally." }
                        "remove" -> { archive.remove(expected); message = "Saved conversation removed from this device." }
                        else -> error("Invalid archive action")
                    }
                } catch (_: Exception) {
                    message = "Saved conversation operation failed. No automatic retry."
                }
                runOnUiThread {
                    archiveBusy = false
                    refreshArchive()
                    if (foreground) {
                        if (restored != null) {
                            resetConversation()
                            history = restored!!
                            includeHistory = false
                        }
                        if (archiveReady) archiveStatus = message
                    }
                }
            }
        } catch (_: RuntimeException) {
            archiveBusy = false
            archiveStatus = "Saved conversation operation could not start."
        }
    }

    private fun refreshTurn() {
        shown = session.snapshot()
        if (shown.phase == LocalTurnController.Phase.FAILED &&
            shown.failure == LocalTurnController.Failure.AUTHORIZATION_REJECTED &&
            shown.id > rejectedKeyTurnId) {
            rejectedKeyTurnId = shown.id
            clearKey()
        }
        if (shown.phase == LocalTurnController.Phase.COMPLETE && shown.id > recordedId) {
            recordedId = shown.id
            try {
                history = history.appendNext(shown)
            } catch (_: IllegalArgumentException) {
                // Never silently drop a completed exchange or send a truncated history.
                historyFull = true
            }
        }
    }

    private fun resetConversation() {
        if (session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        clearReview()
        session.clear()
        shown = session.snapshot()
        history = OpenRouterHistory.empty()
        historyFull = false
        includeHistory = false
        recordedId = shown.id
        prompt = ""
        failure = null
        resetReview = false
    }

    private fun stopTurn() {
        session.cancel(session.snapshot().id)
        lease?.close()
        lease = null
        refreshTurn()
    }

    private fun approve(review: OpenRouterRequest) {
        if (!foreground || archiveBusy || catalogLoading || pending !== review || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        val submitted = reviewedPrompt
        clearReview()
        try {
            review.requirePrompt(prompt)
            val oneUse = requestKey()
            lease?.close()
            lease = oneUse
            session.start(submitted, OpenRouterTurnCall(review, oneUse, worker, stopper))
            refreshTurn()
            if (shown.phase != LocalTurnController.Phase.FAILED) {
                prompt = ""
                includeHistory = false
            }
            if (shown.phase == LocalTurnController.Phase.FAILED) {
                lease?.close(); lease = null
            }
            failure = null
        } catch (_: RuntimeException) {
            lease?.close(); lease = null
            clearKey()
            failure = "Could not start. Check the reviewed request and key format."
        }
    }

    @Composable private fun AssistantMessage(message: String, completed: Boolean, modifier: Modifier = Modifier) {
        // The original bytes are kept for history and request review. Formatting is presentation only.
        if (!completed) {
            Text(message, style = MaterialTheme.typography.bodyLarge, modifier = modifier)
            return
        }
        val blocks = remember(message) { ResponseBlocks.parse(message) }
        var raw by remember(message) { mutableStateOf(false) }
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (blocks.any { it.kind != ResponseBlocks.Kind.TEXT }) {
                TextButton(onClick = { raw = !raw }, modifier = Modifier.testTag("connected-response-source")) {
                    Text(if (raw) "Formatted response" else "Original text")
                }
            }
            SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (raw) Text(message, style = MaterialTheme.typography.bodyLarge)
                    else blocks.forEach { block ->
                        when (block.kind) {
                            ResponseBlocks.Kind.HEADING -> Text(block.text,
                                style = if (block.level <= 2) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
                            ResponseBlocks.Kind.LIST -> Text(block.text, style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(start = 8.dp))
                            ResponseBlocks.Kind.CODE -> Surface(shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(block.language.ifEmpty { "Code" }, style = MaterialTheme.typography.labelMedium)
                                    Text(block.text, fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.bodyMedium, softWrap = false,
                                        modifier = Modifier.horizontalScroll(rememberScrollState()))
                                }
                            }
                            else -> Text(block.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }

    @Composable private fun UserMessage(message: String) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth(0.88f)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("You", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer)
                    Text(message, style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
        }
    }

    @Composable private fun Chat() {
        var model by remember { mutableStateOf("") }
        var provider by remember { mutableStateOf("") }
        var tokens by remember { mutableStateOf("512") }
        var settingsOpen by remember { mutableStateOf(false) }
        var archiveOpen by remember { mutableStateOf(false) }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val running = shown.phase == LocalTurnController.Phase.RUNNING

        LaunchedEffect(shown.id, shown.phase) {
            while (shown.phase == LocalTurnController.Phase.RUNNING) {
                delay(100)
                refreshTurn()
            }
            if (shown.phase != LocalTurnController.Phase.RUNNING) {
                lease?.close(); lease = null
            }
        }
        fun closeSettings() {
            focus.clearFocus()
            keyboard?.hide()
            settingsOpen = false
        }
        BackHandler {
            if (settingsOpen) closeSettings()
            else { clearReview(); clearKey(); stopTurn(); finish() }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    if (settingsOpen) closeSettings()
                    else { clearReview(); clearKey(); stopTurn(); finish() }
                }) { Text("Back") }
                Column(Modifier.weight(1f)) {
                    Text(if (settingsOpen) "Configuration" else "OpenRouter",
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Personal test session", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { if (settingsOpen) closeSettings() else settingsOpen = true },
                    enabled = !running, modifier = Modifier.testTag("connected-settings-toggle")) {
                    Text(if (settingsOpen) "Done" else "Model & key")
                }
            }
            Text("Development candidate · Synthetic prompts only", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val configScroll = rememberScrollState()
            val conversationScroll = rememberScrollState()
            val transcriptFollow = remember { mutableStateOf(true) }
            // Follow a new response only while the reader is already near the bottom.
            LaunchedEffect(shown.id) { transcriptFollow.value = true }
            LaunchedEffect(conversationScroll.isScrollInProgress) {
                if (!settingsOpen && conversationScroll.isScrollInProgress)
                    transcriptFollow.value = conversationScroll.maxValue - conversationScroll.value <= 64
            }
            LaunchedEffect(shown.id, shown.reply, shown.phase, settingsOpen) {
                if (!settingsOpen && shown.phase != LocalTurnController.Phase.IDLE && transcriptFollow.value) {
                    kotlinx.coroutines.yield()
                    conversationScroll.scrollTo(conversationScroll.maxValue)
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth()
                .verticalScroll(if (settingsOpen) configScroll else conversationScroll),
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
                    if (sessionKeyReady) {
                        Text("Session key ready", style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.testTag("connected-session-key-ready"))
                        TextButton(enabled = !running && !catalogLoading, onClick = { clearKey() },
                            modifier = Modifier.testTag("connected-clear-session-key")) { Text("Clear session key") }
                    } else {
                        OutlinedSecureTextField(state = apiKey, label = { Text("OpenRouter API key") },
                            enabled = !running && !catalogLoading, textObfuscationMode = TextObfuscationMode.Hidden,
                            inputTransformation = InputTransformation.maxLengthReject(512),
                            modifier = Modifier.fillMaxWidth().testTag("connected-key"))
                        TextButton(enabled = foreground && !running && !catalogLoading && apiKey.text.isNotBlank(),
                            onClick = { focus.clearFocus(); keyboard?.hide(); rememberKeyReview = true },
                            modifier = Modifier.testTag("connected-remember-session-key")) { Text("Keep key for this session") }
                    }
                    Text("Keys are never saved to disk. A session key is optional and cleared when leaving or backgrounding this screen. Otherwise the key is used once. Your keyboard may access entered text.",
                        style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = foreground && !archiveBusy && !running && !catalogLoading && (sessionKeyReady || apiKey.text.isNotBlank()),
                            onClick = { focus.clearFocus(); keyboard?.hide(); catalogReview = true },
                            modifier = Modifier.testTag("connected-catalog-load")) { Text("Load model catalog") }
                        if (catalogLoading) TextButton(onClick = { stopCatalog(); catalogStatus = "Catalog stopped." }) { Text("Cancel") }
                        else if (catalog.isNotEmpty()) TextButton(onClick = { catalogOpen = true }) { Text("Browse models") }
                    }
                    if (catalogLoading) Text("Loading model catalog…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    catalogStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Text("Configuration is local to this session. Nothing is sent until you approve a request.",
                        style = MaterialTheme.typography.bodySmall)
                } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (archiveRevision != null) "Saved chat on device" else "Local chat storage",
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { archiveOpen = !archiveOpen },
                        modifier = Modifier.testTag("connected-archive-toggle")) {
                        Text(if (archiveOpen) "Hide" else "Manage")
                    }
                }
                if (archiveOpen) {
                    Text(when {
                        archiveBusy -> "Working locally…"
                        !archiveReady -> "Storage unavailable"
                        archiveRevision != null -> "One encrypted transcript on this device"
                        else -> "No saved transcript"
                    }, style = MaterialTheme.typography.bodySmall)
                    val canArchive = foreground && archiveReady && !archiveBusy && !running && !catalogLoading
                    TextButton(enabled = canArchive && history.exchanges().isNotEmpty() && !historyFull,
                        onClick = { archiveAction = "save" },
                        modifier = Modifier.testTag("connected-archive-save")) {
                        Text(if (archiveRevision == null) "Save completed conversation" else "Replace saved conversation")
                    }
                    if (archiveRevision != null) {
                        TextButton(enabled = canArchive, onClick = { archiveAction = "load" },
                            modifier = Modifier.testTag("connected-archive-load")) { Text("Open saved conversation") }
                        TextButton(enabled = canArchive, onClick = { archiveAction = "remove" }) { Text("Remove saved conversation") }
                    }
                    archiveStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                }
                if (history.exchanges().isNotEmpty() || historyFull || shown.phase != LocalTurnController.Phase.IDLE) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Session history · ${history.exchanges().size} completed", modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium)
                        TextButton(enabled = !archiveBusy && !running && !catalogLoading, onClick = { resetReview = true },
                            modifier = Modifier.testTag("connected-new-conversation")) { Text("New chat") }
                    }
                    if (historyFull) Text("History limit reached. Start a new chat to continue.",
                        color = MaterialTheme.colorScheme.error)
                    val earlier = if (shown.phase == LocalTurnController.Phase.COMPLETE &&
                        shown.id == recordedId && !historyFull) history.exchanges().dropLast(1)
                        else history.exchanges()
                    earlier.forEach { exchange ->
                        UserMessage(exchange.prompt)
                        Text("OpenRouter", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        AssistantMessage(exchange.reply, completed = true)
                    }
                }
                if (shown.phase == LocalTurnController.Phase.IDLE && history.exchanges().isEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Start a test conversation", style = MaterialTheme.typography.headlineMedium,
                            textAlign = TextAlign.Center, modifier = Modifier.testTag("connected-welcome"))
                        Text("Choose a model and enter your API key. Your message stays on this device until you review and approve it.",
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (shown.phase != LocalTurnController.Phase.IDLE) {
                    UserMessage(shown.prompt)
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
                            LocalTurnController.Failure.REPLY_LIMIT -> "Output limit reached. Reply is incomplete."
                            else -> "Request failed. Any partial reply is incomplete."
                        }
                        else -> ""
                    }, style = MaterialTheme.typography.labelMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    if (shown.reply.isNotEmpty()) AssistantMessage(shown.reply,
                        completed = shown.phase == LocalTurnController.Phase.COMPLETE,
                        modifier = Modifier.testTag("connected-reply"))
                }
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
            if (!settingsOpen) Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextField(prompt, { if (it.length <= OpenRouterRequest.MAX_PROMPT_BYTES) prompt = it },
                        placeholder = { Text("Write a synthetic test message…") }, enabled = !running && !archiveBusy,
                        minLines = 1, maxLines = 4, modifier = Modifier.fillMaxWidth().testTag("connected-prompt"),
                        colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent))
                    if (catalogLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Loading catalog…", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                            TextButton(onClick = { stopCatalog(); catalogStatus = "Catalog stopped." }) { Text("Cancel") }
                        }
                    }
                    if (history.exchanges().isNotEmpty() && !historyFull) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeHistory, enabled = !running,
                                onCheckedChange = { includeHistory = it },
                                modifier = Modifier.testTag("connected-include-history"))
                            Text("Include ${history.exchanges().size} earlier completed exchanges",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val keyReady = sessionKeyReady || apiKey.text.isNotBlank()
                        val configured = model.isNotBlank() && provider.isNotBlank() && keyReady
                        Column(Modifier.weight(1f)) {
                            Text(if (model.isBlank()) "No model selected" else model,
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (!keyReady) "API key required" else if (provider.isBlank()) "Provider required" else "Review required",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!configured && !running) TextButton(onClick = { settingsOpen = true },
                            modifier = Modifier.testTag("connected-configure")) { Text("Setup") }
                        if (running) Button(onClick = { stopTurn() }) { Text("Stop") }
                        else Button(enabled = foreground && !archiveBusy && !catalogLoading && !historyFull && configured && prompt.isNotBlank(), onClick = {
                            focus.clearFocus(); keyboard?.hide()
                            failure = null
                            try {
                                // Preparing a review does not acquire credentials or transmit anything.
                                refreshTurn()
                                check(!historyFull)
                                val request = OpenRouterRequest.approvedWithHistory(model, provider,
                                    tokens.toIntOrNull() ?: 0, prompt,
                                    if (includeHistory) history else OpenRouterHistory.empty(), true)
                                reviewedPrompt = prompt
                                pending = request
                            } catch (_: RuntimeException) {
                                failure = "Check the model, provider, output limit and total reviewed context."
                            }
                        }, modifier = Modifier.testTag("connected-review")) { Text("Review") }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
        }
        archiveAction?.let { action ->
            AlertDialog(onDismissRequest = { archiveAction = null },
                title = { Text(when (action) {
                    "save" -> if (archiveRevision == null) "Save conversation?" else "Replace saved conversation?"
                    "load" -> "Open saved conversation?"
                    else -> "Remove saved conversation?"
                }) },
                text = { Text(when (action) {
                    "save" -> "Encrypt only completed synthetic test exchanges on this device. No API key or draft is saved by this action. One slot only; replacing it overwrites the prior transcript. Never put secrets in messages."
                    "load" -> "Replace this unsaved in-memory conversation and draft with the saved transcript. Nothing is transmitted. Including restored messages in a future request still needs review."
                    else -> "Remove this local encrypted transcript and its storage key. This does not delete anything from OpenRouter or guarantee forensic erasure."
                }) },
                confirmButton = { TextButton(enabled = foreground && !archiveBusy, onClick = { manageArchive(action) }) {
                    Text(when (action) { "save" -> "Save locally"; "load" -> "Open locally"; else -> "Remove locally" })
                } },
                dismissButton = { TextButton(onClick = { archiveAction = null }) { Text("Cancel") } })
        }
        if (rememberKeyReview) AlertDialog(onDismissRequest = { rememberKeyReview = false },
            title = { Text("Keep key for this session?") },
            text = { Text("Keep a key in this screen's memory until you clear it, leave, or background the app. Each catalog or message request still needs approval. Nothing is saved or sent by keeping the key.") },
            confirmButton = { TextButton(enabled = foreground, onClick = { rememberKey() }) { Text("Keep in memory") } },
            dismissButton = { TextButton(onClick = { rememberKeyReview = false }) { Text("Cancel") } })
        if (resetReview) AlertDialog(onDismissRequest = { resetReview = false },
            title = { Text("Start a new chat?") },
            text = { Text("Clear this unsaved test conversation and its draft from the session. This does not delete anything from OpenRouter.") },
            confirmButton = { TextButton(onClick = { resetConversation() }) { Text("New chat") } },
            dismissButton = { TextButton(onClick = { resetReview = false }) { Text("Cancel") } })
        if (catalogReview) AlertDialog(onDismissRequest = { catalogReview = false },
            title = { Text("Load OpenRouter model catalog?") },
            text = { Text("Use a disposable copy of your API key to request model metadata from openrouter.ai. No message, project context or inference request is sent. A key entered for one use is cleared; an explicitly retained session key stays in memory.") },
            confirmButton = { TextButton(onClick = { fetchCatalog() }) { Text("Load catalog") } },
            dismissButton = { TextButton(onClick = { catalogReview = false }) { Text("Cancel") } })
        if (catalogOpen) {
            var query by remember { mutableStateOf("") }
            val filtered = remember(catalog, query) { catalog.filter { it.id.contains(query.trim(), ignoreCase = true) } }
            AlertDialog(onDismissRequest = { catalogOpen = false },
                title = { Text("Choose a model") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(query, { if (it.length <= 128) query = it },
                            label = { Text("Search model IDs") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        Text("Catalog metadata only · Provider and pricing must be verified before sending.",
                            style = MaterialTheme.typography.bodySmall)
                        Text("${filtered.size} matching models", style = MaterialTheme.typography.labelMedium)
                        LazyColumn(Modifier.heightIn(max = 320.dp)) {
                            items(filtered, key = { it.id }) { entry ->
                                TextButton(onClick = {
                                    model = entry.id
                                    provider = ""
                                    catalogOpen = false
                                }, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.fillMaxWidth()) {
                                        Text(entry.id, style = MaterialTheme.typography.bodyMedium)
                                        Text("${entry.context} context · $/M input: ${entry.promptPerMillion ?: "unknown"} · output: ${entry.completionPerMillion ?: "unknown"}",
                                            style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }, confirmButton = { TextButton(onClick = { catalogOpen = false }) { Text("Close") } })
        }
        pending?.let { review ->
            var chargeAccepted by remember(review) { mutableStateOf(false) }
            AlertDialog(onDismissRequest = { clearReview() },
                title = { Text("Review external request") },
                text = {
                    Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Destination: openrouter.ai")
                        Text(if (sessionKeyReady) "Credential: retained session key (one-use copy)" else "Credential: one-use key")
                        Text("Model: " + review.model)
                        Text("Provider: " + review.provider)
                        Text("Output limit: " + review.maxTokens)
                        Text("Zero-retention routing requested; upstream policy is not independently verified. No fallback.")
                        if (review.history.exchanges().isNotEmpty()) {
                            Text("Earlier completed exchanges to resend", style = MaterialTheme.typography.titleSmall)
                            review.history.exchanges().forEach { exchange ->
                                Text("You: " + exchange.prompt)
                                Text("Assistant: " + exchange.reply)
                                HorizontalDivider()
                            }
                        } else Text("No earlier messages included.")
                        Text("New message", style = MaterialTheme.typography.titleSmall)
                        Text(reviewedPrompt)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = chargeAccepted, onCheckedChange = { chargeAccepted = it })
                            Text("I authorize all displayed synthetic messages and accept that my OpenRouter account may be charged.")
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
