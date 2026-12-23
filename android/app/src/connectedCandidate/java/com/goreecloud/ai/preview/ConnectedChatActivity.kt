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
import androidx.compose.ui.semantics.contentDescription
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

/** Separate-package development chat. The key is the only required setup; routing is automatic by default. */
class ConnectedChatActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val stopper = Executors.newSingleThreadScheduledExecutor()
    private val session = LocalTurnSession()
    private var lease: EphemeralOpenRouterCredential? = null
    private val sessionKey = ForegroundOpenRouterCredential()
    private var sessionKeyReady by mutableStateOf(false)
    private val vault by lazy { OpenRouterKeyVault.live(applicationContext) }
    // True or false once read; null when the stored key cannot be read on this device.
    private var savedKey by mutableStateOf<Boolean?>(false)
    private var removeKeyReview by mutableStateOf(false)
    private var automatic by mutableStateOf(true)
    private var turnCall: OpenRouterTurnCall? = null
    private var answeredBy by mutableStateOf<String?>(null)
    // False when the newest reply could not be added to this chat; it stays visible until the next one.
    private var replyKept by mutableStateOf(true)
    private var apiKey by mutableStateOf(TextFieldState())
    private var foreground by mutableStateOf(false)
    private var pending by mutableStateOf<OpenRouterRequest?>(null)
    private var prompt by mutableStateOf("")
    private var reviewedPrompt by mutableStateOf("")
    private var shown by mutableStateOf(session.snapshot())
    private var failure by mutableStateOf<String?>(null)
    private var history by mutableStateOf(OpenRouterHistory.empty())
    private var historyFull by mutableStateOf(false)
    private val library by lazy { ChatLibrary(applicationContext) }
    // Separate from the network worker and never interrupted, so a queued save always finishes.
    private val disk = Executors.newSingleThreadExecutor()
    private var diskBusy by mutableStateOf(false)
    private var chats by mutableStateOf<List<ChatLibrary.Summary>>(emptyList())
    private var unreadableChats by mutableIntStateOf(0)
    private var libraryStatus by mutableStateOf<String?>(null)
    private var chatId by mutableStateOf<String?>(null)
    private var chatTitle by mutableStateOf("")
    private var savedCount by mutableIntStateOf(0)
    private var openedChats by mutableIntStateOf(0)
    private var saveChats by mutableStateOf(true)
    private var chatsOpen by mutableStateOf(false)
    private var renaming by mutableStateOf<ChatLibrary.Summary?>(null)
    private var deleting by mutableStateOf<ChatLibrary.Summary?>(null)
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
        saveChats = preferences().getBoolean("save_chats", true)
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
        refreshSavedKey()
        refreshChats()
    }
    override fun onStop() {
        foreground = false
        stopCatalog()
        catalogReview = false
        resetReview = false
        removeKeyReview = false
        renaming = null
        deleting = null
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
        disk.shutdown()
        stopper.shutdown()
        super.onDestroy()
    }

    private fun clearReview() { pending = null; reviewedPrompt = "" }

    private fun clearKey() {
        sessionKey.close()
        sessionKeyReady = false
        apiKey = TextFieldState()
    }

    private fun refreshSavedKey() {
        savedKey = try { vault.configured(0) } catch (_: RuntimeException) { null }
    }

    private fun saveKey() {
        if (!foreground || catalogLoading || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        val entered = apiKey.text.trim()
        val owned = CharArray(entered.length) { entered[it] }
        apiKey = TextFieldState()
        failure = null
        try {
            EphemeralOpenRouterCredential.validate(owned)
        } catch (_: RuntimeException) {
            owned.fill('\u0000')
            failure = "That is not an OpenRouter key. Keys start with sk-or-v1-."
            return
        }
        val bytes = ByteArray(owned.size) { owned[it].code.toByte() }
        try {
            vault.save(0, bytes)
            owned.fill('\u0000')
            sessionKey.close()
            savedKey = true
        } catch (_: RuntimeException) {
            // Never fall back to weaker storage. The key stays in memory until this screen closes.
            sessionKey.remember(owned)
            failure = "Secure storage is unavailable, so this key works only until you leave this screen."
        } finally {
            bytes.fill(0)
            sessionKeyReady = sessionKey.configured()
        }
    }

    private fun removeKey() {
        removeKeyReview = false
        clearKey()
        try {
            vault.remove(0)
            failure = null
        } catch (_: RuntimeException) {
            failure = "The saved key could not be removed. Clear this app's storage in Android settings."
        }
        refreshSavedKey()
    }

    private fun requestKey(): EphemeralOpenRouterCredential {
        check(foreground)
        if (sessionKeyReady) return sessionKey.lease()
        if (savedKey == true) return EphemeralOpenRouterCredential(vault.open(0))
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
        if (!foreground || diskBusy || catalogLoading || shown.phase == LocalTurnController.Phase.RUNNING) return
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
                            catalogStatus = "Catalog unavailable. Try again."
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
    private fun preferences() = getSharedPreferences("gcai.connected.settings", MODE_PRIVATE)

    private fun changeSaving(enabled: Boolean) {
        saveChats = enabled
        preferences().edit().putBoolean("save_chats", enabled).apply()
        if (enabled) persistChat()
    }

    private fun onDisk(task: () -> Unit) {
        try { disk.execute(task) } catch (_: java.util.concurrent.RejectedExecutionException) { diskBusy = false }
    }

    private fun refreshChats() = onDisk {
        var status: String? = null
        try { library.importSingle(OpenRouterArchiveStore(applicationContext), System.currentTimeMillis()) }
        catch (_: Exception) { status = "The chat saved by an earlier version could not be moved here. It was left unchanged." }
        val listing = try { library.list() } catch (_: Exception) { null }
        runOnUiThread {
            if (listing == null) libraryStatus = "Saved chats are unavailable right now."
            else {
                chats = listing.chats
                unreadableChats = listing.unreadable
                libraryStatus = status
            }
        }
    }

    private fun showSummary(summary: ChatLibrary.Summary) {
        chats = (chats.filter { it.id != summary.id } + summary).sortedByDescending { it.updatedAt }
    }

    /** Runs after every completed reply. Failed, stopped and partial replies are never saved. */
    private fun persistChat() {
        if (!saveChats || history.exchanges().isEmpty()) return
        val id = chatId ?: ChatLibrary.newId().also { chatId = it }
        if (chatTitle.isEmpty()) chatTitle = ChatLibrary.title(history.exchanges().first().prompt)
        val title = chatTitle
        val snapshot = history
        onDisk {
            var saved: ChatLibrary.Summary? = null
            var problem: String? = null
            try { saved = library.save(id, title, System.currentTimeMillis(), snapshot) }
            catch (_: ChatLibrary.FullException) {
                problem = "Chat storage is full, so this chat is not saved. Delete an older chat to make room."
            } catch (_: Exception) {
                problem = "This chat could not be saved on this phone. It stays here until you leave."
            }
            runOnUiThread {
                saved?.let { showSummary(it); if (chatId == id) savedCount = snapshot.exchanges().size }
                libraryStatus = problem
            }
        }
    }

    private fun idle() = foreground && !diskBusy && !catalogLoading &&
        session.snapshot().phase != LocalTurnController.Phase.RUNNING

    private fun openChat(chat: ChatLibrary.Summary) {
        if (!idle()) return
        diskBusy = true
        onDisk {
            val loaded = try { library.load(chat.id) } catch (_: Exception) { null }
            runOnUiThread {
                diskBusy = false
                if (loaded == null) libraryStatus = "That chat could not be opened. It was left unchanged."
                else {
                    val draft = prompt
                    resetConversation()
                    prompt = draft
                    history = loaded
                    historyFull = loaded.full()
                    chatId = chat.id
                    chatTitle = chat.title
                    savedCount = loaded.exchanges().size
                    libraryStatus = null
                    openedChats++
                    chatsOpen = false
                }
            }
        }
    }

    private fun renameChat(chat: ChatLibrary.Summary, title: String) {
        renaming = null
        if (!idle()) return
        diskBusy = true
        onDisk {
            val renamed = try { library.rename(chat.id, title) } catch (_: Exception) { null }
            runOnUiThread {
                diskBusy = false
                if (renamed == null) libraryStatus = "That name could not be used."
                else {
                    showSummary(renamed)
                    if (chatId == renamed.id) chatTitle = renamed.title
                    libraryStatus = null
                }
            }
        }
    }

    private fun deleteChat(chat: ChatLibrary.Summary) {
        deleting = null
        if (!idle()) return
        diskBusy = true
        onDisk {
            val removed = try { library.remove(chat.id); true } catch (_: Exception) { false }
            runOnUiThread {
                diskBusy = false
                if (!removed) libraryStatus = "That chat could not be deleted."
                else {
                    chats = chats.filter { it.id != chat.id }
                    if (chatId == chat.id) resetConversation()
                    libraryStatus = null
                }
            }
        }
    }

    private fun newChat() {
        if (!idle()) return
        chatsOpen = false
        if (savedCount < history.exchanges().size) { resetReview = true; return }
        val draft = prompt
        resetConversation()
        prompt = draft
    }

    private fun refreshTurn() {
        shown = session.snapshot()
        answeredBy = turnCall?.answeredModel()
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
                replyKept = true
                persistChat()
            } catch (_: IllegalArgumentException) {
                replyKept = false
            }
            historyFull = history.full()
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
        replyKept = true
        chatId = null
        chatTitle = ""
        savedCount = 0
        turnCall = null
        answeredBy = null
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
        if (!foreground || diskBusy || catalogLoading || pending !== review || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        val submitted = reviewedPrompt
        clearReview()
        try {
            review.requirePrompt(prompt)
            val oneUse = requestKey()
            lease?.close()
            lease = oneUse
            val turn = OpenRouterTurnCall(review, oneUse, worker, stopper)
            turnCall = turn
            session.start(submitted, turn)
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
            failure = "Could not send. Check your key in Settings."
        }
    }

    /** One tap. The key setup screen already stated where messages go, who pays and the price limit. */
    private fun sendAutomatic() {
        if (!foreground || diskBusy || catalogLoading ||
            session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        refreshTurn()
        failure = null
        try {
            val request = OpenRouterRequest.automatic(prompt, history.recentFor(prompt), true)
            reviewedPrompt = prompt
            pending = request
            approve(request)
        } catch (_: RuntimeException) {
            clearReview()
            failure = "That message is empty, too long, or has unsupported characters."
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

    @Composable private fun Chats() {
        Button(onClick = { newChat() }, enabled = !diskBusy, modifier = Modifier.fillMaxWidth().testTag("connected-new-chat")) { Text("New chat") }
        libraryStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        if (unreadableChats > 0) Text("$unreadableChats saved chat file(s) cannot be read on this phone. They were left unchanged.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (chats.isEmpty()) Text(if (saveChats) "No saved chats yet. Finished replies are saved here automatically."
            else "Saving is off. You can turn it on in Settings.", style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("connected-no-chats"))
        chats.forEach { chat ->
            key(chat.id) {
                Surface(onClick = { openChat(chat) }, enabled = !diskBusy, shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(chat.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text((if (chat.id == chatId) "Open now · " else "") + android.text.format.DateUtils.getRelativeTimeSpanString(chat.updatedAt),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(enabled = !diskBusy, onClick = { renaming = chat },
                        modifier = Modifier.semantics { contentDescription = "Rename " + chat.title }) { Text("Rename") }
                    TextButton(enabled = !diskBusy, onClick = { deleting = chat },
                        modifier = Modifier.semantics { contentDescription = "Delete " + chat.title }) { Text("Delete") }
                }
            }
        }
    }

    @Composable private fun KeySetup() {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        Column(Modifier.fillMaxWidth().padding(top = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Enter your OpenRouter key", style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.testTag("connected-key-setup"))
            Text("This is the only setup. The model and settings are chosen for you.",
                style = MaterialTheme.typography.bodyLarge)
            if (savedKey == null) {
                Text("The saved key cannot be read on this phone. Remove it, then enter it again.",
                    color = MaterialTheme.colorScheme.error)
                Button(onClick = { removeKey() }, modifier = Modifier.testTag("connected-reset-key")) { Text("Remove unreadable key") }
            } else {
                OutlinedSecureTextField(state = apiKey, label = { Text("OpenRouter API key") },
                    textObfuscationMode = TextObfuscationMode.Hidden,
                    inputTransformation = InputTransformation.maxLengthReject(512),
                    modifier = Modifier.fillMaxWidth().testTag("connected-key"))
                Button(enabled = foreground && apiKey.text.isNotBlank(),
                    onClick = { focus.clearFocus(); keyboard?.hide(); saveKey() },
                    modifier = Modifier.fillMaxWidth().testTag("connected-save-key")) { Text("Save key and start") }
            }
            Text("Your key and finished chats are encrypted on this phone. When you tap Send, your message and recent messages in this chat go to OpenRouter and the model it picks. " +
                "Your OpenRouter account pays, at no more than $" + OpenRouterRequest.MAX_INPUT_PRICE + " per million input tokens and $" +
                OpenRouterRequest.MAX_OUTPUT_PRICE + " per million output tokens. Only providers listed as zero data retention are requested.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    @Composable private fun Chat() {
        var model by remember { mutableStateOf("") }
        var provider by remember { mutableStateOf("") }
        var tokens by remember { mutableStateOf("512") }
        var settingsOpen by remember { mutableStateOf(false) }
        var visibleCount by remember(openedChats) { mutableIntStateOf(20) }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val running = shown.phase == LocalTurnController.Phase.RUNNING
        val keyReady = sessionKeyReady || savedKey == true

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
            else if (chatsOpen) chatsOpen = false
            else { clearReview(); clearKey(); stopTurn(); finish() }
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (keyReady && !settingsOpen && !chatsOpen) TextButton(enabled = !running && !diskBusy,
                    onClick = { focus.clearFocus(); keyboard?.hide(); chatsOpen = true },
                    modifier = Modifier.testTag("connected-chats-toggle")) { Text("Chats") }
                else TextButton(onClick = {
                    if (settingsOpen) closeSettings()
                    else if (chatsOpen) chatsOpen = false
                    else { clearReview(); clearKey(); stopTurn(); finish() }
                }) { Text("Back") }
                Column(Modifier.weight(1f)) {
                    Text(if (settingsOpen) "Settings" else if (chatsOpen) "Chats" else chatTitle.ifEmpty { "GoreeCloud AI" },
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (automatic) "Automatic model" else "Manual model", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!chatsOpen) TextButton(onClick = { if (settingsOpen) closeSettings() else settingsOpen = true },
                    enabled = !running, modifier = Modifier.testTag("connected-settings-toggle")) {
                    Text(if (settingsOpen) "Done" else "Settings")
                }
            }
            Text("Development build · Avoid private or family information", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            val configScroll = rememberScrollState()
            val conversationScroll = rememberScrollState()
            val chatsScroll = rememberScrollState()
            LaunchedEffect(openedChats) {
                if (openedChats > 0) { delay(80); conversationScroll.scrollTo(conversationScroll.maxValue) }
            }
            val transcriptFollow = remember { mutableStateOf(true) }
            // Follow a new response only while the reader is already near the bottom.
            LaunchedEffect(shown.id) { transcriptFollow.value = true }
            LaunchedEffect(conversationScroll.isScrollInProgress) {
                if (!settingsOpen && !chatsOpen && conversationScroll.isScrollInProgress)
                    transcriptFollow.value = conversationScroll.maxValue - conversationScroll.value <= 64
            }
            LaunchedEffect(shown.id, shown.reply, shown.phase, settingsOpen) {
                if (!settingsOpen && !chatsOpen && shown.phase != LocalTurnController.Phase.IDLE && transcriptFollow.value) {
                    kotlinx.coroutines.yield()
                    conversationScroll.scrollTo(conversationScroll.maxValue)
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth()
                .verticalScroll(if (settingsOpen) configScroll else if (chatsOpen) chatsScroll else conversationScroll),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (settingsOpen) {
                    Text("OpenRouter key", style = MaterialTheme.typography.titleMedium)
                    if (keyReady) {
                        Text(if (savedKey == true) "Saved and encrypted on this phone" else "In memory until you leave this screen",
                            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("connected-key-ready"))
                        TextButton(enabled = !running && !catalogLoading, onClick = { removeKeyReview = true },
                            modifier = Modifier.testTag("connected-remove-key")) { Text("Remove key") }
                    } else Text("No key saved. Tap Done to add one.", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Save chats", style = MaterialTheme.typography.titleMedium)
                            Text("Encrypted on this phone only, with no backup or sync. Turning this off keeps chats already saved.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = saveChats, enabled = !running, onCheckedChange = { changeSaving(it) },
                            modifier = Modifier.testTag("connected-save-chats"))
                    }
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Automatic model", style = MaterialTheme.typography.titleMedium)
                            Text("OpenRouter picks a low-cost model for each message.", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = automatic, enabled = !running, onCheckedChange = { automatic = it },
                            modifier = Modifier.testTag("connected-automatic"))
                    }
                    if (!automatic) {
                    Text("Use exact OpenRouter identifiers. Every manual message is reviewed before sending.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(model, { if (it.length <= 128) model = it }, label = { Text("Model ID") },
                        singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth().testTag("connected-model"))
                    OutlinedTextField(provider, { if (it.length <= 80) provider = it }, label = { Text("Provider slug") },
                        singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth().testTag("connected-provider"))
                    OutlinedTextField(tokens, { if (it.length <= 4 && it.all(Char::isDigit)) tokens = it },
                        label = { Text("Maximum output tokens (1–4096)") }, singleLine = true, enabled = !running,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("connected-token-limit"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = foreground && !diskBusy && !running && !catalogLoading && keyReady,
                            onClick = { focus.clearFocus(); keyboard?.hide(); catalogReview = true },
                            modifier = Modifier.testTag("connected-catalog-load")) { Text("Load model catalog") }
                        if (catalogLoading) TextButton(onClick = { stopCatalog(); catalogStatus = "Catalog stopped." }) { Text("Cancel") }
                        else if (catalog.isNotEmpty()) TextButton(onClick = { catalogOpen = true }) { Text("Browse models") }
                    }
                    if (catalogLoading) Text("Loading model catalog…", modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    catalogStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                } else if (chatsOpen) {
                    Chats()
                } else if (!keyReady) {
                    KeySetup()
                } else {
                libraryStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                if (history.exchanges().isNotEmpty() || historyFull || shown.phase != LocalTurnController.Phase.IDLE) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (savedCount > 0 && savedCount == history.exchanges().size) "Saved on this phone" else "Not saved",
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        TextButton(enabled = !diskBusy && !running && !catalogLoading, onClick = { newChat() },
                            modifier = Modifier.testTag("connected-new-conversation")) { Text("New chat") }
                    }
                    if (historyFull) Text("This chat is full. Start a new chat to continue.",
                        color = MaterialTheme.colorScheme.error)
                    if (!replyKept) Text("The latest reply is too long to keep in this chat. Copy it if you need it.",
                        color = MaterialTheme.colorScheme.error)
                    val finished = if (shown.phase == LocalTurnController.Phase.COMPLETE &&
                        shown.id == recordedId && replyKept) history.exchanges().dropLast(1)
                        else history.exchanges()
                    val earlier = finished.takeLast(visibleCount)
                    if (earlier.size < finished.size) TextButton(onClick = { visibleCount += 20 },
                        modifier = Modifier.testTag("connected-show-earlier")) {
                        Text("Show earlier messages (" + (finished.size - earlier.size) + ")")
                    }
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
                        Text("What can I help with?", style = MaterialTheme.typography.headlineMedium,
                            textAlign = TextAlign.Center, modifier = Modifier.testTag("connected-welcome"))
                        Text(if (automatic) "Type a message. A suitable model is chosen for each reply." else "Your message stays on this device until you review and approve it.",
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else if (shown.phase != LocalTurnController.Phase.IDLE) {
                    UserMessage(shown.prompt)
                    Text(answeredBy ?: "OpenRouter", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("connected-answered-by"))
                    Text(when (shown.phase) {
                        LocalTurnController.Phase.RUNNING -> "Generating…"
                        LocalTurnController.Phase.COMPLETE -> "Reply complete"
                        LocalTurnController.Phase.CANCELLED -> "Stopped locally · Reply may be incomplete"
                        LocalTurnController.Phase.FAILED -> when (shown.failure) {
                            LocalTurnController.Failure.AUTHORIZATION_REJECTED -> "OpenRouter refused this key or request. Check your key in Settings."
                            LocalTurnController.Failure.GATEWAY_RATE_LIMITED -> "Too many requests. Wait a moment and try again."
                            LocalTurnController.Failure.CREDITS_REQUIRED -> "Your OpenRouter account needs credits."
                            LocalTurnController.Failure.NO_ELIGIBLE_MODEL -> "No model matched the privacy and price limits. Nothing was generated."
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
            if (!settingsOpen && !chatsOpen && keyReady) Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextField(prompt, { if (it.length <= OpenRouterRequest.MAX_PROMPT_BYTES) prompt = it },
                        placeholder = { Text("Message") }, enabled = !running && !diskBusy,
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
                    if (!automatic && history.exchanges().isNotEmpty() && !historyFull) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = includeHistory, enabled = !running,
                                onCheckedChange = { includeHistory = it },
                                modifier = Modifier.testTag("connected-include-history"))
                            Text("Include ${history.recentFor(prompt).exchanges().size} recent completed exchanges",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val configured = model.isNotBlank() && provider.isNotBlank() && keyReady
                        Column(Modifier.weight(1f)) {
                            Text(if (automatic) "Automatic" else if (model.isBlank()) "No model selected" else model,
                                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (automatic) "Low cost · Zero data retention requested" else if (provider.isBlank()) "Provider required" else "Review required",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!automatic && !configured && !running) TextButton(onClick = { settingsOpen = true },
                            modifier = Modifier.testTag("connected-configure")) { Text("Setup") }
                        if (running) Button(onClick = { stopTurn() }) { Text("Stop") }
                        else if (automatic) Button(
                            enabled = foreground && !diskBusy && !catalogLoading && !historyFull && prompt.isNotBlank(),
                            onClick = { focus.clearFocus(); keyboard?.hide(); sendAutomatic() },
                            modifier = Modifier.testTag("connected-send")) { Text("Send") }
                        else Button(enabled = foreground && !diskBusy && !catalogLoading && !historyFull && configured && prompt.isNotBlank(), onClick = {
                            focus.clearFocus(); keyboard?.hide()
                            failure = null
                            try {
                                // Preparing a review does not acquire credentials or transmit anything.
                                refreshTurn()
                                check(!historyFull)
                                val request = OpenRouterRequest.approvedWithHistory(model, provider,
                                    tokens.toIntOrNull() ?: 0, prompt,
                                    if (includeHistory) history.recentFor(prompt) else OpenRouterHistory.empty(), true)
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
        renaming?.let { chat ->
            var name by remember(chat.id) { mutableStateOf(chat.title) }
            AlertDialog(onDismissRequest = { renaming = null },
                title = { Text("Rename chat") },
                text = { OutlinedTextField(name, { if (it.length <= 60) name = it }, label = { Text("Name") }, singleLine = true) },
                confirmButton = { TextButton(enabled = foreground && name.isNotBlank(), onClick = { renameChat(chat, name) }) { Text("Save name") } },
                dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
        }
        deleting?.let { chat ->
            AlertDialog(onDismissRequest = { deleting = null },
                title = { Text("Delete this chat?") },
                text = { Text("\u201c" + chat.title + "\u201d will be permanently deleted from this phone. There is no backup. This does not delete anything from OpenRouter.") },
                confirmButton = { TextButton(enabled = foreground, onClick = { deleteChat(chat) }) { Text("Delete chat") } },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
        }
        if (removeKeyReview) AlertDialog(onDismissRequest = { removeKeyReview = false },
            title = { Text("Remove key?") },
            text = { Text("This deletes the key from this phone. It does not revoke the key at OpenRouter.") },
            confirmButton = { TextButton(enabled = foreground, onClick = { removeKey(); closeSettings() }) { Text("Remove key") } },
            dismissButton = { TextButton(onClick = { removeKeyReview = false }) { Text("Cancel") } })
        if (resetReview) AlertDialog(onDismissRequest = { resetReview = false },
            title = { Text("Start a new chat?") },
            text = { Text("This chat is not saved. Starting a new one clears it and its draft. This does not delete anything from OpenRouter.") },
            confirmButton = { TextButton(onClick = { resetConversation() }) { Text("New chat") } },
            dismissButton = { TextButton(onClick = { resetReview = false }) { Text("Cancel") } })
        if (catalogReview) AlertDialog(onDismissRequest = { catalogReview = false },
            title = { Text("Load OpenRouter model catalog?") },
            text = { Text("Use your API key to request model metadata from openrouter.ai. No message, project context or inference request is sent.") },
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
                        Text("Credential: your OpenRouter key")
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
                            Text("I authorize all displayed messages and accept that my OpenRouter account may be charged.")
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
