package com.goreecloud.ai.preview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException
import java.security.MessageDigest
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
    private var draft by mutableStateOf(TextFieldValue(""))
    // Setting the text puts the cursor after it, so a starter can be continued by typing.
    private var prompt: String
        get() = draft.text
        set(value) { draft = TextFieldValue(value, TextRange(value.length)) }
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
    // Backup and restore. Only sealed bytes ever reach the working file, and a passphrase is never kept.
    private var notice by mutableStateOf<Pair<String, Boolean>?>(null)
    private var working by mutableStateOf<String?>(null)
    private var backupOpen by mutableStateOf(false)
    private var restoreReady by mutableStateOf(false)
    private var phrase by mutableStateOf(TextFieldState())
    private var phraseAgain by mutableStateOf(TextFieldState())
    private var textExport: ChatLibrary.Summary? = null
    private val workFile by lazy { File(noBackupFilesDir, "gcai.connected.backup.work") }
    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { finishBackup(it) }
    private val pickBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { receiveBackup(it) }
    private val saveText = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { finishText(it) }
    // A reply may finish after the person leaves. Each notification stays free of chat content.
    private var finishAway by mutableStateOf(true)
    private var canNotify by mutableStateOf(true)
    private var away = false
    private var wantedChat: String? = null
    private val clock = android.os.Handler(android.os.Looper.getMainLooper())
    private val watchAway = object : Runnable {
        override fun run() {
            if (!away) return
            refreshTurn()
            if (shown.phase == LocalTurnController.Phase.RUNNING) { clock.postDelayed(this, 500); return }
            away = false
            val finished = shown.phase == LocalTurnController.Phase.COMPLETE
            val stopped = stoppedAway
            // Runs after any queued save, so the chat is on disk before Android may pause the app.
            onDisk { runOnUiThread {
                ReplyService.end()
                if (!foreground && !stopped) ReplyService.ready(applicationContext, finished, chatId)
            } }
        }
    }
    private var stoppedAway = false
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { readNotify() }
    private enum class Page { CHAT, SETTINGS, MODEL }
    private var page by mutableStateOf(Page.CHAT)
    private var modelFromSettings = false
    private var model by mutableStateOf("")
    private var provider by mutableStateOf("")
    private var tokens by mutableStateOf("512")
    private var elapsed by mutableIntStateOf(0)
    private var turnStartedAt = 0L
    // While asking again, the chat as it was, so a failed attempt never loses the earlier reply.
    private var replaced: OpenRouterHistory? = null
    private var renaming by mutableStateOf<ChatLibrary.Summary?>(null)
    private var deleting by mutableStateOf<ChatLibrary.Summary?>(null)
    private var recordedId = 0L
    private var rejectedKeyTurnId = 0L
    private var includeHistory by mutableStateOf(false)
    private var resetReview by mutableStateOf(false)
    // The project this chat follows, or 0. Its instructions are read fresh for every message.
    private var chatProject by mutableLongStateOf(0L)
    private var projects by mutableStateOf<List<WorkspaceStore.Project>?>(null)
    private var projectsFresh = false
    private var nextProject = 0L
    private var wantedProject = 0L
    private var projectOpen by mutableStateOf(false)
    private var projectPick by mutableStateOf(false)
    private var catalogCall: OpenRouterCatalogCall? = null
    private var catalogLoading by mutableStateOf(false)
    private var catalog by mutableStateOf<List<OpenRouterCatalog.Model>>(emptyList())
    private var catalogStatus by mutableStateOf<String?>(null)
    private var catalogReview by mutableStateOf(false)
    private var catalogOpen by mutableStateOf(false)

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Screenshots are allowed. The key field hides what is typed, and the recent-apps preview stays blank.
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        saveChats = preferences().getBoolean("save_chats", true)
        finishAway = preferences().getBoolean("finish_away", true)
        if (savedInstanceState == null) {
            wantedChat = intent.getStringExtra(ReplyService.CHAT)
            wantedProject = intent.getLongExtra(ReplyService.PROJECT, 0L)
            takeDraft(intent)
        }
        // None of the sensitive controls use rememberSaveable or a Bundle.
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                val bars = if (dark) SystemBarStyle.dark(transparent)
                    else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            ChatTheme(dark) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                    Chat()
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        away = false
        clock.removeCallbacks(watchAway)
        ReplyService.end()
        ReplyService.clearReady(this)
        readNotify()
        refreshSavedKey()
        projectsFresh = false
        refreshChats()
    }
    override fun onStop() {
        foreground = false
        stopCatalog()
        catalogReview = false
        resetReview = false
        projectOpen = false
        projectPick = false
        removeKeyReview = false
        renaming = null
        deleting = null
        closeBackupDialogs()
        includeHistory = false
        catalogOpen = false
        catalog = emptyList()
        catalogStatus = null
        clearReview()
        clearKey()
        // The answer keeps coming only if this is on and Android agrees. Otherwise it stops, as before.
        stoppedAway = false
        val running = session.snapshot().phase == LocalTurnController.Phase.RUNNING
        if (running && finishAway && !isFinishing && ReplyService.begin(this,
                android.os.SystemClock.elapsedRealtime() - turnStartedAt) { byPerson -> stoppedAway = byPerson; stopTurn() }) {
            away = true
            clock.post(watchAway)
        } else stopTurn()
        super.onStop()
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        wantedChat = intent.getStringExtra(ReplyService.CHAT)
        wantedProject = intent.getLongExtra(ReplyService.PROJECT, 0L)
        takeDraft(intent)
        openWanted()
    }

    /** Text the person chose in Projects and tools. It only fills the composer; nothing is sent. */
    private fun takeDraft(from: android.content.Intent) {
        val text = from.getStringExtra(ReplyService.DRAFT) ?: return
        from.removeExtra(ReplyService.DRAFT)
        val joined = if (prompt.isBlank()) text else prompt.trimEnd() + "\n\n" + text
        if (joined.length > OpenRouterRequest.MAX_PROMPT_BYTES) failure = "That draft does not fit in one message."
        else prompt = joined
        page = Page.CHAT
    }

    /** From a finished-reply notification. The chat is usually still open; otherwise it is loaded. */
    private fun openWanted() {
        if (wantedProject > 0 && projects != null && idle()) {
            val project = wantedProject
            wantedProject = 0
            startIn(project)
        }
        val wanted = wantedChat ?: return
        if (wanted == chatId) { wantedChat = null; page = Page.CHAT; return }
        val chat = chats.firstOrNull { it.id == wanted } ?: return
        if (!idle()) return
        wantedChat = null
        page = Page.CHAT
        openChat(chat)
    }

    private fun readNotify() { canNotify = ReplyService.manager(this).areNotificationsEnabled() }

    /** Asked once, right after a message is sent, when its purpose is plain. */
    private fun askOnce() {
        if (android.os.Build.VERSION.SDK_INT < 33 || canNotify || !finishAway || preferences().getBoolean("asked_notify", false)) return
        preferences().edit().putBoolean("asked_notify", true).apply()
        askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun allowNotify() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && !preferences().getBoolean("asked_notify", false)) askOnce()
        else try {
            startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName))
        } catch (_: android.content.ActivityNotFoundException) { }
    }

    override fun onDestroy() {
        clearKey()
        away = false
        clock.removeCallbacks(watchAway)
        stopTurn()
        if (!foreground) ReplyService.end()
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
        val known = try { WorkspaceStore(applicationContext).use { it.projects() } } catch (_: RuntimeException) { null }
        runOnUiThread {
            projects = known ?: emptyList()
            projectsFresh = true
            if (listing == null) libraryStatus = "Saved chats are unavailable right now."
            else {
                chats = listing.chats
                unreadableChats = listing.unreadable
                libraryStatus = status
            }
            openWanted()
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
        val project = chatProject
        onDisk {
            var saved: ChatLibrary.Summary? = null
            var problem: String? = null
            try { saved = library.save(id, title, System.currentTimeMillis(), project, snapshot) }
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
                    chatProject = chat.project
                    savedCount = loaded.exchanges().size
                    libraryStatus = null
                    openedChats++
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

    private fun newChat() { startIn(0) }

    /** A new chat, in a project only when the person started it there. */
    private fun startIn(project: Long) {
        if (!idle()) return
        page = Page.CHAT
        nextProject = project
        if (savedCount < history.exchanges().size) { resetReview = true; return }
        beginNext(keepDraft = true)
    }

    private fun beginNext(keepDraft: Boolean) {
        val draft = prompt
        val project = nextProject
        resetConversation()
        if (keepDraft) prompt = draft
        chatProject = project
    }

    private fun project() = projects?.firstOrNull { it.id == chatProject }

    /** Null when this chat's project cannot be read. The message is then held, never sent without it. */
    private fun instructions(): String? {
        if (chatProject == 0L) return ""
        // A project edited a moment ago must not send its old instructions.
        val project = if (projectsFresh) project() else null
        if (project == null) failure = if (!projectsFresh) "Still opening this chat's project. Try again."
            else "This chat's project could not be read, so nothing was sent. Tap the project name to remove it from this chat."
        return project?.instructions
    }

    private fun leaveProject() {
        projectOpen = false
        if (!idle()) return
        chatProject = 0L
        failure = null
        persistChat()
    }

    private fun refreshTurn() {
        shown = session.snapshot()
        answeredBy = turnCall?.answeredModel()
        if (shown.phase == LocalTurnController.Phase.RUNNING)
            elapsed = ((android.os.SystemClock.elapsedRealtime() - turnStartedAt) / 1000).toInt()
        if (shown.phase == LocalTurnController.Phase.FAILED &&
            shown.failure == LocalTurnController.Failure.AUTHORIZATION_REJECTED &&
            shown.id > rejectedKeyTurnId) {
            rejectedKeyTurnId = shown.id
            clearKey()
        }
        if (shown.phase == LocalTurnController.Phase.COMPLETE && shown.id > recordedId) {
            recordedId = shown.id
            try {
                history = history.appendNext(shown, turnCall?.run())
                replaced = null
                replyKept = true
                persistChat()
            } catch (_: IllegalArgumentException) {
                replyKept = false
            }
            historyFull = history.full()
        }
        val earlier = replaced
        if (earlier != null && shown.phase != LocalTurnController.Phase.RUNNING && shown.phase != LocalTurnController.Phase.IDLE) {
            // The new attempt did not finish or could not be kept. Put the earlier reply back.
            replaced = null
            failure = if (shown.phase == LocalTurnController.Phase.CANCELLED) "Stopped. The earlier reply is unchanged."
                else explain(shown.failure) + " The earlier reply is unchanged."
            session.clear()
            shown = session.snapshot()
            recordedId = shown.id
            replyKept = true
            history = earlier
            historyFull = earlier.full()
        }
    }

    /** Asks the newest question again. Both attempts are billed; only the new reply is kept if it finishes. */
    private fun askAgain() {
        if (!idle() || !automatic) return
        refreshTurn()
        failure = null
        val unfinished = shown.phase == LocalTurnController.Phase.FAILED || shown.phase == LocalTurnController.Phase.CANCELLED
        val latest = history.exchanges().lastOrNull()
        val text = if (unfinished) shown.prompt else latest?.prompt ?: return
        val base = if (unfinished) history else history.withoutLatest()
        val follow = instructions() ?: return
        try {
            val request = OpenRouterRequest.automatic(text, base.recentFor(text), follow, true)
            reviewedPrompt = text
            pending = request
            if (!unfinished) { replaced = history; history = base; historyFull = false }
            approve(request, text, clearDraft = false)
        } catch (_: RuntimeException) {
            clearReview()
            failure = "That message could not be sent again."
        }
    }

    private fun explain(problem: LocalTurnController.Failure?) = when (problem) {
        LocalTurnController.Failure.AUTHORIZATION_REJECTED -> "OpenRouter refused this key or request. Check your key in Settings."
        LocalTurnController.Failure.GATEWAY_RATE_LIMITED -> "Too many requests. Wait a moment, then ask again."
        LocalTurnController.Failure.CREDITS_REQUIRED -> "Your OpenRouter account needs credits."
        LocalTurnController.Failure.NO_ELIGIBLE_MODEL -> "No model matched the privacy and price limits. Nothing was generated."
        LocalTurnController.Failure.GATEWAY_UNAVAILABLE -> "OpenRouter or the model is unavailable right now."
        LocalTurnController.Failure.TIMEOUT -> "The model took too long to answer."
        LocalTurnController.Failure.INVALID_REPLY -> "The reply was in a form this app cannot read."
        LocalTurnController.Failure.INCOMPLETE_REPLY -> "The reply ended early, so it is incomplete."
        LocalTurnController.Failure.EMPTY_REPLY -> "The model sent an empty reply."
        LocalTurnController.Failure.REPLY_LIMIT -> "The reply reached the length limit, so it is incomplete."
        else -> "The connection failed. Check your internet connection."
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
        chatProject = 0L
        savedCount = 0
        turnCall = null
        answeredBy = null
        recordedId = shown.id
        replaced = null
        prompt = ""
        failure = null
        notice = null
        resetReview = false
    }

    private fun stopTurn() {
        session.cancel(session.snapshot().id)
        lease?.close()
        lease = null
        refreshTurn()
    }

    private fun approve(review: OpenRouterRequest, text: String = prompt, clearDraft: Boolean = true) {
        if (!foreground || diskBusy || catalogLoading || pending !== review || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        val submitted = reviewedPrompt
        clearReview()
        try {
            review.requirePrompt(text)
            val oneUse = requestKey()
            lease?.close()
            lease = oneUse
            val turn = OpenRouterTurnCall(review, oneUse, worker, stopper)
            turnCall = turn
            turnStartedAt = android.os.SystemClock.elapsedRealtime()
            elapsed = 0
            session.start(submitted, turn)
            refreshTurn()
            if (shown.phase != LocalTurnController.Phase.FAILED) {
                if (clearDraft) prompt = ""
                includeHistory = false
            }
            if (shown.phase == LocalTurnController.Phase.FAILED) {
                lease?.close(); lease = null
            }
            if (shown.phase == LocalTurnController.Phase.RUNNING) { failure = null; askOnce() }
        } catch (_: RuntimeException) {
            lease?.close(); lease = null
            replaced?.let { history = it; historyFull = it.full(); replaced = null }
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
        val follow = instructions() ?: return
        try {
            val request = OpenRouterRequest.automatic(prompt, history.recentFor(prompt), follow, true)
            reviewedPrompt = prompt
            pending = request
            approve(request)
        } catch (_: RuntimeException) {
            clearReview()
            failure = "That message is empty, too long, or has unsupported characters."
        }
    }

    private fun clearPhrase() { phrase = TextFieldState(); phraseAgain = TextFieldState() }

    private fun closeBackupDialogs() {
        clearPhrase()
        backupOpen = false
        if (restoreReady) { restoreReady = false; onDisk { workFile.delete() } }
    }

    private fun takePhrase(): CharArray {
        val text = phrase.text
        return CharArray(text.length) { text[it] }.also { clearPhrase() }
    }

    /** Runs one file task off the screen thread. Nothing else may open or change chats meanwhile. */
    private fun fileTask(label: String, task: () -> Pair<String, Boolean>?) {
        diskBusy = true
        working = label
        notice = null
        onDisk {
            val result = try { task() } catch (_: Exception) { "That did not work. Your chats on this phone were not changed." to true }
            runOnUiThread { diskBusy = false; working = null; if (result != null) notice = result }
        }
    }

    private fun picker(open: () -> Unit) {
        try { open() } catch (_: android.content.ActivityNotFoundException) {
            notice = "This phone has no file picker, so a file cannot be chosen." to true
        }
    }

    private fun startBackup() {
        if (!idle()) return
        val pass = takePhrase()
        backupOpen = false
        fileTask("Encrypting your chats…") {
            try {
                // A chat that cannot be read is reported and left out, never allowed to block the others.
                val listing = library.list()
                val readable = listing.chats.filter { try { library.load(it.id); true } catch (_: IOException) { false } }
                val missed = listing.unreadable + listing.chats.size - readable.size
                if (readable.isEmpty()) return@fileTask "There are no chats to back up yet." to true
                workFile.outputStream().buffered().use { ChatBackup.write(it, pass, readable, library::load) }
                runOnUiThread {
                    backupCount = readable.size
                    backupMissed = missed
                    if (foreground) picker { saveBackup.launch("GoreeCloud-AI-chats-" + java.time.LocalDate.now() + ".gcai") }
                    else onDisk { workFile.delete() }
                }
                null
            } finally { pass.fill('\u0000') }
        }
    }

    private var backupCount = 0
    private var backupMissed = 0

    private fun discard(uri: android.net.Uri) {
        try { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) } catch (_: Exception) { }
    }

    private fun hash(input: java.io.InputStream) = MessageDigest.getInstance("SHA-256").also { digest ->
        input.use { source ->
            val buffer = ByteArray(65_536)
            while (true) { val n = source.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
    }.digest()

    /** Copies the sealed file to the chosen place, then reads it back from there before reporting success. */
    private fun finishBackup(uri: android.net.Uri?) {
        if (uri == null) { onDisk { workFile.delete() }; notice = "Backup cancelled. No file was saved." to false; return }
        fileTask("Saving the backup…") {
            try {
                contentResolver.openOutputStream(uri, "wt")!!.use { out -> workFile.inputStream().use { it.copyTo(out) } }
                if (!hash(contentResolver.openInputStream(uri)!!).contentEquals(hash(workFile.inputStream()))) throw IOException("Readback")
                val missed = if (backupMissed > 0) " $backupMissed could not be read and were left out." else ""
                (chatsLabel(backupCount) + " backed up. The saved file was read back and matches." + missed) to (backupMissed > 0)
            } catch (_: Exception) {
                discard(uri)
                "The backup could not be saved there. Try a different place." to true
            } finally { workFile.delete() }
        }
    }

    private fun chatsLabel(count: Int) = if (count == 1) "1 chat" else "$count chats"

    private fun receiveBackup(uri: android.net.Uri?) {
        if (uri == null) return
        fileTask("Opening the backup…") {
            try {
                contentResolver.openInputStream(uri)!!.use { source ->
                    val start = ByteArray(8)
                    var filled = 0
                    while (filled < start.size) { val n = source.read(start, filled, start.size - filled); if (n < 0) break; filled += n }
                    if (filled < start.size || !ChatBackup.looksLikeBackup(start)) return@fileTask "That file is not a GoreeCloud AI chat backup." to true
                    workFile.outputStream().use { out ->
                        out.write(start)
                        val buffer = ByteArray(65_536)
                        var total = start.size.toLong()
                        while (true) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > ChatBackup.MAX_FILE) throw IOException("Too large")
                            out.write(buffer, 0, n)
                        }
                    }
                }
                runOnUiThread { if (foreground) restoreReady = true else onDisk { workFile.delete() } }
                null
            } catch (_: Exception) {
                workFile.delete()
                "That file could not be opened." to true
            }
        }
    }

    private fun startRestore() {
        if (!idle()) return
        val pass = takePhrase()
        restoreReady = false
        val open = chatId
        fileTask("Restoring your chats…") {
            var added = 0; var updated = 0; var kept = 0; var same = 0
            var reopened: OpenRouterHistory? = null
            var full = false
            try {
                // The whole file must open correctly before any chat on this phone changes.
                workFile.inputStream().buffered().use { ChatBackup.read(it, pass) { _, _ -> } }
                try {
                    workFile.inputStream().buffered().use {
                        ChatBackup.read(it, pass) { chat, history ->
                            when (library.restore(chat, history)) {
                                ChatLibrary.Restored.ADDED -> added++
                                ChatLibrary.Restored.UPDATED -> { updated++; if (chat.id == open) reopened = history }
                                ChatLibrary.Restored.SAME -> same++
                                else -> kept++
                            }
                        }
                    }
                } catch (_: ChatLibrary.FullException) { full = true }
                runOnUiThread {
                    val longer = reopened
                    if (longer != null && chatId == open) {
                        history = longer; historyFull = longer.full(); savedCount = longer.exchanges().size; openedChats++
                    }
                    refreshChats()
                }
                listOfNotNull(
                    if (added + updated == 0 && !full) "Nothing new to restore." else chatsLabel(added + updated) + " restored.",
                    if (same > 0) chatsLabel(same) + " already here." else null,
                    if (kept > 0) chatsLabel(kept) + " differed, so this phone's version was kept." else null,
                    if (full) "Chat storage is full, so the rest were not restored." else null
                ).joinToString(" ") to (full || kept > 0)
            } catch (_: ChatBackup.PassphraseException) {
                "That passphrase did not open the backup. Nothing was changed." to true
            } finally { pass.fill('\u0000'); workFile.delete() }
        }
    }

    private fun startText(chat: ChatLibrary.Summary) {
        if (!idle()) return
        textExport = chat
        picker { saveText.launch(ChatBackup.fileName(chat.title, ".md")) }
    }

    private fun finishText(uri: android.net.Uri?) {
        val chat = textExport
        textExport = null
        if (uri == null) return
        fileTask("Saving the text file…") {
            try {
                if (chat == null) throw IOException("Restarted")
                val text = ChatBackup.text(chat.title, library.load(chat.id)).toByteArray()
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text) }
                "Saved as a text file. Anyone who can open that file can read it." to false
            } catch (_: Exception) {
                discard(uri)
                "That chat could not be saved as text. Try again." to true
            }
        }
    }

    private fun openPage(next: Page) {
        notice = null
        if (next == Page.MODEL) modelFromSettings = page == Page.SETTINGS
        page = next
    }

    private fun leavePage() {
        page = if (page == Page.MODEL && modelFromSettings) Page.SETTINGS else Page.CHAT
    }

    private fun openWorkspace(project: Long = 0L) {
        startActivity(android.content.Intent().setClassName(packageName, "com.goreecloud.ai.preview.MainActivity")
            .putExtra("project", project)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    /** Builds the reviewed request for a manually chosen model. Nothing is sent here. */
    private fun prepareReview() {
        failure = null
        val follow = instructions() ?: return
        try {
            refreshTurn()
            check(!historyFull)
            val request = OpenRouterRequest.approvedWithHistory(model, provider, tokens.toIntOrNull() ?: 0, prompt,
                if (includeHistory) history.recentFor(prompt) else OpenRouterHistory.empty(), follow, true)
            reviewedPrompt = prompt
            pending = request
        } catch (_: RuntimeException) {
            failure = "Check the model, provider, output limit and total reviewed context."
        }
    }

    @Composable private fun Chat() {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val scope = rememberCoroutineScope()
        // A changed display size moves the menu's closed position; an old state could settle open.
        val drawer = key(androidx.compose.ui.platform.LocalDensity.current.density) { rememberDrawerState(DrawerValue.Closed) }
        val running = shown.phase == LocalTurnController.Phase.RUNNING
        val keyReady = sessionKeyReady || savedKey == true
        fun rest() { focus.clearFocus(); keyboard?.hide() }
        fun closeDrawer() { scope.launch { drawer.close() } }

        LaunchedEffect(shown.id, shown.phase) {
            while (shown.phase == LocalTurnController.Phase.RUNNING) {
                delay(100)
                refreshTurn()
            }
            lease?.close(); lease = null
        }
        BackHandler {
            when {
                drawer.isOpen -> closeDrawer()
                page != Page.CHAT -> { rest(); leavePage() }
                running && finishAway -> moveTaskToBack(true)
                else -> { clearReview(); clearKey(); stopTurn(); finish() }
            }
        }
        ModalNavigationDrawer(drawerState = drawer, gesturesEnabled = drawer.isOpen || page == Page.CHAT,
            scrimColor = Color.Black.copy(alpha = 0.5f),
            drawerContent = {
                ModalDrawerSheet(drawerState = drawer, drawerContainerColor = palette.canvas, drawerContentColor = palette.text,
                    modifier = Modifier.widthIn(max = 320.dp)) {
                    ChatList(
                        onNew = { rest(); newChat(); closeDrawer() },
                        onOpen = { rest(); page = Page.CHAT; if (it.id != chatId) openChat(it); closeDrawer() },
                        onText = { closeDrawer(); page = Page.CHAT; startText(it) },
                        onWorkspace = { closeDrawer(); openWorkspace() },
                        onSettings = { openPage(Page.SETTINGS); closeDrawer() })
                }
            }) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                TopBar(running, keyReady, onMenu = { rest(); scope.launch { drawer.open() } }, onBack = { rest(); leavePage() })
                val width = Modifier.fillMaxWidth().widthIn(max = 720.dp)
                when {
                    page == Page.SETTINGS -> SettingsPage(running, keyReady, width.weight(1f))
                    page == Page.MODEL -> ModelPage(running, keyReady, width.weight(1f), ::rest)
                    !keyReady -> KeySetup(width.weight(1f), ::rest)
                    else -> {
                        Transcript(running, width.weight(1f))
                        Column(width.padding(horizontal = 16.dp)) {
                            Progress()
                            libraryStatus?.let { Notice(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                            if (historyFull && !running) Notice("This chat is full. Start a new chat to continue.")
                            if (!replyKept) Notice("The newest reply is too long to keep in this chat. Copy it if you need it.")
                            failure?.let { Notice(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                        }
                        Composer(running, width, ::rest)
                    }
                }
            }
        }
        Reviews()
        BackupDialogs()
        ProjectDialogs()
    }

    @Composable private fun Progress() {
        val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        working?.let { Notice(it, live.testTag("connected-working"), problem = false) }
        notice?.let { (text, problem) -> Notice(text, live.testTag("connected-notice"), problem = problem) }
    }

    @Composable private fun TopBar(running: Boolean, keyReady: Boolean, onMenu: () -> Unit, onBack: () -> Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (page == Page.CHAT) GlyphButton(R.drawable.gcai_glyph_menu, "Open chats and settings", "connected-menu",
                enabled = !running && !diskBusy, tint = palette.text, size = 24, onClick = onMenu)
            else GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = palette.text, size = 24, onClick = onBack)
            Text(when (page) { Page.SETTINGS -> "Settings"; Page.MODEL -> "Model"; else -> chatTitle },
                style = MaterialTheme.typography.titleMedium, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
            if (page == Page.CHAT && keyReady && (history.exchanges().isNotEmpty() || shown.phase != LocalTurnController.Phase.IDLE))
                GlyphButton(R.drawable.gcai_glyph_compose, "New chat", "connected-new-conversation",
                    enabled = !running && !diskBusy, tint = palette.text, size = 24) { newChat() }
        }
    }

    @Composable private fun ChatList(onNew: () -> Unit, onOpen: (ChatLibrary.Summary) -> Unit, onText: (ChatLibrary.Summary) -> Unit,
        onWorkspace: () -> Unit, onSettings: () -> Unit) {
        var query by remember { mutableStateOf("") }
        val p = palette
        Column(Modifier.fillMaxHeight().padding(horizontal = 12.dp)) {
            Row(Modifier.padding(start = 10.dp, top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Mark(26)
                Text("GoreeCloud AI", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 10.dp))
            }
            DrawerRow(R.drawable.gcai_glyph_compose, "New chat", "connected-new-chat", enabled = !diskBusy, tint = p.action, onClick = onNew)
            if (chats.size > 7) TextField(query, { if (it.length <= 60) query = it }, singleLine = true,
                placeholder = { Text("Search chats", style = MaterialTheme.typography.bodyLarge) },
                leadingIcon = { Glyph(R.drawable.gcai_glyph_search, p.soft) }, shape = RoundedCornerShape(14.dp),
                colors = plainField(p.raised), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("connected-chat-search"))
            val shownChats = remember(chats, query) { chats.filter { it.title.contains(query.trim(), ignoreCase = true) } }
            val groups = remember(shownChats) { shownChats.groupBy { age(it.updatedAt) } }
            LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                if (chats.isEmpty()) item {
                    Text(if (saveChats) "Finished chats appear here. They are encrypted on this phone." else "Saving chats is off. Turn it on in Settings.",
                        style = MaterialTheme.typography.bodyMedium, color = p.soft,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp).testTag("connected-no-chats"))
                    TextButton(onClick = onSettings, modifier = Modifier.testTag("connected-restore-hint")) { Text("Restore from a backup") }
                } else if (shownChats.isEmpty()) item {
                    Text("No chat titles match.", style = MaterialTheme.typography.bodyMedium, color = p.soft,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 16.dp))
                }
                groups.forEach { (label, group) ->
                    item(key = label) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = p.soft,
                            modifier = Modifier.padding(start = 12.dp, top = 18.dp, bottom = 4.dp).semantics { heading() })
                    }
                    items(group, key = { it.id }) { ChatRow(it, onOpen, onText) }
                }
                if (unreadableChats > 0) item {
                    Notice("$unreadableChats saved chat file(s) cannot be read on this phone. They were left unchanged.",
                        Modifier.padding(horizontal = 12.dp))
                }
            }
            HorizontalDivider(color = p.line)
            DrawerRow(R.drawable.gcai_glyph_folder, "Projects and tools", "connected-open-workspace", onClick = onWorkspace)
            DrawerRow(R.drawable.gcai_glyph_settings, "Settings", "connected-settings-toggle", onClick = onSettings)
            Spacer(Modifier.height(8.dp))
        }
    }

    private fun age(time: Long): String {
        val zone = java.time.ZoneId.systemDefault()
        val days = java.time.temporal.ChronoUnit.DAYS.between(
            java.time.Instant.ofEpochMilli(time).atZone(zone).toLocalDate(), java.time.LocalDate.now(zone))
        return when { days <= 0 -> "Today"; days == 1L -> "Yesterday"; days <= 7 -> "Past week"; days <= 31 -> "Past month"; else -> "Older" }
    }

    @Composable private fun DrawerRow(icon: Int, label: String, tag: String, enabled: Boolean = true,
        tint: Color = palette.soft, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 50.dp).padding(horizontal = 12.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, tint)
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                color = if (tint == palette.action) tint else palette.text, modifier = Modifier.padding(start = 14.dp))
        }
    }

    @Composable private fun ChatRow(chat: ChatLibrary.Summary, onOpen: (ChatLibrary.Summary) -> Unit,
        onText: (ChatLibrary.Summary) -> Unit) {
        val current = chat.id == chatId
        var menu by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (current) palette.tint else Color.Transparent)
            .semantics { selected = current }
            .clickable(enabled = !diskBusy, role = Role.Button) { onOpen(chat) }.padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(chat.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                projects?.firstOrNull { it.id == chat.project }?.let { Text(it.name, style = MaterialTheme.typography.labelMedium,
                    color = palette.soft, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Box {
                GlyphButton(R.drawable.gcai_glyph_more, "Options for " + chat.title, "connected-chat-options", enabled = !diskBusy) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = palette.raised) {
                    DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Glyph(R.drawable.gcai_glyph_edit, palette.soft) },
                        onClick = { menu = false; renaming = chat })
                    DropdownMenuItem(text = { Text("Save as text file") }, leadingIcon = { Glyph(R.drawable.gcai_glyph_file, palette.soft) },
                        onClick = { menu = false; onText(chat) })
                    DropdownMenuItem(text = { Text("Delete", color = palette.danger) },
                        leadingIcon = { Glyph(R.drawable.gcai_glyph_trash, palette.danger) },
                        onClick = { menu = false; deleting = chat })
                }
            }
        }
    }

    @Composable private fun Welcome(modifier: Modifier) {
        val focusField = composerFocus
        BoxWithConstraints(modifier) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.Center) {
                Mark(52)
                val inside = project()
                Text(if (inside == null) "What are we working on?" else inside.name, style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(top = 18.dp, bottom = 14.dp).testTag("connected-welcome"))
                Starter(R.drawable.gcai_glyph_brain, "Explain an idea", "Explain ", focusField)
                Starter(R.drawable.gcai_glyph_edit, "Write or edit text", "Help me write ", focusField)
                Starter(R.drawable.gcai_glyph_code, "Work through code", "Help me with this code:\n", focusField)
                Starter(R.drawable.gcai_glyph_list, "Make a plan", "Make a step-by-step plan for ", focusField)
                if (chatProject == 0L && !projects.isNullOrEmpty()) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button) { projectPick = true }.heightIn(min = 52.dp).testTag("connected-pick-project"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Glyph(R.drawable.gcai_glyph_folder, palette.action)
                    Text("Work in a project", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
                }
            }
        }
    }

    /** Puts an opening in the composer. Nothing is sent until the person finishes it and taps Send. */
    @Composable private fun Starter(icon: Int, label: String, opening: String, focusField: FocusRequester) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) {
            prompt = opening
            focusField.requestFocus()
        }.heightIn(min = 52.dp).testTag("connected-starter"), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, palette.action)
            Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
        }
    }

    private val composerFocus = FocusRequester()

    @Composable private fun Transcript(running: Boolean, modifier: Modifier) {
        val exchanges = history.exchanges()
        // A finished reply is drawn from the chat itself. This covers one that is running, unfinished or too long to keep.
        val live = shown.phase != LocalTurnController.Phase.IDLE &&
            !(shown.phase == LocalTurnController.Phase.COMPLETE && shown.id == recordedId && replyKept)
        if (exchanges.isEmpty() && !live) { Welcome(modifier); return }
        val list = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val dragged by list.interactionSource.collectIsDraggedAsState()
        var follow by remember { mutableStateOf(true) }
        val end = exchanges.size + if (live) 1 else 0
        // Follow a new reply only while the reader is already at the bottom.
        LaunchedEffect(dragged) { if (dragged) follow = false }
        LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { if (!it) follow = !list.canScrollForward } }
        LaunchedEffect(openedChats) { follow = true; list.scrollToItem(end) }
        LaunchedEffect(shown.id) { if (running) { follow = true; list.scrollToItem(end) } }
        LaunchedEffect(shown.reply, shown.phase, exchanges.size) { if (follow && !dragged) list.scrollToItem(end) }
        var original by remember(openedChats) { mutableLongStateOf(0L) }
        Box(modifier) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("connected-transcript"),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp)) {
                itemsIndexed(exchanges, key = { _, it -> it.id }) { index, exchange ->
                    val latest = index == exchanges.lastIndex && !live
                    Column(Modifier.padding(bottom = 18.dp)) {
                        UserMessage(exchange.prompt)
                        Spacer(Modifier.height(22.dp))
                        ModelLine(exchange.run?.shortModel() ?: "GoreeCloud AI",
                            if (latest) Modifier.testTag("connected-answered-by") else Modifier)
                        ReplyBody(exchange.reply, streaming = false, raw = original == exchange.id)
                        ReplyFooter(exchange, latest, canRetry = automatic && !diskBusy && !catalogLoading, raw = original == exchange.id,
                            onRaw = { original = if (original == exchange.id) 0L else exchange.id }, onRetry = { askAgain() })
                    }
                }
                if (live) item(key = "live") {
                    Column(Modifier.padding(bottom = 18.dp)) {
                        UserMessage(shown.prompt)
                        Spacer(Modifier.height(22.dp))
                        val waiting = shown.reply.isEmpty()
                        ModelLine(answeredBy?.substringAfter('/') ?: if (running && waiting) "Choosing a model" else "GoreeCloud AI",
                            Modifier.testTag("connected-answered-by"),
                            status = if (!running) "" else (if (waiting) "Waiting" else "Writing") + if (elapsed > 1) "  $elapsed s" else "")
                        if (running && waiting) Waiting()
                        if (!waiting) ReplyBody(shown.reply, streaming = shown.phase != LocalTurnController.Phase.COMPLETE, raw = false, modifier = Modifier.testTag("connected-reply"))
                        if (!running && shown.phase != LocalTurnController.Phase.COMPLETE) Notice(
                            if (shown.phase == LocalTurnController.Phase.CANCELLED) "Stopped. This reply is not saved." else explain(shown.failure),
                            Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            problem = shown.phase == LocalTurnController.Phase.FAILED) {
                            if (automatic) TextButton(enabled = !diskBusy && !catalogLoading, onClick = { askAgain() },
                                modifier = Modifier.testTag("connected-retry")) { Text("Ask again") }
                        }
                        if (!running && !waiting) Box(Modifier.offset(x = (-14).dp)) { CopyButton("Copy reply", shown.reply, "connected-copy-reply") }
                    }
                }
                item(key = "end") { Spacer(Modifier.height(4.dp)) }
            }
            if (list.canScrollForward && !follow) FilledIconButton(onClick = { follow = true; scope.launch { list.scrollToItem(end) } },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp).size(44.dp)
                    .border(1.dp, palette.line, CircleShape).testTag("connected-latest"),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = palette.raised, contentColor = palette.text)) {
                Icon(painterResource(R.drawable.gcai_glyph_latest), contentDescription = "Go to the newest message", modifier = Modifier.size(20.dp))
            }
        }
    }

    /** Teal pulse while the model has not written anything. Still when system animations are off. */
    @Composable private fun Waiting() {
        val moving = remember { motionAllowed(applicationContext) }
        val alpha = if (moving) rememberInfiniteTransition(label = "waiting").animateFloat(0.3f, 1f,
            infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "waiting").value else 1f
        Box(Modifier.padding(vertical = 8.dp).size(width = 28.dp, height = 4.dp).graphicsLayer { this.alpha = alpha }
            .background(palette.model, RoundedCornerShape(50)))
    }

    @Composable private fun plainField(container: Color) = TextFieldDefaults.colors(
        focusedContainerColor = container, unfocusedContainerColor = container, disabledContainerColor = container,
        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent, cursorColor = palette.action,
        focusedPlaceholderColor = palette.soft, unfocusedPlaceholderColor = palette.soft)

    @Composable private fun Composer(running: Boolean, modifier: Modifier, rest: () -> Unit) {
        val p = palette
        val configured = model.isNotBlank() && provider.isNotBlank()
        val ready = foreground && !diskBusy && !catalogLoading && !historyFull && prompt.isNotBlank()
        Column(modifier.padding(horizontal = 12.dp)) {
            Column(Modifier.fillMaxWidth().background(p.raised, RoundedCornerShape(26.dp)).padding(start = 4.dp, end = 6.dp, bottom = 6.dp)) {
                TextField(draft, { if (it.text.length <= OpenRouterRequest.MAX_PROMPT_BYTES) draft = it },
                    placeholder = { Text("Message GoreeCloud AI") }, enabled = !diskBusy,
                    minLines = 1, maxLines = 6, colors = plainField(Color.Transparent),
                    modifier = Modifier.fillMaxWidth().focusRequester(composerFocus).testTag("connected-prompt"))
                if (!automatic && history.exchanges().isNotEmpty() && !historyFull) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeHistory, enabled = !running, onCheckedChange = { includeHistory = it },
                        modifier = Modifier.testTag("connected-include-history"))
                    Text("Include ${history.recentFor(prompt).exchanges().size} earlier messages and replies",
                        style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val choice = if (automatic) "Auto" else model.substringAfter('/').ifBlank { "Choose a model" }
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) { Row(Modifier.clip(RoundedCornerShape(50)).clickable(enabled = !running, role = Role.Button,
                        onClickLabel = "Change model") { rest(); openPage(Page.MODEL) }
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp).testTag("connected-model-choice"),
                        verticalAlignment = Alignment.CenterVertically) {
                        Glyph(R.drawable.gcai_glyph_cloud, p.model, size = 18)
                        Text(choice, style = MaterialTheme.typography.labelLarge, color = p.text, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp, end = 4.dp))
                        Glyph(R.drawable.gcai_glyph_expand, p.soft, size = 14)
                    }
                    if (chatProject != 0L) Row(Modifier.weight(1f, fill = false).clip(RoundedCornerShape(50))
                        .clickable(enabled = !running, role = Role.Button, onClickLabel = "See what this project sends") { rest(); projectOpen = true }
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp).testTag("connected-project"), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(R.drawable.gcai_glyph_folder, p.action, size = 18)
                        Text(project()?.name ?: if (projects == null) "Project" else "Project missing", style = MaterialTheme.typography.labelLarge, color = p.text,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                    } }
                    val colors = IconButtonDefaults.filledIconButtonColors(containerColor = p.action, contentColor = p.onAction,
                        disabledContainerColor = p.line, disabledContentColor = p.soft)
                    if (running) FilledIconButton(onClick = { stopTurn() }, colors = colors,
                        modifier = Modifier.size(48.dp).testTag("connected-stop")) {
                        Icon(painterResource(R.drawable.gcai_glyph_stop), contentDescription = "Stop", modifier = Modifier.size(22.dp))
                    } else if (automatic) FilledIconButton(enabled = ready, onClick = { rest(); sendAutomatic() }, colors = colors,
                        modifier = Modifier.size(48.dp).testTag("connected-send")) {
                        Icon(painterResource(R.drawable.gcai_glyph_send), contentDescription = "Send", modifier = Modifier.size(22.dp))
                    } else Button(enabled = ready && configured, onClick = { rest(); prepareReview() },
                        modifier = Modifier.testTag("connected-review")) { Text("Review") }
                }
            }
            Text("Replies can be wrong. Keep private details out.", style = MaterialTheme.typography.labelSmall, color = p.soft,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp))
        }
    }

    @Composable private fun KeySetup(modifier: Modifier, rest: () -> Unit) {
        val p = palette
        BoxWithConstraints(modifier) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.Center) {
                Mark(52)
                Text("Add your OpenRouter key", style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(top = 18.dp).testTag("connected-key-setup"))
                Text("That is the only setup. Models are chosen for you.", style = MaterialTheme.typography.bodyLarge, color = p.soft,
                    modifier = Modifier.padding(top = 6.dp, bottom = 20.dp))
                if (savedKey == null) {
                    Notice("The saved key cannot be read on this phone. Remove it, then add it again.")
                    Button(onClick = { removeKey() }, modifier = Modifier.testTag("connected-reset-key")) { Text("Remove unreadable key") }
                } else {
                    OutlinedSecureTextField(state = apiKey, label = { Text("OpenRouter key") }, placeholder = { Text("sk-or-v1-") },
                        textObfuscationMode = TextObfuscationMode.Hidden, shape = RoundedCornerShape(14.dp),
                        inputTransformation = InputTransformation.maxLengthReject(512),
                        modifier = Modifier.fillMaxWidth().testTag("connected-key"))
                    failure?.let { Notice(it, Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
                    Button(enabled = foreground && apiKey.text.isNotBlank(), onClick = { rest(); saveKey() }, colors = quietButton(),
                        modifier = Modifier.fillMaxWidth().padding(top = 14.dp).heightIn(min = 52.dp).testTag("connected-save-key")) {
                        Text("Save key and start")
                    }
                }
                Column(Modifier.padding(top = 26.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Promise(R.drawable.gcai_glyph_lock, "Your key and finished chats are encrypted on this phone.")
                    Promise(R.drawable.gcai_glyph_cloud, "When you tap Send, that message, recent ones in the chat and any project instructions you use go to OpenRouter and the model it picks. Only providers listed as keeping no data are requested.")
                    Promise(R.drawable.gcai_glyph_cost, "Your OpenRouter account pays, at no more than $" + OpenRouterRequest.MAX_INPUT_PRICE +
                        " per million tokens read and $" + OpenRouterRequest.MAX_OUTPUT_PRICE + " per million written.")
                }
            }
        }
    }

    @Composable private fun PhraseFields(repeat: Boolean) {
        var visible by remember { mutableStateOf(false) }
        val mode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden
        val limit = InputTransformation.maxLengthReject(ChatBackup.MAX_PASSPHRASE)
        val shape = RoundedCornerShape(14.dp)
        OutlinedSecureTextField(state = phrase, label = { Text("Passphrase") }, textObfuscationMode = mode, shape = shape,
            inputTransformation = limit, modifier = Modifier.fillMaxWidth().testTag("connected-phrase"))
        if (repeat) OutlinedSecureTextField(state = phraseAgain, label = { Text("Passphrase again") }, textObfuscationMode = mode, shape = shape,
            inputTransformation = limit, modifier = Modifier.fillMaxWidth().testTag("connected-phrase-again"))
        Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { visible = !visible }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = visible, onCheckedChange = null, modifier = Modifier.padding(vertical = 12.dp, horizontal = 2.dp))
            Text("Show passphrase", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 10.dp))
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable private fun BackupDialogs() {
        val tagged = Modifier.semantics { testTagsAsResourceId = true }
        if (backupOpen) {
            val matches = phrase.text.contentEquals(phraseAgain.text)
            AlertDialog(onDismissRequest = { closeBackupDialogs() }, modifier = tagged, title = { Text("Back up chats") },
                text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Choose a passphrase of at least " + ChatBackup.MIN_PASSPHRASE + " characters. Keep it somewhere safe. Without it, nobody can open the backup.")
                    PhraseFields(repeat = true)
                    if (phraseAgain.text.isNotEmpty() && !matches) Text("These do not match yet.", color = palette.danger,
                        style = MaterialTheme.typography.bodyMedium)
                } },
                confirmButton = { TextButton(enabled = foreground && !diskBusy && matches && ChatBackup.acceptable(phrase.text),
                    onClick = { startBackup() }, modifier = Modifier.testTag("connected-backup-start")) { Text("Create backup") } },
                dismissButton = { TextButton(onClick = { closeBackupDialogs() }) { Text("Cancel") } })
        }
        if (restoreReady) AlertDialog(onDismissRequest = { closeBackupDialogs() }, modifier = tagged, title = { Text("Restore chats") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Enter the passphrase you chose when you made this backup.")
                PhraseFields(repeat = false)
            } },
            confirmButton = { TextButton(enabled = foreground && !diskBusy && phrase.text.isNotEmpty(), onClick = { startRestore() },
                modifier = Modifier.testTag("connected-restore-start")) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { closeBackupDialogs() }) { Text("Cancel") } })
    }

    @Composable private fun Promise(icon: Int, text: String) = Row {
        Glyph(icon, palette.model, Modifier.padding(top = 1.dp), size = 20)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = palette.soft, modifier = Modifier.padding(start = 17.dp))
    }

    @Composable private fun Setting(title: String, detail: String, icon: Int, modifier: Modifier = Modifier,
        control: (@Composable () -> Unit)? = null) {
        Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, palette.action, Modifier.align(Alignment.Top).padding(top = 1.dp))
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = palette.soft)
            }
            control?.invoke()
        }
    }

    @Composable private fun SettingsPage(running: Boolean, keyReady: Boolean, modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            if (keyReady) Setting("OpenRouter key", if (savedKey == true) "Saved and encrypted on this phone" else "In memory until you leave this screen",
                R.drawable.gcai_glyph_lock, Modifier.testTag("connected-key-ready")) {
                TextButton(enabled = !running && !catalogLoading, onClick = { removeKeyReview = true },
                    modifier = Modifier.testTag("connected-remove-key")) { Text("Remove", color = palette.danger) }
            } else Setting("OpenRouter key", "No key saved. Go back to add one.", R.drawable.gcai_glyph_lock)
            Setting("Model", if (automatic) "Automatic" else model.ifBlank { "Not chosen yet" }, R.drawable.gcai_glyph_cloud,
                Modifier.clickable(enabled = !running, role = Role.Button) { openPage(Page.MODEL) }.testTag("connected-model-settings")) {
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
            Setting("Save chats", "Encrypted on this phone only. Turning this off keeps chats already saved.",
                R.drawable.gcai_glyph_save) {
                Switch(checked = saveChats, enabled = !running, onCheckedChange = { changeSaving(it) },
                    modifier = Modifier.testTag("connected-save-chats").semantics { contentDescription = "Save chats" })
            }
            Setting("Finish replies after you leave", when {
                !finishAway -> "Off. A reply stops when you leave the app."
                canNotify -> "Shows a notification while a reply is written. It never shows your messages."
                else -> "Notifications are off, so you will not be told when a reply is ready."
            }, R.drawable.gcai_glyph_bell) {
                Switch(checked = finishAway, enabled = !running, onCheckedChange = {
                    finishAway = it; preferences().edit().putBoolean("finish_away", it).apply() },
                    modifier = Modifier.testTag("connected-finish-away").semantics { contentDescription = "Finish replies after you leave" })
            }
            if (finishAway && !canNotify) TextButton(onClick = { allowNotify() },
                modifier = Modifier.padding(start = 46.dp).testTag("connected-allow-notify")) { Text("Turn on notifications") }
            Setting("Back up chats", if (chats.isEmpty()) "No saved chats yet" else "Save an encrypted file with your " + chatsLabel(chats.size) + ". Your key is not included.",
                R.drawable.gcai_glyph_download, Modifier.clickable(enabled = !running && !diskBusy && chats.isNotEmpty(), role = Role.Button) {
                    clearPhrase(); notice = null; backupOpen = true }.testTag("connected-backup"))
            Setting("Restore chats", "Add chats from a backup file. Nothing on this phone is lost.", R.drawable.gcai_glyph_upload,
                Modifier.clickable(enabled = !running && !diskBusy, role = Role.Button) {
                    notice = null; picker { pickBackup.launch(arrayOf("*/*")) } }.testTag("connected-restore"))
            Column(Modifier.padding(horizontal = 20.dp)) { Progress() }
            Setting("Version " + BuildConfig.VERSION_NAME.removeSuffix("-connected-candidate"), "Development build, not a stable release.", R.drawable.gcai_glyph_info)
            failure?.let { Notice(it, Modifier.padding(horizontal = 20.dp)) }
        }
    }

    @Composable private fun ModelPage(running: Boolean, keyReady: Boolean, modifier: Modifier, rest: () -> Unit) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            Setting("Automatic", "OpenRouter picks a low-cost model for each message, and only from providers listed as keeping no data. The model is named above every reply.",
                R.drawable.gcai_glyph_cloud) {
                Switch(checked = automatic, enabled = !running, onCheckedChange = { automatic = it },
                    modifier = Modifier.testTag("connected-automatic").semantics { contentDescription = "Automatic model" })
            }
            if (automatic) Column(Modifier.padding(horizontal = 21.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Promise(R.drawable.gcai_glyph_cost, "Price limit: $" + OpenRouterRequest.MAX_INPUT_PRICE + " per million tokens read and $" +
                    OpenRouterRequest.MAX_OUTPUT_PRICE + " per million written.")
                Promise(R.drawable.gcai_glyph_info, "Turn this off to choose one exact model and review every message before it is sent.")
            }
            if (!automatic) Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(color = palette.line)
                Text("Use exact OpenRouter names. You review every message before it is sent.",
                    style = MaterialTheme.typography.bodyMedium, color = palette.soft)
                val shape = RoundedCornerShape(14.dp)
                OutlinedTextField(model, { if (it.length <= 128) model = it }, label = { Text("Model ID") }, shape = shape,
                    singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth().testTag("connected-model"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = foreground && !diskBusy && !running && !catalogLoading && keyReady,
                        onClick = { rest(); catalogReview = true },
                        modifier = Modifier.testTag("connected-catalog-load")) { Text("Load model catalog") }
                    if (catalogLoading) TextButton(onClick = { stopCatalog(); catalogStatus = "Catalog stopped." }) { Text("Cancel") }
                    else if (catalog.isNotEmpty()) TextButton(onClick = { catalogOpen = true }) { Text("Browse models") }
                }
                (if (catalogLoading) "Loading model catalog…" else catalogStatus)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = palette.soft,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                OutlinedTextField(provider, { if (it.length <= 80) provider = it }, label = { Text("Provider name") }, shape = shape,
                    singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth().testTag("connected-provider"))
                OutlinedTextField(tokens, { if (it.length <= 4 && it.all(Char::isDigit)) tokens = it }, shape = shape,
                    label = { Text("Longest reply in tokens (1 to 4096)") }, singleLine = true, enabled = !running,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().testTag("connected-token-limit"))
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    /** What a project adds to every message, word for word, and the way out of it. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable private fun ProjectDialogs() {
        val tagged = Modifier.semantics { testTagsAsResourceId = true }
        if (projectOpen) {
            val project = project()
            AlertDialog(onDismissRequest = { projectOpen = false }, modifier = tagged,
                title = { Text(project?.name ?: "Project missing") },
                text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(when {
                        project == null -> "This chat's project could not be read. Messages are held until you remove it from this chat."
                        project.instructions.isBlank() -> "This project has no instructions yet, so nothing extra is sent."
                        else -> "Sent to OpenRouter and the model with every message in this chat:"
                    })
                    if (project != null && project.instructions.isNotBlank()) Text(project.instructions, color = palette.text,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)
                            .background(palette.well, RoundedCornerShape(12.dp)).verticalScroll(rememberScrollState()).padding(14.dp)
                            .testTag("connected-project-instructions"))
                    if (project != null) TextButton(onClick = { projectOpen = false; openWorkspace(project.id) },
                        contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Open project") }
                    TextButton(onClick = { leaveProject() }, contentPadding = PaddingValues(horizontal = 0.dp),
                        modifier = Modifier.testTag("connected-leave-project")) { Text("Remove from this chat") }
                } },
                confirmButton = { TextButton(onClick = { projectOpen = false }) { Text("Done") } })
        }
        if (projectPick) AlertDialog(onDismissRequest = { projectPick = false }, modifier = tagged, title = { Text("Work in a project") },
            text = { LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(projects.orEmpty(), key = { it.id }) { item ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) {
                        projectPick = false
                        startIn(item.id)
                    }.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(R.drawable.gcai_glyph_folder, palette.action)
                        Text(item.name, style = MaterialTheme.typography.bodyLarge, color = palette.text, modifier = Modifier.padding(start = 14.dp))
                    }
                }
            } },
            confirmButton = { TextButton(onClick = { projectPick = false }) { Text("Cancel") } })
    }

    /** Every dialog. Each one names exactly what will happen. */
    @Composable private fun Reviews() {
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
                text = { Text("\u201c" + chat.title + "\u201d will be permanently deleted from this phone. Only a backup you made can bring it back. This does not delete anything from OpenRouter.") },
                confirmButton = { TextButton(enabled = foreground, onClick = { deleteChat(chat) }) { Text("Delete chat") } },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
        }
        if (removeKeyReview) AlertDialog(onDismissRequest = { removeKeyReview = false },
            title = { Text("Remove key?") },
            text = { Text("This deletes the key from this phone. It does not revoke the key at OpenRouter.") },
            confirmButton = { TextButton(enabled = foreground, onClick = { removeKey(); page = Page.CHAT }) { Text("Remove key") } },
            dismissButton = { TextButton(onClick = { removeKeyReview = false }) { Text("Cancel") } })
        if (resetReview) AlertDialog(onDismissRequest = { resetReview = false },
            title = { Text("Start a new chat?") },
            text = { Text("This chat is not saved. Starting a new one clears it and its draft. This does not delete anything from OpenRouter.") },
            confirmButton = { TextButton(onClick = { beginNext(keepDraft = false) }) { Text("New chat") } },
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
                        Text("Check the provider and price before sending.",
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
                                        Text("Reads up to ${entry.context} tokens. Per million: $${entry.promptPerMillion ?: "?"} in, $${entry.completionPerMillion ?: "?"} out",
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
                        if (review.instructions.isNotEmpty()) {
                            Text("Project instructions to send", style = MaterialTheme.typography.titleSmall)
                            Text(review.instructions)
                        }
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
                    if (chargeAccepted) { page = Page.CHAT; approve(review) }
                }) { Text("Send to OpenRouter") } },
                dismissButton = { TextButton(onClick = { clearReview() }) { Text("Cancel") } })
        }
    }
}
