package com.goreecloud.ai.preview

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.ui.graphics.ImageBitmap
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope
import com.goreecloud.ui.material3.GoreeAi
import com.goreecloud.ui.material3.GoreeAiProvider
import com.goreecloud.ui.material3.GoreeAiSettings
import com.goreecloud.ui.material3.GoreeAiText
import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Something given or made in a saved chat, and the message it belongs to. */
internal class Kept(val chat: ChatLibrary.Summary, val exchange: Long, val given: Attachment?, val made: Made?)
private class Gathered(val at: Long, val things: List<Triple<Long, Attachment?, Made?>>, val words: String)
internal class Collected(val images: List<Kept>, val files: List<Kept>, val made: List<Kept>, val papers: List<Pair<WorkspaceStore.Project, ProjectFiles.Item>>,
    /** The opening words of the last reply in each chat. */
    val words: Map<String, String>)

/** Separate-package development chat. The key is the only required setup; routing is automatic by default. */
/** The longest document that can come back whole within the reply limit. */
private const val MAX_CHANGE = 30_000
/** Before the name of a chat in the settings, for when it was last opened. */
private const val READ = "read."
/** What a recording made here is called. */
internal const val SPOKEN = "Recording"
internal const val AI_OFF = "AI is off. Connect your own in Settings, under AI."
internal const val NO_WORDS = "No words were understood, and your server reads words only."
/** The shared page says what this app does when it picks for the person. Choosing one there ends that. */
private val BOTH = "This app picks your server or OpenRouter for each message. To keep to one, tap Who answers in Settings.".let { GoreeAiText(onServer = it, onOpenRouter = it) }
private const val WORDS_ONLY = "Your server reads words only. Remove the pictures, sound and video first."

class ConnectedChatActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val stopper = Executors.newSingleThreadScheduledExecutor()
    private val session = LocalTurnSession()
    /** Where questions go. Null for the moment it takes to read what is saved. */
    internal var ai by mutableStateOf<GoreeAi?>(null)
    /** The first page was seen, or an AI was connected once. From then on the app opens as usual, also while AI is off. */
    private var welcomed by mutableStateOf(false)
    /** Where the person is in the setup guide, or null when it is not open. */
    internal var guide by mutableStateOf<GuideStep?>(null)
    internal var guideWants by mutableStateOf(GuideWants.BOTH)
    internal var guideTells by mutableStateOf(true)
    /** The tip whose turn it is, and where each button is right now. */
    internal var tip by mutableStateOf<Tip?>(null)
    internal val tipSpots = mutableStateMapOf<Tip, androidx.compose.ui.geometry.Rect>()
    internal var choosingWidget by mutableStateOf(false)
    internal var serverModels by mutableStateOf<List<ServerModels.Model>>(emptyList())
    internal var serverModel by mutableStateOf<String?>(null)
    internal var serverMemory by mutableStateOf<ServerModels.Memory?>(null)
    /** How scarce memory was when the person went on anyway. Said again only when it gets worse or comes back. */
    internal var memoryTold by mutableStateOf<String?>(null)
    /** Whether the server answered when it was last asked about itself. Null before that. */
    /** What the person's own server said last when it was asked whether it is there. Null is not asked yet. */
    internal var serverThere by mutableStateOf<Boolean?>(null)
    internal var askedServer by mutableIntStateOf(0)
    /** A chat that is being read from storage, to show its outline when that takes long. */
    internal var opening by mutableStateOf<ChatLibrary.Summary?>(null)
    private var routes by mutableStateOf(true)
    /** Sends with one tap. False only while the person reviews every message for one exact OpenRouter model. */
    internal var automatic: Boolean
        get() = routes || own()
        set(value) { routes = value }
    /** The person's own choice. PICK leaves it to the app, message by message. */
    internal var routerMode by mutableStateOf(RouterMode.PICK)
    internal var choosingMode by mutableStateOf(false)
    internal var choosingScreens by mutableStateOf(false)
    /** The page that shows what fills this chat, what the person was already told about it, and what its project adds. */
    internal var roomOpen by mutableStateOf(false)
    internal var roomTold by mutableStateOf(ChatRoom.State.OPEN)
    internal var beside by mutableStateOf<Beside?>(null)
    internal val counter = RoomCounter()
    /** Only for messages that cost nothing, and only once the person turned it on. */
    internal var dataRule by mutableStateOf(DataRule.NEVER)
        private set
    /** What the person tapped and has not confirmed yet, on the page about providers that collect data. */
    internal var dataWanted by mutableStateOf<DataRule?>(null)
    private var dataFrom = Page.SETTINGS
    internal fun openData() { if (page != Page.DATA) dataFrom = page; dataWanted = null; openPage(Page.DATA) }
    /** Less is taken at once. More opens the warning first, and only [confirmed] from there turns it on. */
    internal fun chooseData(rule: DataRule, confirmed: Boolean = false) {
        if (dataRule.warnsFor(rule) && !confirmed) { dataWanted = rule; return }
        if (!preferences().edit().putString(DataRule.KEPT, rule.name).remove("free_keeps_data").commit()) { failure = "That could not be saved, so nothing changed."; return }
        dataRule = rule; dataWanted = null
        // A message that waits for its review was made under the old choice, and the list of models too.
        clearReview(); catalog = emptyList(); catalogOpen = false
    }
    /** Whether the next message of this chat could reach a provider that keeps data. */
    internal fun mayBeKept() = dataRule != DataRule.NEVER && !privateChat && !own() && hasAi()
    /** The message being typed asks for a picture, but the person wants words. */
    internal var wordsInstead by mutableStateOf(false)
    /** Words added while a tool was at work. They go in when it is done. */
    internal var held by mutableStateOf<String?>(null)
    /** The mode of the message sent last. */
    internal var modeNow by mutableStateOf(RouterMode.SMART)
    /** What this chat is called for OpenRouter's own bookkeeping, turned into a fingerprint before it is sent. */
    private var talk = ChatLibrary.newId()
    internal var pins by mutableStateOf<List<String>>(emptyList())
    internal var pinLimit by mutableIntStateOf(PinnedProjects.USUAL)
    internal var turnCall: OpenRouterTurnCall? = null
    internal var answeredBy by mutableStateOf<String?>(null)
    // False when the newest reply could not be added to this chat; it stays visible until the next one.
    internal var replyKept by mutableStateOf(true)
    internal var foreground by mutableStateOf(false)
    private var pending by mutableStateOf<OpenRouterRequest?>(null)
    internal var draft by mutableStateOf(TextFieldValue(""))
    // Setting the text puts the cursor after it, so a starter can be continued by typing.
    /** The account this screen belongs to, and the place where its things are. Everything asks for [getApplicationContext]. */
    internal var account = AccountSpace.FIRST
        private set
    private var place: android.content.Context? = null
    override fun getApplicationContext(): android.content.Context = place ?: super.getApplicationContext()

    internal var prompt: String
        get() = draft.text
        set(value) { draft = TextFieldValue(value, TextRange(value.length)) }
    private var reviewedPrompt by mutableStateOf("")
    internal var shown by mutableStateOf(session.snapshot())
    internal var failure by mutableStateOf<String?>(null)
    internal var history by mutableStateOf(OpenRouterHistory.empty())
    internal var historyFull by mutableStateOf(false)
    private val library by lazy { ChatLibrary(applicationContext) }
    // Separate from the network worker and never interrupted, so a queued save always finishes.
    private val disk = Executors.newSingleThreadExecutor()
    internal var diskBusy by mutableStateOf(false)
    internal var chats by mutableStateOf<List<ChatLibrary.Summary>>(emptyList())
    internal var unreadableChats by mutableIntStateOf(0)
    internal var libraryStatus by mutableStateOf<String?>(null)
    internal var chatId by mutableStateOf<String?>(null)
    internal var chatTitle by mutableStateOf("")
    internal var savedCount by mutableIntStateOf(0)
    internal var openedChats by mutableIntStateOf(0)
    internal var saveChats by mutableStateOf(true)
    // Backup and restore. Only sealed bytes ever reach the working file, and a passphrase is never kept.
    internal var notice by mutableStateOf<Pair<String, Boolean>?>(null)
    internal var working by mutableStateOf<String?>(null)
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
    internal var finishAway by mutableStateOf(true)
    // Off until the person turns it on, because it adds to the cost of every message.
    private var interactive by mutableStateOf(false)
    private val answers = Answers()
    /** A tool someone asked for is always drawn. The switch only decides whether every message invites one. */
    internal fun tools(): Answers = answers
    /** Tool servers and what the person allows. [toolTurn] belongs to the message being answered. */
    internal val shelf by lazy { ToolShelf(applicationContext).also { one -> one.minutesOf = { memory.minutes(it) } } }
    private var toolTurn: ToolShelf.Turn? = null
    /** Documents written here, and the change being asked for. That request is separate from any chat. */
    private val docStore by lazy { DocStore(applicationContext) }
    internal val docs by lazy { DocDesk(applicationContext) }
    internal var docAsk by mutableStateOf(TextFieldValue(""))
    internal var docBusy by mutableStateOf(false)
    internal var docProblem by mutableStateOf<String?>(null)
    private var docFrom = Page.HOME
    private var docTurn: LocalTurnSession? = null
    private val saveDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { finishDocument(it) }
    internal var openedServer by mutableLongStateOf(0L)
    internal var canNotify by mutableStateOf(true)
        private set
    private var away = false
    private var wantedChat: String? = null
    private val clock = android.os.Handler(android.os.Looper.getMainLooper())
    private val watchAway = object : Runnable {
        override fun run() {
            if (!away) return
            refreshTurn()
            if (shown.phase == LocalTurnController.Phase.RUNNING) {
                // Nothing is being sent while a tool waits for an answer, so there is no work to stay awake for.
                if (shelf.question != null && !askedAway) { askedAway = true; ReplyService.end(applicationContext); ReplyService.asking(applicationContext, chatId) }
                clock.postDelayed(this, 500)
                return
            }
            away = false
            Widgets.wrote(applicationContext)
            val finished = shown.phase == LocalTurnController.Phase.COMPLETE
            val stopped = stoppedAway
            // Runs after any queued save, so the chat is on disk before Android may pause the app.
            onDisk { runOnUiThread {
                ReplyService.end(applicationContext)
                Widgets.refresh(applicationContext)
                if (!foreground && !stopped) ReplyService.ready(applicationContext, finished, chatId)
                // Another account is open meanwhile, and nothing is left to do here.
                if (!foreground && Accounts.list(this@ConnectedChatActivity).open != account && !holds()) finish()
            } }
        }
    }
    private var stoppedAway = false
    private var askedAway = false
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { readNotify() }
    internal companion object { private const val FROM = "from"; private const val EMPTY = "empty"; const val NOTE = "note"; private const val REMOVE = "remove" }
    internal enum class Page { HOME, PROJECT, EDIT, CHAT, SEARCH, SETTINGS, AI, MODEL, PINNED, PROJECTS, AGENTS, RECENT, ARCHIVE, PLUGINS, ACCOUNT, SERVER, EACH_TOOL, ADD_SERVER, SERVICE, CONNECT, PROJECT_TOOLS, PROJECT_MEMORY, PROJECT_FACTS, PROJECT_PROMPTS, DOCUMENT, PROMPTS, PROMPT, SCHEDULED, TASK, DATA, HELP, REPORT, REPORT_READ, HEY }
    private val OWN_PAGES = setOf(Page.PROJECT_TOOLS, Page.PROJECT_MEMORY, Page.PROJECT_FACTS, Page.PROJECT_PROMPTS)
    internal var menuOpen by mutableStateOf(false)
    internal var panel by mutableStateOf(Panel.CHATS)
    /** Pictures and files waiting to go with the next message. */
    internal var attached by mutableStateOf<List<Attachment>>(emptyList())
    /** What went with the message being answered now. */
    internal var givenNow by mutableStateOf<List<Attachment>>(emptyList())
    // What this chat's attachments hold, only while the app is open. A private chat keeps them nowhere else.
    private val carried = HashMap<String, ByteArray>()
    internal val pictures = mutableStateMapOf<String, ImageBitmap>()
    private val pictureOrder = ArrayDeque<String>()
    internal val missing = mutableStateListOf<String>()
    private val chatFiles by lazy { ChatFiles(applicationContext) }
    internal var viewing by mutableStateOf<Pair<String?, Attachment>?>(null)
    internal var viewingFrom by mutableStateOf<Kept?>(null)
    /** The person asked for the next answer as something to use. */
    internal var wantInteractive by mutableStateOf(false)
    /** The person asked for a picture, and how it should be made. */
    internal var wantImage by mutableStateOf(false)
    internal var imageQuality by mutableStateOf(ImageRequest.Quality.LOW)
    internal var imageShape by mutableStateOf(ImageRequest.Shape.SQUARE)
    private var imageCall: ImageCall? = null
    @Volatile private var imageMade: Pair<Attachment, ByteArray>? = null
    /** What the message being answered costs and which model answers it, for words and pictures alike. */
    private fun turnRun() = imageCall?.run() ?: turnCall?.run()
    private val savePicture = registerForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { finishPicture(it) }
    private var glass by mutableStateOf(true)
    internal var collected by mutableStateOf<Collected?>(null)
    private val gathered = HashMap<String, Gathered>()
    internal var openAt: Long? = null
    private val pickPhotos = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Attachment.MAX)) { addToMessage(it) }
    // One picture for a problem report. It is read once and made smaller, and nothing else about it is kept.
    private val pickReportPicture = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onDisk {
            val said = try { report.keepPicture(Pictures.read(this, uri, "Picture").second); null } catch (_: Exception) { "That picture could not be read. Choose another one." }
            runOnUiThread { reportProblem = said; if (said == null) report.pictureKept() }
        }
    }
    internal val report by lazy { ReportDraft(applicationContext) }
    internal var reportProblem by mutableStateOf<String?>(null)
    internal fun chooseReportPicture() = picker { pickReportPicture.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
    private val pickMessageFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addToMessage(it) }
    // The camera app writes here. The photo is read, made smaller, and this copy is deleted at once.
    private val cameraFile by lazy { File(File(cacheDir, "camera").apply { mkdirs() }, "photo.jpg") }
    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        if (taken && cameraFile.length() > 0) addToMessage(listOf(android.net.Uri.fromFile(cameraFile)), photo = true) else onDisk { cameraFile.delete() }
        talking?.listen()
    }
    private val saveVideo = registerForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { finishPicture(it) }
    /** Listening, the phone's own voice, and what is being played. */
    internal val voice by lazy { Voice(applicationContext) }
    internal val player by lazy { Player(applicationContext, voice).also { it.problem = { said -> failure = said } } }
    internal val ear by lazy { Ear(applicationContext) }
    internal var talking by mutableStateOf<Talk?>(null)
    /** Whether the words of a spoken conversation are shown. */
    internal var captions by mutableStateOf(true)
    internal val waves = mutableStateMapOf<String, FloatArray>()
    /** A PDF in the message box that goes along as pictures or as words. The file itself is only held until it is sent. */
    internal class Pdf(val name: String, val file: ByteArray, val pages: Int, val ids: List<String>, val words: Boolean)
    internal var pdfs by mutableStateOf<List<Pdf>>(emptyList())
    private var afterMic: (() -> Unit)? = null
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val then = afterMic
        afterMic = null
        if (allowed) then?.invoke() else failure = "The microphone is off for this app. You can allow it in Android's settings, in the entry AI."
    }
    /** Kept in memory only: never saved, listed, learned from or counted. */
    internal var privateChat by mutableStateOf(false)
    internal var endPrivate by mutableStateOf<(() -> Unit)?>(null)
    // The Smart Router's memory: kinds, levels, models, costs and results. No words.
    private val routerFile by lazy { RouterLog(applicationContext) }
    internal var routeLog by mutableStateOf<List<SmartRouter.Entry>>(emptyList())
    internal class Routed(val choice: SmartRouter.Choice, val entry: SmartRouter.Entry?, val mode: RouterMode, val place: HomeOrAway? = null)
    /** How each reply made since this chat was opened was routed. */
    internal val routed = mutableStateMapOf<Long, Routed>()
    internal var why by mutableStateOf<Long?>(null)
    internal var strongest by mutableStateOf(SmartRouter.Level.STRONG)
    /** In cents. Zero means no limit. */
    internal var dayLimit by mutableIntStateOf(50)
    private class Attempt(val text: String, val base: OpenRouterHistory, val added: Added, val extras: OpenRouterRequest.Extras, val guide: String, val choice: SmartRouter.Choice, val clear: Boolean, val tools: ToolOffer, val mode: RouterMode, val own: Boolean = false,
        /** Why it went to the server or to OpenRouter, when that was left to the app. */
        val place: HomeOrAway? = null, val passed: Boolean = false)
    private var attempt: Attempt? = null
    private var switches = 0
    private var switchedFrom = 0L
    /** The person asked for OpenRouter for one message. */
    private var away1 = false
    /** Until then the server counts as not there, because it did not answer a moment ago. */
    private var serverBackAt = 0L
    private var firstWordOf = 0L
    internal var prompts by mutableStateOf<List<PromptStore.Prompt>>(emptyList())
    internal var promptEdit by mutableStateOf<PromptEdit?>(null)
    private var promptFrom = Page.PROMPTS
    internal var tasks by mutableStateOf<List<TaskStore.Task>?>(null)
    internal var taskEdit by mutableStateOf<TaskEdit?>(null)
    /** Leaving a task with changes that are not saved. */
    private var leaveTask by mutableStateOf(false)
    private var wantedTasks = false
    /** What a widget on the home screen was tapped for. */
    internal var wantedDo by mutableStateOf<String?>(null)
        private set
    private val day by lazy { RouterDay(preferences()) }
    private var lastBackup by mutableLongStateOf(0L)
    internal enum class Tab { CHATS, FILES, INSTRUCTIONS }
    internal var page by mutableStateOf(Page.HOME)
    internal val composerFocus = FocusRequester()
    private var modelFrom = Page.HOME
    private var aiFrom = Page.SETTINGS
    private var chatFrom = Page.HOME
    // The project being looked at, which can differ from the one the open chat follows.
    internal var viewed by mutableLongStateOf(0L)
    internal var tab by mutableStateOf(Tab.CHATS)
    internal var editor by mutableStateOf<ProjectEdit?>(null)
    /** Edited instructions not yet saved, or null when they match the project. */
    internal var newInstructions by mutableStateOf<String?>(null)
    internal var leaveInstructions by mutableStateOf<(() -> Unit)?>(null)
    internal var files by mutableStateOf<ProjectFiles.Listing?>(null)
    internal var openFile by mutableStateOf<Pair<ProjectFiles.Item, String>?>(null)
    internal var moving by mutableStateOf<ChatLibrary.Summary?>(null)
    internal var deletingProject by mutableStateOf<WorkspaceStore.Project?>(null)
    private val projectFiles by lazy { ProjectFiles(applicationContext) }
    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { addFiles(it) }
    // How many project files went with each reply made since this chat was opened.
    internal val filesSent = mutableStateMapOf<Long, Int>()
    internal var sending by mutableIntStateOf(0)
        private set
    internal var model by mutableStateOf("")
    internal var provider by mutableStateOf("")
    private var tokens by mutableStateOf("512")
    internal var elapsed by mutableIntStateOf(0)
    private var turnStartedAt = 0L
    // While asking again, the chat as it was, so a failed attempt never loses the earlier reply.
    private var replaced: OpenRouterHistory? = null
    internal var renaming by mutableStateOf<ChatLibrary.Summary?>(null)
    internal var deleting by mutableStateOf<ChatLibrary.Summary?>(null)
    internal var recordedId = 0L
    internal var includeHistory by mutableStateOf(false)
    private class Fresh(val sends: Boolean, val go: () -> Unit)
    private var resetReview by mutableStateOf<Fresh?>(null)
    // The project this chat follows, or 0. What it adds is read fresh for every message.
    internal var chatProject by mutableLongStateOf(0L)
    internal var projects by mutableStateOf<List<WorkspaceStore.Project>?>(null)
    private var nextProject = 0L
    private var wantedProject = 0L
    private var catalogCall: OpenRouterCatalogCall? = null
    internal var catalogLoading by mutableStateOf(false)
    private var catalog by mutableStateOf<List<OpenRouterCatalog.Model>>(emptyList())
    private var catalogStatus by mutableStateOf<String?>(null)
    private var catalogReview by mutableStateOf(false)
    private var catalogOpen by mutableStateOf(false)

    @OptIn(ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        settleStates()
        // Before anything is read: whose things this screen shows. It never changes for one screen.
        val wanted = savedInstanceState?.getString(Accounts.ACCOUNT) ?: intent.getStringExtra(Accounts.ACCOUNT)
        val list = Accounts.list(this)
        account = list.all.firstOrNull { it.id == wanted }?.id ?: list.open
        place = AccountSpace.of(this, account)
        super.onCreate(savedInstanceState)
        welcomed = preferences().getBoolean("welcomed", false)
        // Made here and not by the first page that asks, because Compose cannot read what a page makes while it is drawn.
        memory.load()
        serverModels = OwnAi.knownModels(applicationContext)
        serverModel = preferences().getString("server_model", null)
        picks = OwnAi.picksFor(applicationContext)
        tip = Tip.entries.getOrNull(preferences().getInt("tip", -1))
        if (savedInstanceState == null) lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) { MadeFiles.forget(applicationContext) }
        lifecycleScope.launch {
            val opened = OwnAi.open(applicationContext)
            OwnAi.readPicks(applicationContext, opened)
            // Someone who used the app before the guide existed is not asked to begin again.
            if (!welcomed) { if (opened.state.saved.isNotEmpty() && !preferences().contains("guide_step")) seen() else resumeGuide() }
            ai = opened
        }
        readSettings()
        lastBackup = preferences().getLong("backup_at", 0L)
        if (savedInstanceState == null) {
            // Working files are shared. Another account that waits behind this one may still need them.
            if (Accounts.screens.isEmpty()) onDisk { cameraFile.delete(); Media.clean(applicationContext) }
            wantedChat = intent.getStringExtra(ReplyService.CHAT)
            wantedProject = intent.getLongExtra(ReplyService.PROJECT, 0L)
            wantedTasks = intent.getBooleanExtra(ReplyService.TASKS, false)
            wantedDo = intent.getStringExtra(Widgets.DO)
            arrive(intent)
            takeDraft(intent)
        }
        Accounts.screens[account] = this
        // None of the sensitive controls use rememberSaveable or a Bundle.
        setContent {
            val dark = isSystemInDarkTheme() || privateChat && page == Page.CHAT
            LaunchedEffect(locked) { if (locked) { stopTurn(); menuOpen = false; accountStep = null } }
            val room = room().takeIf { page != Page.ACCOUNT && accountStep == null && !locked }
            // White clock and icons over a dark project color, dark ones over a light color or plain page.
            val lightTop = if (menuOpen || talking != null || locked) true else if (opening != null) false else if (page == Page.HOME || page == Page.PROJECT || page == Page.EDIT || page == Page.ACCOUNT || page == Page.PLUGINS || page == Page.RECENT || page == Page.ARCHIVE || page == Page.SERVICE || page == Page.SERVER || page == Page.EACH_TOOL || page == Page.CONNECT || page == Page.DATA || page in OWN_PAGES || accountStep != null || welcoming())
                RoomColors(RoomColors.parse(room.takeIf { !welcoming() } ?: "#0E5C40"), dark).onField == RoomColors.WHITE else dark
            // The page for the AI key takes care of itself.
            val typing = page == Page.SERVER && shelf.find(openedServer)?.signedIn != true || page == Page.ADD_SERVER || page == Page.CONNECT && openedService.way == ToolService.Way.KEY || backupOpen || restoreReady || guide == GuideStep.SERVER || guide == GuideStep.ROUTER
            DisposableEffect(typing) { val secret = if (typing) Screens.shared.protectSecret() else null; onDispose { secret?.close() } }
            LaunchedEffect(ai?.state?.chosen, ai?.state?.serverAddress) { aiChanged() }
            LaunchedEffect(wantedDo, ai != null, guide, diskBusy) { doWanted() }
            SideEffect {
                val transparent = android.graphics.Color.TRANSPARENT
                fun bars(light: Boolean) = if (light) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(statusBarStyle = bars(lightTop), navigationBarStyle = bars(dark || talking != null))
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightNavigationBars = !dark && talking == null
            }
            ChatTheme(dark, room.takeIf { guide == null }, hushed = privateChat && page == Page.CHAT && guide == null) {
                Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                    CompositionLocalProvider(LocalGlass provides (glass && canGlass)) { Chat() }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        Signal.watch(applicationContext)
        seen++
        Hey.screen(applicationContext, this, true)
        away = false
        clock.removeCallbacks(watchAway)
        ReplyService.end(applicationContext)
        ReplyService.clearReady(applicationContext)
        Widgets.wrote(applicationContext)
        // What is on the screen is the account in use, also after going back to one that was still writing.
        if (Accounts.list(this).open != account) try { Accounts.change(this) { it.open(account) } } catch (_: IllegalStateException) { }
        canGlass = glassAllowed(applicationContext)
        readNotify()
        // Shows a sign-in that ended elsewhere, such as on another device. Without a connection nothing changes.
        if (Accounts.list(this).find(account).home == AccountList.Home.SERVER && !Sessions.locked(applicationContext)) lifecycleScope.launch { try { Sessions.fresh(applicationContext) } catch (_: SignIn.Failed) { } }
        clock.removeCallbacks(keeps); clock.post(keeps)
        if (own() || mixed()) askForModels()
        refreshChats()
        refreshPrompts()
        refreshTasks()
        // Sets the alarm again in case Android dropped it, such as after the app was force-stopped.
        onDisk { Tasks.look(applicationContext) }
        askedAway = false
        if (shelf.servers == null) shelf.load()
        if (docs.documents == null) docs.load()
        if (routeLog.isEmpty()) onDisk { val read = routerFile.read(); runOnUiThread { if (routeLog.isEmpty()) routeLog = read } }
    }
    override fun onStop() {
        foreground = false
        clock.removeCallbacks(keeps)
        Keeping.later(applicationContext)
        Hey.screen(applicationContext, this, false)
        // The microphone and the voice never go on out of sight.
        talking?.rest()
        ear.rest()
        if (player.playing) player.toggle()
        stopDocument()
        docs.keep()
        stopCatalog()
        catalogReview = false
        resetReview = null
        endPrivate = null
        renaming = null
        deleting = null
        moving = null
        deletingProject = null
        openFile = null
        viewing = null
        viewingFrom = null
        leaveInstructions = null
        leaveTask = false
        why = null
        choosingMode = false
        accountsOpen = false
        roomOpen = false
        choosingScreens = false
        closeBackupDialogs()
        includeHistory = false
        catalogOpen = false
        catalog = emptyList()
        catalogStatus = null
        clearReview()
        // The answer keeps coming only if this is on and Android agrees. Otherwise it stops, as before.
        stoppedAway = false
        val running = session.snapshot().phase == LocalTurnController.Phase.RUNNING
        if (running && finishAway && !isFinishing && ReplyService.begin(applicationContext,
                android.os.SystemClock.elapsedRealtime() - turnStartedAt) { byPerson -> stoppedAway = byPerson; stopTurn() }) {
            away = true
            Widgets.writes(applicationContext, System.currentTimeMillis() - (android.os.SystemClock.elapsedRealtime() - turnStartedAt), if (ownNow) "Your server" else "OpenRouter")
            clock.post(watchAway)
        } else stopTurn()
        preferences().edit().putLong("read_at", System.currentTimeMillis()).apply()
        Widgets.refresh(applicationContext)
        super.onStop()
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        // From a notification or widget of another account. This screen passes it on as it is.
        val other = intent.getStringExtra(Accounts.ACCOUNT)
        if (other != null && other != account) { switchTo(other, intent); return }
        wantedChat = intent.getStringExtra(ReplyService.CHAT)
        wantedProject = intent.getLongExtra(ReplyService.PROJECT, 0L)
        wantedTasks = intent.getBooleanExtra(ReplyService.TASKS, false)
        wantedDo = intent.getStringExtra(Widgets.DO)
        takeDraft(intent)
        openWanted()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(Accounts.ACCOUNT, account)
    }

    internal var accountsOpen by mutableStateOf(false)
    /** Nobody is signed in to this account of a server. */
    internal val locked by derivedStateOf { SigningIn.changes; Sessions.locked(applicationContext) }
    internal var accountStep by mutableStateOf<AccountStep?>(null)
    internal var accountWork by mutableStateOf(false)
        private set
    /** Right after changing by hand: the account before this one, and whether this one is new. */
    internal var cameFrom by mutableStateOf<String?>(null)
    /** Asks before the account of somebody who is signed out is deleted from this phone. */
    internal var removingLocked by mutableStateOf(false)
    /** The sign-in is for the account that is open, which then moves to the server. */
    internal var movesHome by mutableStateOf(false)
    internal var askingGone by mutableStateOf(false)
    internal var startsEmpty by mutableStateOf(false)
        private set

    internal fun openAccounts() { accountsOpen = true }
    internal fun addAccount() = leaving { afterInstructions { accountStep = AccountStep.WHERE } }
    internal fun changeAccount(id: String) = leaving { afterInstructions { switchTo(id, android.content.Intent().putExtra(FROM, account)) } }

    /** Asked by the list of accounts, also about a screen that is behind this one. */
    internal fun writes() = session.snapshot().phase == LocalTurnController.Phase.RUNNING
    /** Something that is only here: an answer on its way, a chat that is not saved, or a message that was not sent. */
    private fun holds() = writes() || unsavedChat() != null || prompt.isNotBlank() || attached.isNotEmpty()

    /**
     * Opens another account in a screen of its own. This one closes, unless it holds something that would be lost: then
     * it waits behind the other one. False when nothing changed, with the reason on this screen.
     */
    private fun switchTo(id: String, carry: android.content.Intent? = null, close: Boolean = false): Boolean {
        if (id == account) return true
        if (Accounts.list(this).all.none { it.id == id }) { failure = "That account is no longer on this phone."; return false }
        if (diskBusy || working != null) { failure = "This account is still being read or saved. Try again in a moment."; return false }
        val stays = !close && holds()
        val behind = Accounts.screens[id]?.takeUnless { it.isFinishing || it.isDestroyed }
        if (stays && behind != null) { failure = "Something in this account is not finished or not sent yet, and in the other one too. Finish it here first."; return false }
        try { Accounts.change(this) { it.open(id) } } catch (said: IllegalStateException) { failure = said.message; return false }
        Widgets.refresh(this)
        if (behind != null) carry?.let { behind.arrive(it); behind.onNewIntent(it.putExtra(Accounts.ACCOUNT, id)) }
        else startActivity(android.content.Intent(this, ConnectedChatActivity::class.java).apply { carry?.let { setAction(it.action); it.extras?.let { all -> putExtras(all) } } }.putExtra(Accounts.ACCOUNT, id))
        if (!stays) finish()
        return true
    }

    private fun arrive(from: android.content.Intent) {
        cameFrom = from.getStringExtra(FROM)
        startsEmpty = from.getBooleanExtra(EMPTY, false)
        from.getStringExtra(NOTE)?.let { failure = it }
        if (cameFrom != null) page = Page.HOME
        from.getStringExtra(REMOVE)?.let { from.removeExtra(REMOVE); cameFrom = null; removeWhenClosed(it) }
    }

    /** The reason when it did not work, or null. */
    internal fun saveAccount(name: String, color: Int): String? = try {
        Accounts.change(this) { list -> list.change(list.find(account).let { AccountList.Account(it.id, name, color, it.home) }) }
        accountStep = null
        null
    } catch (said: IllegalArgumentException) { said.message } catch (said: IllegalStateException) { said.message }

    /** [signed] is the person who just signed in, or null for an account that is only on this phone. */
    internal fun makeAccount(name: String, color: Int, settings: Boolean, connections: Boolean, signed: SigningIn.Got? = null): String? {
        if (accountWork) return null
        val id = Accounts.newId()
        try { Accounts.change(this) { it.add(AccountList.Account(id, name, color, if (signed == null) AccountList.Home.PHONE else AccountList.Home.SERVER)) } }
        catch (said: IllegalArgumentException) { return said.message } catch (said: IllegalStateException) { return said.message }
        accountWork = true
        val from = applicationContext
        val to = AccountSpace.of(this, id)
        lifecycleScope.launch {
            // The account is there either way. What could not be copied is said and can be set up by hand.
            var note: String? = null
            // Without it the new account is locked and asks to sign in again, so nothing is lost and nothing is open.
            if (signed != null && !SigningIn.keep(to, signed)) { note = "This phone could not keep you signed in. Sign in again."; SigningIn.cancel() }
            val copied = !connections || try { ai?.copyTo(OwnAi.open(to)) == true } catch (_: RuntimeException) { false }
            if (!copied) note = "The connections could not be copied. Connect an AI in Settings."
            try { withContext(Dispatchers.IO) { Accounts.copy(from, to, settings, connections && copied) } } catch (_: RuntimeException) { note = "The settings could not be copied. This account starts with new ones." }
            accountWork = false
            accountStep = null
            switchTo(id, android.content.Intent().putExtra(FROM, account).putExtra(EMPTY, true).putExtra(NOTE, note))
        }
        return null
    }

    internal fun signOut() {
        if (accountWork) return
        accountWork = true
        stopTurn()
        lifecycleScope.launch { failure = Sessions.leave(applicationContext); accountWork = false }
    }

    /** Everything in this account goes to the server of the person who just signed in. The copy here stays. */
    internal fun moveToServer() {
        val one = Accounts.list(this).find(account)
        try { Accounts.change(this) { it.change(AccountList.Account(one.id, one.name, one.color, AccountList.Home.SERVER)) } } catch (failed: RuntimeException) { failure = failed.message; return }
        SigningIn.changed()
        accountStep = AccountStep.MOVE
        Keeping.move(applicationContext)
    }

    /** Goes to the first account, which deletes this one once nothing of it is open any more. */
    internal fun removeAccount() {
        if (account == AccountSpace.FIRST) return
        stopTurn()
        // On a server of its own it is signed out there too. Its things stay on the server.
        val place = applicationContext
        if (Accounts.list(this).find(account).home == AccountList.Home.SERVER) SigningIn.leaveBehind(place)
        switchTo(AccountSpace.FIRST, android.content.Intent().putExtra(REMOVE, account), close = true)
    }

    private fun removeWhenClosed(id: String) {
        val name = Accounts.list(this).all.firstOrNull { it.id == id }?.name ?: return
        working = "Removing $name…"
        lifecycleScope.launch {
            while (Accounts.screens[id] != null || Tasks.account == id) { if (Tasks.account == id) Tasks.stop(); delay(200) }
            val problem = withContext(Dispatchers.IO) { try { Accounts.remove(this@ConnectedChatActivity, id); null } catch (_: java.io.IOException) { "Not everything of $name could be deleted. Open it and try again." } catch (said: IllegalStateException) { said.message } }
            working = null
            notice = (problem ?: "$name was removed from this phone.") to (problem != null)
            // Its scheduled tasks no longer need an alarm.
            onDisk { Tasks.look(applicationContext) }
        }
    }

    /** Text the person chose in Projects and tools. It only fills the composer; nothing is sent. */
    private fun takeDraft(from: android.content.Intent) {
        val text = from.getStringExtra(ReplyService.DRAFT) ?: return
        from.removeExtra(ReplyService.DRAFT)
        val joined = if (prompt.isBlank()) text else prompt.trimEnd() + "\n\n" + text
        if (joined.length > OpenRouterRequest.MAX_PROMPT_BYTES) failure = "That draft does not fit in one message."
        else prompt = joined
        page = if (page == Page.CHAT) Page.CHAT else Page.HOME
    }

    /** One tap on a widget does what the same button in the app does, in a new chat. */
    private fun doWanted() {
        val wanted = wantedDo ?: return
        if (ai == null || guide != null || !idle()) return
        wantedDo = null
        when (wanted) {
            Widgets.TYPE -> newChat { focusComposer = true }
            Widgets.TALK -> if (hasAi()) newChat { startTalk(0L) } else openPage(Page.AI)
            Widgets.CAMERA -> newChat { if (!own()) takePhoto() else failure = WORDS_ONLY }
            Widgets.FILE -> newChat { chooseMessageFiles() }
            Widgets.PROMPTS -> go(Page.PROMPTS)
            Widgets.SETTINGS -> openPage(Page.AI)
            Widgets.HEY -> openPage(Page.HEY)
        }
    }

    /** From a finished-reply notification. The chat is usually still open; otherwise it is loaded. */
    private fun openWanted() {
        if (wantedProject > 0 && projects != null) {
            val project = wantedProject
            wantedProject = 0
            openProject(project)
        }
        if (wantedTasks && idle()) { wantedTasks = false; go(Page.SCHEDULED) }
        val wanted = wantedChat ?: return
        if (wanted == chatId) { wantedChat = null; page = Page.CHAT; return }
        val chat = chats.firstOrNull { it.id == wanted } ?: return
        if (!idle()) return
        wantedChat = null
        openChat(chat, Page.HOME)
    }

    /** Counts the returns to this screen, for what Android's own settings can change meanwhile. */
    internal var seen by mutableIntStateOf(0); private set
    /** Read again on every return, because Android's own settings can change it. */
    private var canGlass by mutableStateOf(false)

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
        away = false
        clock.removeCallbacks(watchAway)
        stopTurn()
        if (!foreground) ReplyService.end(applicationContext)
        // Only when the last save is through is this account closed, so that removing it cannot be undone by a late one.
        disk.execute { clock.post { if (Accounts.screens[account] === this) Accounts.screens -= account } }
        answers.clear()
        talking?.end()
        Hey.hold(this, false)
        ear.close()
        player.stop()
        voice.close()
        shelf.close()
        docs.close()
        worker.shutdownNow()
        disk.shutdown()
        stopper.shutdown()
        super.onDestroy()
    }

    private fun clearReview() { pending = null; reviewedPrompt = "" }

    /** What to use for the next request, or null while AI is off. */
    private fun line(): GoreeAi = ai?.takeIf { it.state.chosen != null } ?: throw IllegalStateException("AI is off")

    internal fun hasAi() = ai?.state?.chosen != null
    /** The person's own GoreeCloud AI server answers. It takes words only and costs nothing. */
    internal fun own() = ai?.state?.chosen == GoreeAiProvider.GoreeCloudAi && !mixed()
    private var picks by mutableStateOf(false)
    /** Both are connected, and the app decides for each message. What only OpenRouter can do stays on offer. */
    internal fun mixed() = picks && ai?.let { OwnAi.picking(it) } == true
    private fun keepPicks(on: Boolean) { ai?.let { OwnAi.pick(it, on) }; picks = on; preferences().edit().putBoolean("pick_for_me", on).apply() }
    internal fun pickForMe() {
        val now = ai ?: return
        fun on() { chooseMode(RouterMode.PICK); keepPicks(true); askForModels() }
        if (now.state.chosen == null) use(GoreeAiProvider.GoreeCloudAi) { on() } else on()
    }
    /** The person wants this one and no other. */
    internal fun only(provider: GoreeAiProvider, then: () -> Unit = {}) { keepPicks(false); use(provider, then) }
    /** Nothing is connected yet. */
    private fun newcomer() = ai?.state?.saved?.isEmpty() != false
    internal fun welcoming() = guide != null || !welcomed

    // ---------------------------------------------------------------- Setup guide and tips

    private fun resumeGuide() {
        guideWants = GuideWants.entries.firstOrNull { it.name == preferences().getString("guide_wants", null) } ?: GuideWants.BOTH
        guide = GuideStep.entries.firstOrNull { it.name == preferences().getString("guide_step", null) } ?: GuideStep.WELCOME
    }
    /** From Help. What is connected and saved stays, and every step shows it. */
    internal fun startGuide() {
        val saved = ai?.state?.saved.orEmpty()
        guideWants = if (saved.size == 1) (if (GoreeAiProvider.OpenRouter in saved) GuideWants.ROUTER else GuideWants.SERVER) else if (own()) GuideWants.SERVER else if (saved.size == 2 && !mixed()) GuideWants.ROUTER else GuideWants.BOTH
        guideTells = true
        guide = GuideStep.WELCOME
    }
    internal fun guideTo(step: GuideStep) {
        if (step == GuideStep.READY) settleGuide()
        guide = step
        if (!welcomed) preferences().edit().putString("guide_step", step.name).putString("guide_wants", guideWants.name).apply()
    }
    /** What was chosen on the first step holds from here on, as far as it is connected. */
    private fun settleGuide() {
        val saved = ai?.state?.saved.orEmpty()
        when (guideWants) {
            GuideWants.BOTH -> if (saved.size == 2) pickForMe()
            GuideWants.SERVER -> if (GoreeAiProvider.GoreeCloudAi in saved) only(GoreeAiProvider.GoreeCloudAi)
            GuideWants.ROUTER -> if (GoreeAiProvider.OpenRouter in saved) only(GoreeAiProvider.OpenRouter)
        }
    }
    internal fun guideBack() {
        val steps = guideSteps()
        guide = when (val now = guide) { null, GuideStep.WELCOME -> null; GuideStep.READY -> GuideStep.AWAY; else -> steps.getOrNull(steps.indexOf(now) - 1) ?: GuideStep.WELCOME }
        if (guide == null && !welcomed) { guide = GuideStep.WELCOME; finish() }
    }
    internal fun endGuide(words: String? = null) {
        val first = !welcomed
        guide = null
        seen()
        preferences().edit().remove("guide_step").remove("guide_wants").apply()
        if (first) startTips()
        page = Page.HOME
        if (words != null) newChat { prompt = words; focusComposer = true }
    }
    internal fun keepFinishAway(on: Boolean) { finishAway = on; preferences().edit().putBoolean("finish_away", on).apply() }
    internal fun tellMe(on: Boolean) {
        if (canNotify) return
        // Saying no here is an answer too. Android is not asked behind the person's back later.
        if (!on) preferences().edit().putBoolean("asked_notify", true).apply()
        else allowNotify()
    }
    private fun turnTip(next: Tip?) { tip = next; preferences().edit().putInt("tip", next?.ordinal ?: -1).apply() }
    internal fun startTips() { turnTip(Tip.WHO); if (guide == null) openPage(Page.HOME) }
    internal fun nextTip() = turnTip(tip?.let { Tip.entries.getOrNull(it.ordinal + 1) })
    internal fun endTips() = turnTip(null)

    private fun aiChanged() {
        val state = ai?.state ?: return
        // Tapped on the shared page, not chosen by this app for a message.
        if (picks && page == Page.AI && state.chosen != null && state.chosen != ai?.let { OwnAi.placed(it) }) keepPicks(false)
        if (state.saved.isNotEmpty() && !welcomed && guide == null) seen()
        // What only OpenRouter can do is not left switched on for a server that cannot.
        if (own()) { wantImage = false; wordsInstead = false; askForModels() }
        if (state.serverAddress == null && serverModels.isNotEmpty()) keepModels(emptyList())
    }
    internal fun seen() { welcomed = true; preferences().edit().putBoolean("welcomed", true).apply() }

    private fun keepModels(models: List<ServerModels.Model>) { serverModels = models; preferences().edit().putString("server_models", ServerModels.write(models)).apply() }
    internal var askingModels by mutableStateOf(false)
    internal fun askForModels() { val now = ai ?: return; askingModels = true; lifecycleScope.launch { try { OwnAi.models(now)?.let { if ((own() || mixed()) && it.isNotEmpty()) keepModels(it) } } finally { askingModels = false } } }
    /** Changes who answers. Only ever called for a tap. */
    internal fun use(provider: GoreeAiProvider, then: () -> Unit = {}) {
        val now = ai ?: return
        if (now.state.chosen == provider) { then(); return }
        lifecycleScope.launch { if (now.choose(provider)) then() else failure = "This phone could not save the change. Try again." }
    }
    internal fun chooseServerModel(id: String) { serverModel = id; preferences().edit().putString("server_model", id).apply() }
    private fun usedModel() = ServerModels.chosen(serverModels, serverModel)
    /** How far back in a chat the model reads. */
    internal fun reachOfApp() = ChatRoom.Reach.named(preferences().getString("chat_reach", null))
    /** A project can read further back, or less far. */
    internal fun reach() = memory.rules(chatProject).reach.let { if (it.isEmpty()) reachOfApp() else ChatRoom.Reach.named(it) }
    internal val memory by lazy { MemoryDesk(applicationContext) { onDisk(it) } }

    /** Which prompts a project has close by. Only their numbers are kept here. */
    private var chosenPrompts by mutableStateOf<Map<Long, Set<String>>?>(null)
    private fun chosen() = chosenPrompts ?: preferences().all.filterKeys { it.startsWith("prompts.") }.mapNotNull { (name, value) -> (name.substring(8).toLongOrNull() ?: return@mapNotNull null) to (value as? Set<*>).orEmpty().filterIsInstance<String>().toSet() }.toMap()
    internal fun promptsOf(project: Long): List<PromptStore.Prompt> { val here = chosen()[project].orEmpty(); return prompts.filter { it.uid in here } }
    internal fun choosePrompt(project: Long, prompt: PromptStore.Prompt, on: Boolean) {
        val now = promptsOf(project).map { it.uid }.toSet().let { if (on) it + prompt.uid else it - prompt.uid }
        preferences().edit().putStringSet("prompts.$project", now).apply(); chosenPrompts = chosen() + (project to now)
    }
    /** Puts a prompt into the message box of the chat that is open. Nothing is sent. */
    internal fun fillPrompt(prompt: PromptStore.Prompt) {
        val blank = PromptStore.blank(prompt.words)
        draft = TextFieldValue(prompt.words, if (blank == null) TextRange(prompt.words.length) else TextRange(blank[0], blank[1])); focusComposer = true
    }
    /** An empty chat that already belongs to the project. */
    internal fun newChatIn(project: Long) = leaving { afterInstructions {
        if (!idle()) sayBusy() else fresh(sends = false) { resetConversation(); chatProject = project; chatFrom = Page.PROJECT; openPage(Page.CHAT); focusComposer = true }
    } }
    /** How much of a chat goes along to the person's own server, or null for OpenRouter. */
    internal fun serverRoom(asked: Boolean = false) = if (own() || asked) ServerModels.room(usedModel()?.view ?: 0) else null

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
            val call = OpenRouterCatalogCall(OwnAi.Line(line(), GoreeAiProvider.OpenRouter), dataRule.lets(privateChat, false))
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
                        if (result == null) catalogStatus = "Catalog unavailable. Try again."
                        else {
                            catalog = result
                            catalogOpen = true
                            catalogStatus = if (result.isEmpty()) "No compatible catalog entries." else "Catalog loaded."
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
            stopCatalog()
            catalogStatus = "Choose OpenRouter in Settings, under AI."
        }
    }
    /** At the start, and again when they were changed on another device. */
    private fun readSettings() {
        routerMode = RouterMode.named(preferences().getString("router_mode", null))
        dataRule = DataRule.read(preferences().getString(DataRule.KEPT, null))
        pins = PinnedProjects.read(preferences().getString("project_pins", null))
        pinLimit = PinnedProjects.limit(preferences().getInt("project_pin_limit", PinnedProjects.USUAL))
        saveChats = preferences().getBoolean("save_chats", true)
        finishAway = preferences().getBoolean("finish_away", true)
        interactive = preferences().getBoolean("interactive_answers", false)
        linkPreviews = preferences().getBoolean("link_previews", true)
        strongest = SmartRouter.Level.entries.firstOrNull { it.name == preferences().getString("router_level", null) } ?: SmartRouter.Level.STRONG
        dayLimit = preferences().getInt("router_day_limit", 50)
        glass = preferences().getBoolean("glass", true)
        captions = preferences().getBoolean("talk_captions", true)
        imageQuality = ImageRequest.Quality.entries.firstOrNull { it.name == preferences().getString("image_quality", null) } ?: ImageRequest.Quality.LOW
        imageShape = ImageRequest.Shape.entries.firstOrNull { it.name == preferences().getString("image_shape", null) } ?: ImageRequest.Shape.SQUARE
    }

    private fun preferences() = applicationContext.getSharedPreferences("gcai.connected.settings", MODE_PRIVATE)

    private fun changeSaving(enabled: Boolean) {
        saveChats = enabled
        preferences().edit().putBoolean("save_chats", enabled).apply()
        if (enabled) persistChat()
    }

    private fun onDisk(task: () -> Unit) {
        try { disk.execute(task) } catch (_: java.util.concurrent.RejectedExecutionException) { diskBusy = false }
    }

    internal fun refreshChats() = onDisk {
        var status: String? = null
        try { library.importSingle(OpenRouterArchiveStore(applicationContext), System.currentTimeMillis()) }
        catch (_: Exception) { status = "The chat saved by an earlier version could not be moved here. It was left unchanged." }
        val listing = try { library.list() } catch (_: Exception) { null }
        val known = try { WorkspaceStore(applicationContext).use { it.projects() } } catch (_: RuntimeException) { null }
        runOnUiThread {
            projects = known ?: emptyList()
            if ((page == Page.PROJECT || page in OWN_PAGES) && viewedProject() == null) page = Page.PROJECTS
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

    /** What this screen knew of the open chat when it was last read or saved. Another device may have added to it since. */
    @Volatile private var knownChat: Pair<String, OpenRouterHistory>? = null

    /** Runs after every completed reply. Failed, stopped and partial replies are never saved. */
    private fun persistChat() {
        if (!saveChats || privateChat || history.exchanges().isEmpty()) return
        val id = chatId ?: talk.also { chatId = it }
        if (chatTitle.isEmpty()) chatTitle = ChatLibrary.title(history.exchanges().first().prompt)
        val title = chatTitle
        val snapshot = history
        val project = chatProject
        val pinned = chats.firstOrNull { it.id == id }?.pinned == true
        val given = snapshot.exchanges().flatMap { it.stored() }.mapNotNull { one -> carried[one.id]?.let { one to it } }
        onDisk {
            var saved: ChatLibrary.Summary? = null
            var all = snapshot
            var problem: String? = null
            try {
                // What was given is kept first, so a saved chat never points at something that is not there.
                given.forEach { (one, content) -> if (!chatFiles.has(id, one.id)) chatFiles.put(id, one, content) }
                val kept = library.keep(id, title, System.currentTimeMillis(), project, pinned, knownChat?.takeIf { it.first == id }?.second, snapshot)
                knownChat = id to snapshot
                saved = kept.chat
                all = kept.history
            }
            catch (_: ChatLibrary.FullException) {
                problem = "Chat storage is full, so this chat is not saved. Delete an older chat to make room."
            } catch (_: Exception) {
                problem = "This chat could not be saved on this phone. It stays here until you leave."
            }
            runOnUiThread {
                saved?.let { showSummary(it); if (chatId == id) savedCount = snapshot.exchanges().size }
                // Something came from another device meanwhile. It is shown as soon as nothing is being written.
                if (saved != null && all !== snapshot) showNow(id, saved, all)
                libraryStatus = problem
                Keeping.soon(applicationContext)
            }
        }
    }

    /** Shows what a chat holds now, unless this screen has something of its own that is not saved yet. True when it did. */
    private fun showNow(id: String, chat: ChatLibrary.Summary, now: OpenRouterHistory): Boolean {
        if (chatId != id || privateChat || session.snapshot().phase == LocalTurnController.Phase.RUNNING || replaced != null) return false
        val known = knownChat?.takeIf { it.first == id }?.second ?: return false
        if (history.exchanges().size != known.exchanges().size || savedCount < history.exchanges().size) return false
        history = now; historyFull = now.full(); savedCount = now.exchanges().size
        chatTitle = chat.title; chatProject = chat.project
        knownChat = id to now
        return true
    }

    /** Something changed on another device and is on this phone now. */
    internal fun arrived(changed: Set<String>, other: Boolean) {
        refreshChats()
        chatId?.takeIf { it in changed }?.let { id -> onDisk {
            val now = try { library.open(id) } catch (_: Exception) { null } ?: return@onDisk
            runOnUiThread { showNow(id, now.chat, now.history) }
        } }
        if (other) { readSettings(); refreshPrompts(); refreshTasks(); memory.load(); docs.load(); shelf.load(); if (viewed != 0L) loadFiles() }
    }

    /** Now and then while the app is open, for what other devices did and for what is easy to miss here. */
    private val keeps = object : Runnable { override fun run() { Keeping.now(applicationContext); clock.postDelayed(this, 45_000) } }

    internal fun idle() = foreground && !diskBusy && !catalogLoading &&
        session.snapshot().phase != LocalTurnController.Phase.RUNNING

    internal fun openChat(chat: ChatLibrary.Summary, from: Page) {
        if (chat.id == chatId) { markRead(chat.id); chatFrom = from; page = Page.CHAT; return }
        if (privateChat) { leaving { openChat(chat, from) }; return }
        if (!idle()) { sayBusy(); return }
        diskBusy = true
        opening = chat
        onDisk {
            val loaded = try { library.load(chat.id) } catch (_: Exception) { null }
            runOnUiThread {
                diskBusy = false
                opening = null
                if (loaded == null) libraryStatus = "That chat could not be opened. It was left unchanged."
                else {
                    resetKeepingDraft()
                    history = loaded
                    historyFull = loaded.full()
                    chatId = chat.id
                    talk = chat.id
                    chatTitle = chat.title
                    chatProject = chat.project
                    savedCount = loaded.exchanges().size
                    knownChat = chat.id to loaded
                    libraryStatus = null
                    markRead(chat.id)
                    openedChats++; answers.clear()
                    chatFrom = from
                    page = Page.CHAT
                }
            }
        }
    }

    private fun sayBusy() {
        if (shelf.question != null) libraryStatus = "A tool is waiting for your answer. Open your chat to answer or stop it."
        else if (diskBusy) libraryStatus = "Something is still being saved. Try again in a moment."
        else if (shown.phase == LocalTurnController.Phase.RUNNING) libraryStatus = "A reply is still being written. Open it to wait or stop it."
    }

    private fun renameChat(chat: ChatLibrary.Summary, title: String) {
        renaming = null
        changeChat("That name could not be used.") { library.rename(chat.id, title) }
    }

    internal fun pinChat(chat: ChatLibrary.Summary) = changeChat("That chat could not be pinned.") { library.pin(chat.id, !chat.pinned) }

    internal fun moveChat(chat: ChatLibrary.Summary, project: Long) {
        moving = null
        changeChat("That chat could not be moved.") { library.move(chat.id, project) }
    }

    private fun changeChat(problem: String, change: () -> ChatLibrary.Summary) {
        if (!idle()) { sayBusy(); return }
        diskBusy = true
        onDisk {
            val changed = try { change() } catch (_: Exception) { null }
            runOnUiThread {
                diskBusy = false
                if (changed == null) libraryStatus = problem
                else {
                    showSummary(changed)
                    Keeping.soon(applicationContext)
                    if (chatId == changed.id) { chatTitle = changed.title; chatProject = changed.project; failure = null }
                    libraryStatus = null
                }
            }
        }
    }

    /** Chats chosen in a list, or null while nobody chooses. */
    internal var picking by mutableStateOf<Set<String>?>(null)
    internal var movingPicked by mutableStateOf(false)
    internal var deletingPicked by mutableStateOf(false)
    /** What just happened to chats, and how to take it back. */
    internal class Undo(val said: String, val icon: Int, val back: (() -> Unit)?)
    internal var undo by mutableStateOf<Undo?>(null)

    internal fun archiveChats(all: List<ChatLibrary.Summary>, archived: Boolean) = changeChats(all, { library.archive(it.id, archived) }) { done ->
        val before = all.filter { one -> done.any { it.id == one.id } }
        undo = Undo(howMany(done.size) + if (archived) (if (done.size == 1) " is" else " are") + " in the archive" else (if (done.size == 1) " is" else " are") + " back in the list", R.drawable.gcai_glyph_archive) {
            changeChats(before, { library.archive(it.id, it.archived).let { now -> if (it.pinned) library.pin(it.id, true) else now } }) { undo = null }
        }
    }
    internal fun movePicked(project: Long) {
        val all = picked()
        movingPicked = false
        changeChats(all, { library.move(it.id, project) }) { done ->
            val before = all.filter { one -> done.any { it.id == one.id } }
            val name = projects?.firstOrNull { it.id == project }?.name
            undo = Undo(howMany(done.size) + (if (done.size == 1) " is" else " are") + if (name == null) " in no project now" else " in " + name + " now", R.drawable.gcai_glyph_move) { changeChats(before, { library.move(it.id, it.project) }) { undo = null } }
        }
    }
    internal fun deletePicked() {
        val all = picked()
        deletingPicked = false
        if (!idle()) { sayBusy(); return }
        diskBusy = true
        onDisk {
            val gone = all.filter { chat -> try { chatFiles.removeAll(chat.id); library.remove(chat.id); true } catch (_: Exception) { false } }
            runOnUiThread {
                diskBusy = false; picking = null
                val ids = gone.mapTo(HashSet()) { it.id }
                chats = chats.filter { it.id !in ids }
                Keeping.soon(applicationContext)
                if (chatId in ids) resetConversation()
                libraryStatus = if (gone.size < all.size) howMany(all.size - gone.size) + " could not be deleted." else null
                if (gone.isNotEmpty()) undo = Undo(howMany(gone.size) + (if (gone.size == 1) " is" else " are") + " deleted", R.drawable.gcai_glyph_trash, null)
            }
        }
    }
    internal fun picked() = picking.orEmpty().let { ids -> chats.filter { it.id in ids } }
    private fun howMany(count: Int) = if (count == 1) "1 chat" else "$count chats"

    /** Several chats, one after the other. What worked stays, and the rest is named. */
    private fun changeChats(all: List<ChatLibrary.Summary>, change: (ChatLibrary.Summary) -> ChatLibrary.Summary, done: (List<ChatLibrary.Summary>) -> Unit) {
        if (!idle()) { sayBusy(); return }
        diskBusy = true
        onDisk {
            val changed = all.mapNotNull { try { change(it) } catch (_: Exception) { null } }
            runOnUiThread {
                diskBusy = false; picking = null
                changed.forEach { showSummary(it); if (chatId == it.id) chatProject = it.project }
                if (changed.isNotEmpty()) { Keeping.soon(applicationContext); done(changed) }
                libraryStatus = if (changed.size < all.size) howMany(all.size - changed.size) + " could not be changed." else null
            }
        }
    }

    private fun deleteChat(chat: ChatLibrary.Summary) {
        deleting = null
        if (!idle()) return
        diskBusy = true
        onDisk {
            val removed = try { chatFiles.removeAll(chat.id); library.remove(chat.id); true } catch (_: Exception) { false }
            runOnUiThread {
                diskBusy = false
                if (!removed) libraryStatus = "That chat could not be deleted."
                else {
                    chats = chats.filter { it.id != chat.id }
                    Keeping.soon(applicationContext)
                    if (chatId == chat.id) { resetConversation(); if (page == Page.CHAT) leaveChat() }
                    libraryStatus = null
                }
            }
        }
    }

    /** Sends what was typed on Home or on a project's page as the first message of a new chat there. */
    internal fun startIn(project: Long) {
        if (!idle()) { sayBusy(); return }
        nextProject = project
        fresh(sends = true) { beginNext() }
    }

    /** Asks first only when a chat that is not saved would be lost. */
    private fun fresh(sends: Boolean, go: () -> Unit) {
        if (!privateChat && savedCount < history.exchanges().size) resetReview = Fresh(sends, go) else go()
    }

    /** A private chat ends the moment the person goes elsewhere, so they are asked before anything is lost. */
    internal fun leaving(next: () -> Unit) {
        if (!privateChat) { next(); return }
        if (history.exchanges().isEmpty() && shown.phase == LocalTurnController.Phase.IDLE) { resetKeepingDraft(); next() }
        else endPrivate = next
    }

    private fun endPrivateChat(next: () -> Unit) {
        endPrivate = null
        if (shown.phase == LocalTurnController.Phase.RUNNING) stopTurn()
        resetConversation()
        next()
    }

    internal fun newChat(then: () -> Unit = {}) = leaving { afterInstructions {
        if (!idle()) sayBusy() else fresh(sends = false) { resetConversation(); chatFrom = Page.HOME; openPage(Page.CHAT); then() }
    } }

    /** From a full chat to an empty one in the same project. What is being typed comes along, and a private chat leads to a private one. */
    internal fun startAfresh() {
        val hushed = privateChat
        leaving { afterInstructions {
            val project = chatProject
            if (!idle()) sayBusy() else fresh(sends = false) { resetKeepingDraft(); chatProject = project; privateChat = hushed; openPage(Page.CHAT) }
        } }
    }

    internal fun saved() = !privateChat && savedCount >= history.exchanges().size

    /** Measures what this chat's project adds. Unknown stays unknown and is not shown. */
    internal fun weighProject() {
        val id = chatProject
        if (id == 0L) { beside = null; return }
        onDisk {
            val found = try {
                val rules = WorkspaceStore(applicationContext).use { it.read(id).instructions }
                Beside(projectFiles.list(id).items.filter { it.on }.sumOf { it.bytes }, OpenRouterHistory.size(rules))
            } catch (_: Exception) { null }
            runOnUiThread { if (chatProject == id) beside = found }
        }
    }

    internal fun startPrivate() {
        if (privateChat) { page = Page.CHAT; return }
        newChat { privateChat = true }
    }

    /** Everywhere the sidebar leads. */
    internal fun go(next: Page) = leaving { afterInstructions { openPage(next) } }

    // ---------------------------------------------------------------- Prompts

    internal fun refreshPrompts() = onDisk {
        val read = try { PromptStore(applicationContext).use { it.list() } } catch (_: RuntimeException) { null }
        runOnUiThread { if (read != null) prompts = read }
    }

    /** Fills the message box of a new chat and selects the first blank. Nothing is sent. */
    internal fun usePrompt(prompt: PromptStore.Prompt) = newChat {
        val blank = PromptStore.blank(prompt.words)
        draft = TextFieldValue(prompt.words, if (blank == null) TextRange(prompt.words.length) else TextRange(blank[0], blank[1]))
        focusComposer = true
    }

    internal var focusComposer by mutableStateOf(false)

    internal fun editPrompt(prompt: PromptStore.Prompt?) {
        promptFrom = page
        promptEdit = PromptEdit(prompt)
        openPage(Page.PROMPT)
    }

    private fun promptTask(problem: String, task: (PromptStore) -> Unit) {
        if (diskBusy) { sayBusy(); return }
        diskBusy = true
        onDisk {
            var full = false
            val read = try { PromptStore(applicationContext).use { task(it); it.list() } }
                catch (refused: IllegalArgumentException) { full = refused.message == "Prompt capacity reached"; null } catch (_: RuntimeException) { null }
            runOnUiThread {
                diskBusy = false
                if (read == null) failure = if (full) "You can keep up to " + PromptStore.MAX + " prompts. Delete one to make room." else problem
                else { prompts = read; promptEdit = null; openPage(promptFrom) }
            }
        }
    }

    internal fun savePrompt() {
        val edit = promptEdit ?: return
        promptTask("This prompt could not be saved. Check its name and words.") {
            it.save(PromptStore.Prompt(edit.old?.uid ?: ChatLibrary.newId(), edit.title, edit.words, edit.shelf, edit.pinned))
        }
    }

    internal fun deletePrompt(prompt: PromptStore.Prompt) = promptTask("This prompt could not be deleted.") { it.remove(prompt.uid) }

    // ---------------------------------------------------------------- Scheduled

    internal fun refreshTasks() = onDisk {
        val read = try { TaskStore(applicationContext).use { it.list() } } catch (_: RuntimeException) { null }
        runOnUiThread { if (read != null) tasks = read; spentVersion++ }
    }

    private fun taskWork(problem: String, work: (TaskStore) -> Unit, done: (List<TaskStore.Task>) -> Unit = {}) = onDisk {
        var full = false
        val read = try { TaskStore(applicationContext).use { work(it); it.list() } }
            catch (refused: IllegalArgumentException) { full = refused.message == "Task capacity reached"; null } catch (_: RuntimeException) { null }
        if (read != null) Tasks.look(applicationContext)
        runOnUiThread {
            if (read == null) failure = if (full) "You can keep up to " + TaskStore.MAX + " tasks. Delete one to make room." else problem
            else { tasks = read; done(read) }
        }
    }

    internal fun editTask(edit: TaskEdit) = leaving { afterInstructions { taskEdit = ready(edit); openPage(Page.TASK) } }
    private fun ready(edit: TaskEdit) = edit.also { one -> one.old?.let { one.may(Tasks.accounts(applicationContext, it.uid)) } }
    internal fun turnTask(task: TaskStore.Task, on: Boolean) = taskWork("This task could not be changed.", { it.turn(task.uid, on, System.currentTimeMillis()) })
    internal fun deleteTask(task: TaskStore.Task) { if (Tasks.running.value == task.uid) Tasks.stop(); taskWork("This task could not be deleted.", { it.remove(task.uid); Tasks.accounts(applicationContext, task.uid, emptySet()) }) { taskEdit = null; openPage(Page.SCHEDULED) } }
    internal fun runTask(task: TaskStore.Task) { failure = null; taskWork("This task could not be started.", { it.ask(task.uid, true) }) }
    internal fun stopTask(task: TaskStore.Task) { if (Tasks.running.value == task.uid) Tasks.stop() else taskWork("This task could not be stopped.", { it.ask(task.uid, false) }) }

    internal fun saveTask(edit: TaskEdit) {
        val schedule = edit.schedule() ?: return
        val uid = edit.old?.uid ?: ChatLibrary.newId()
        val title = edit.title.trim().ifEmpty { ChatLibrary.title(edit.words) }
        failure = null
        val tools = edit.tools
        taskWork("This task could not be saved. Check its name and words.", { it.save(uid, title, edit.words.trim(), schedule, edit.project, edit.fresh, edit.tell, edit.old == null || edit.old.on || edit.old.schedule != schedule, System.currentTimeMillis()); Tasks.accounts(applicationContext, uid, tools) }) { all ->
            if (edit.tell) askForTasks()
            // A new one is shown in the list, where its next time is. A changed one stays open.
            if (edit.old == null || page != Page.TASK) { taskEdit = null; if (page == Page.TASK) openPage(Page.SCHEDULED) } else taskEdit = all.firstOrNull { it.uid == uid }?.let { ready(TaskEdit(it)) }
        }
    }

    /** Only after the person was asked. Before that, saving a task asks. */
    internal fun tasksAreSilent() = !canNotify && (android.os.Build.VERSION.SDK_INT < 33 || preferences().getBoolean("asked_notify", false))
    private fun askForTasks() {
        if (android.os.Build.VERSION.SDK_INT < 33 || canNotify || preferences().getBoolean("asked_notify", false)) return
        preferences().edit().putBoolean("asked_notify", true).apply()
        askNotify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /** True while this chat is on the screen. */
    internal fun showing(chat: String) = foreground && page == Page.CHAT && chatId == chat

    /** A scheduled answer for a chat that may be open here: 0 when it is not, 1 when it was added, 2 when this chat is busy or went on. */
    internal fun takesAnswer(chat: String, size: Int, made: OpenRouterHistory): Int {
        if (chatId != chat || privateChat) return 0
        if (session.snapshot().phase == LocalTurnController.Phase.RUNNING || replaced != null || history.exchanges().size != size) return 2
        history = made
        historyFull = made.full()
        persistChat()
        return 1
    }

    /** A scheduled answer was saved without this screen. Shows it, also when its chat was being opened at that moment. */
    internal fun landed() {
        refreshChats()
        val chat = chatId ?: return
        onDisk {
            val now = try { library.load(chat) } catch (_: Exception) { null } ?: return@onDisk
            runOnUiThread {
                if (chatId == chat && session.snapshot().phase != LocalTurnController.Phase.RUNNING && replaced == null && now.exchanges().size > history.exchanges().size) {
                    history = now; historyFull = now.full(); savedCount = now.exchanges().size; knownChat = chat to now }
            }
        }
    }

    internal fun learned(entry: SmartRouter.Entry) = keepLog(routeLog + entry)

    // ---------------------------------------------------------------- Smart Router

    internal fun spentToday(): Double = if (spentVersion >= 0) day.spent() else 0.0
    private var spentVersion by mutableIntStateOf(0)
    private fun addSpent(cost: Double) { if (day.add(cost)) spentVersion++ }
    internal fun overDayLimit() = automatic && !own() && dayLimit > 0 && spentToday() * 100 >= dayLimit

    internal fun chooseStrongest(level: SmartRouter.Level) { strongest = level; preferences().edit().putString("router_level", level.name).apply() }
    internal fun chooseDayLimit(cents: Int) { dayLimit = cents; preferences().edit().putInt("router_day_limit", cents).apply() }

    private fun keepLog(log: List<SmartRouter.Entry>) {
        routeLog = if (log.size > RouterLog.MAX) log.takeLast(RouterLog.MAX) else log
        val writing = routeLog
        onDisk { try { routerFile.write(writing) } catch (_: IOException) { } }
    }

    internal fun forgetLearned() {
        routeLog = emptyList()
        routed.keys.toList().forEach { id -> routed[id]?.let { routed[id] = Routed(it.choice, null, it.mode, it.place) } }
        onDisk { routerFile.clear() }
    }

    /** Changes what the router remembers about one reply. */
    internal fun rate(id: Long, outcome: SmartRouter.Outcome) {
        val given = routed[id] ?: return
        val entry = given.entry ?: return
        val changed = entry.with(outcome)
        routed[id] = Routed(given.choice, changed, given.mode, given.place)
        keepLog(routeLog.map { if (it === entry) changed else it })
    }

    private fun routedRequest(one: Attempt): OpenRouterRequest {
        val on = one.base.carriesOn()
        if (one.own) return OpenRouterRequest.forServer(usedModel()?.id.orEmpty(), one.text, one.base.recentFor(one.text, maxOf(serverRoom(true) ?: 0, OpenRouterHistory.size(one.text))), one.added.instructions, one.added.sources,
            one.extras, if (on) AddedWords.guide(one.guide) else one.guide)
        val limit = ChatRoom.limit(reach(), one.choice.kind, on)
        return OpenRouterRequest.automatic(one.text, one.base.recentFor(one.text, limit), one.added.instructions, one.added.sources, one.extras,
            one.choice.level, one.choice.avoid, SmartRouter.replyLimit(one.choice.kind, one.guide.isNotEmpty()), if (on) AddedWords.guide(one.guide) else one.guide, true)
            .routedBy(one.mode, if (memory.rules(chatProject).reuse) RouterMode.session(talk) else "").letKeep(dataRule.lets(privateChat, one.mode == RouterMode.FREE)).offering(one.tools)
    }

    /** What the server is like right now, as far as this phone knows. */
    private fun server() = HomeOrAway.Server(usedModel()?.id, usedModel()?.view ?: 0, System.currentTimeMillis() >= serverBackAt, serverMemory?.state == "critical", preferences().getFloat("server_pace", 0f).toDouble())

    private fun place(text: String, base: OpenRouterHistory, kind: SmartRouter.Kind, files: Int, given: List<Attachment>, tools: ToolOffer, stronger: Boolean): HomeOrAway? {
        val away = away1
        away1 = false
        if (!mixed()) return null
        if (away) return HomeOrAway.away(HomeOrAway.Reason.STRONGER)
        val along = base.recentFor(text, ChatRoom.limit(reach(), kind, base.carriesOn()))
        return HomeOrAway.decide(server(), HomeOrAway.Message(kind, OpenRouterHistory.size(text) + along.exchanges().sumOf { OpenRouterHistory.size(it.prompt) + OpenRouterHistory.size(it.reply) }, files,
            given.any { !it.isWords } || along.exchanges().takeLast(3).any { one -> one.given.any { !it.isWords } || one.drawn.isNotEmpty() },
            HomeOrAway.mayNeed(text, tools.items.map { it.serverLabel + ": " + it.tool.title + " " + it.tool.name }), privateChat, stronger), routeLog, overDayLimit())
    }

    /** One of the questions that a reply suggests. */
    internal fun askNext(words: String) {
        if (!idle() || diskBusy || catalogLoading) return
        refreshTurn()
        failure = null
        history = history.settled()
        sendRouted(words, history, clear = false, emptyList(), problem = "That question could not be sent.")
    }

    /** OpenRouter for the newest question, because the person says so. */
    internal fun sendAway() { away1 = true; askAgain() }

    /** Sorts the message, picks a level and sends it. Every reply can say why it went where it did. */
    private fun sendRouted(text: String, base: OpenRouterHistory, clear: Boolean, given: List<Attachment>, stronger: Boolean = false, notModel: String? = null, problem: String, begin: () -> Unit = {}) {
        if (!hasAi()) { failure = AI_OFF; return }
        val own = own()
        if (own && given.any { !it.isWords }) { failure = WORDS_ONLY; return }
        val want = wantInteractive
        val media = given.any { it.isMedia }
        if (media && !own && routerMode == RouterMode.FREE) { failure = "Free Router reads words and pictures only. Choose another Router Mode to send sound or video."; return }
        // A private chat leaves no trace, and a tool server would keep one.
        val tools = if (privateChat || own) ToolOffer.NONE else shelf.offer(chatProject)
        withProject(given, base) { added ->
            try {
                val size = added.sources.sumOf { it.text.toByteArray().size } + given.filter { it.isWords }.sumOf { it.bytes }
                val choice = SmartRouter.choose(text, size, workBefore(base), routeLog, day.ceiling(), overDayLimit(), stronger, notModel?.takeUnless { ServerModels.from(it) })
                val mode = inWords(routerMode.forMessage(choice.kind, false, overDayLimit(), media))
                val place = place(text, base, if (want) SmartRouter.Kind.BUILD else choice.kind, size, given, tools, stronger || ServerModels.from(notModel))
                // Free models cannot take the sounds and videos of earlier messages either. The request then says they were left out.
                val lasting = if (mode == RouterMode.FREE) base.exchanges().flatMap { it.given }.filter { it.isMedia }.map { it.id }.toSet() else emptySet()
                val extras = OpenRouterRequest.Extras(given, added.contents.filterKeys { it !in lasting })
                val one = Attempt(text, base, added, extras, guide(want, base, text, tools), choice, clear, tools, mode, own || place?.home == true, place)
                val request = routedRequest(one)
                attempt = one
                switches = 0
                begin()
                reviewedPrompt = text
                pending = request
                approve(request, text, clear)
            } catch (_: RuntimeException) {
                attempt = null
                clearReview()
                failure = problem
            }
        }
    }

    /** Tries once or twice more when a message got no answer at all. True when it did. */
    private fun switchModel(): Boolean {
        val one = attempt ?: return false
        if (one.own) return passOn(one)
        // Once a tool was used, sending the message again could do the same thing twice.
        if (toolTurn?.uses?.isNotEmpty() == true) return false
        if (switches >= 2) return passOn(one)
        if (!foreground || !automatic || shown.id <= switchedFrom || shown.reply.isNotEmpty()) return false
        // Free models can be busy or used up. Only when the choice was left to the app does it go on to a low-cost one.
        val free = one.mode == RouterMode.FREE
        if (free && (one.mode.instead(routerMode) == null || shown.failure !in setOf(LocalTurnController.Failure.NO_ELIGIBLE_MODEL, LocalTurnController.Failure.GATEWAY_RATE_LIMITED,
                LocalTurnController.Failure.GATEWAY_UNAVAILABLE, LocalTurnController.Failure.EMPTY_REPLY))) return false
        val choice = (if (free) one.choice.switched(false) else nextTry(one.choice, shown.failure, day)) ?: return passOn(one)
        switchedFrom = shown.id
        switches++
        val next = Attempt(one.text, one.base, one.added, one.extras, one.guide, choice, one.clear, one.tools, if (free) RouterMode.SMART else one.mode)
        return try {
            val request = routedRequest(next)
            attempt = next
            reviewedPrompt = next.text
            pending = request
            approve(request, next.text, clearDraft = false)
            session.snapshot().phase == LocalTurnController.Phase.RUNNING
        } catch (_: RuntimeException) { clearReview(); false }
    }

    /**
     * Left to the app, a message that got no answer at all may go to the other AI, once. Never a private one from the
     * server to OpenRouter, and never after a tool was used.
     */
    private fun passOn(one: Attempt): Boolean {
        if (one.own) serverBackAt = System.currentTimeMillis() + if (shown.failure == LocalTurnController.Failure.MODEL_LOADING) 30_000 else 120_000
        if (!mixed() || one.passed || !foreground || shown.id <= switchedFrom || shown.reply.isNotEmpty() || toolTurn?.uses?.isNotEmpty() == true) return false
        if (one.own && privateChat) return false
        val home = !one.own
        // The server can only take over what it can read.
        if (home && (System.currentTimeMillis() < serverBackAt || one.extras.given.any { !it.isWords } || !HomeOrAway.fits(usedModel()?.view ?: 0, OpenRouterHistory.size(one.text), one.added.sources.sumOf { it.text.toByteArray().size } + one.extras.given.sumOf { it.bytes }))) return false
        switchedFrom = shown.id
        val mode = if (home) one.mode else inWords(routerMode.forMessage(one.choice.kind, false, overDayLimit()))
        val next = Attempt(one.text, one.base, one.added, one.extras, one.guide, one.choice, one.clear, if (home) ToolOffer.NONE else one.tools, mode, home,
            if (home) HomeOrAway.home(HomeOrAway.Reason.OTHERS_DOWN) else HomeOrAway.away(if (shown.failure == LocalTurnController.Failure.CONTEXT_FULL) HomeOrAway.Reason.LONG else HomeOrAway.Reason.BUSY), true)
        return try {
            val request = routedRequest(next)
            attempt = next
            switches = 0
            reviewedPrompt = next.text
            pending = request
            approve(request, next.text, clearDraft = false)
            session.snapshot().phase == LocalTurnController.Phase.RUNNING
        } catch (_: RuntimeException) { clearReview(); false }
    }

    /** Remembers how a finished message went. A private chat keeps the reasons on screen and nothing else. */
    private fun remember(id: Long?, outcome: SmartRouter.Outcome) {
        val one = attempt ?: return
        attempt = null
        val run = turnCall?.run()
        day.answered()
        if (one.own) {
            serverBackAt = 0
            val entry = if (privateChat) null else SmartRouter.Entry(System.currentTimeMillis(), one.choice.kind, one.choice.level, ServerModels.answered(run?.model?.ifEmpty { null } ?: askedModel ?: "model"), 0.0, outcome)
            if (id != null && one.place != null) routed[id] = Routed(one.choice, entry, one.mode, one.place)
            if (entry != null) keepLog(routeLog + entry)
            return
        }
        addSpent(run?.cost ?: 0.0)
        // What a free model did says nothing about how strong a paid one must be.
        val entry = if (privateChat || one.mode == RouterMode.FREE) null else SmartRouter.Entry(System.currentTimeMillis(), one.choice.kind, one.choice.level,
            run?.model.orEmpty(), run?.cost ?: OpenRouterRun.UNKNOWN.toDouble(), outcome)
        if (id != null) routed[id] = Routed(one.choice, entry, one.mode, one.place)
        if (entry != null) keepLog(routeLog + entry)
    }

    internal fun offerBackup() { openPage(Page.SETTINGS); clearPhrase(); backupOpen = true }

    private fun beginNext() {
        val project = nextProject
        resetKeepingDraft()
        chatProject = project
        chatFrom = if (project == 0L) Page.HOME else Page.PROJECT
        submit()
    }

    /** One tap sends when the model is automatic. An exact model is always reviewed first. */
    internal fun submit() { if (makesPicture()) sendImage() else if (automatic) sendAutomatic() else prepareReview() }

    // ---------------------------------------------------------------- Router Mode

    internal fun chooseMode(mode: RouterMode) { routerMode = mode; automatic = true; wordsInstead = false; preferences().edit().putString("router_mode", mode.name).apply() }

    /** Words are never answered by the picture address, for example when an earlier question is asked again. */
    private fun inWords(mode: RouterMode) = if (mode.slug == null) RouterMode.SMART else mode

    /** Whether the message in the box would be answered with a picture. */
    internal fun makesPicture() = canDraw() && (wantImage || routerMode == RouterMode.IMAGE || offersPicture() && !wordsInstead)
    /** The app itself would choose the Image Router for what is typed. */
    internal fun offersPicture() = canDraw() && !wantImage && !wantInteractive && routerMode == RouterMode.PICK && !overDayLimit() && attached.all { it.isPicture } && ImageRequest.wanted(prompt)

    // ---------------------------------------------------------------- Adding while an answer is written

    internal fun canAdd() = automatic && shown.phase == LocalTurnController.Phase.RUNNING && imageCall == null && attempt != null

    /** Puts what is typed into the answer being written. The writing goes on; nothing on the screen is lost. */
    internal fun addNow() {
        val words = prompt.trim()
        if (words.isEmpty() || !foreground || diskBusy || !canAdd()) return
        // It finished a moment ago, so this is simply the next message.
        if (session.snapshot().phase != LocalTurnController.Phase.RUNNING) { refreshTurn(); submit(); return }
        // A tool may be changing something. Cutting in could do it twice, so the words wait for the answer to end.
        if (held != null || shelf.using != null || shelf.question != null || toolTurn?.uses?.isNotEmpty() == true) {
            held = held?.let { AddedWords.together(it, words) } ?: words
            prompt = ""
            return
        }
        weave(words)
    }

    private fun weave(words: String) {
        val one = attempt ?: return
        val now = session.snapshot()
        val on = AddedWords.way(now.reply) == AddedWords.Way.CONTINUE
        val next: Attempt
        val request: OpenRouterRequest
        try {
            val base = if (!on) one.base else one.base.appendNext(LocalTurnController.Snapshot(now.id, LocalTurnController.Phase.COMPLETE, one.text, AddedWords.settled(now.reply), null),
                turnCall?.run(), one.extras.given).cut()
            require(!on || !base.full())
            next = Attempt(if (on) words else AddedWords.together(one.text, words), base, one.added,
                if (on) OpenRouterRequest.Extras(emptyList(), one.extras.contents) else one.extras, one.guide, one.choice, false, one.tools, one.mode, one.own, one.place, one.passed)
            request = routedRequest(next)
        } catch (_: RuntimeException) { failure = "That is too long to add to this answer. Send it when the answer is done."; return }
        session.cancel(now.id)
        if (on) { history = next.base; if (sending > 0) filesSent[history.exchanges().last().id] = sending; if (replaced == null) persistChat() }
        attempt = next
        switches = 0
        prompt = ""
        reviewedPrompt = next.text
        pending = request
        approve(request, next.text, clearDraft = false)
        if (session.snapshot().phase != LocalTurnController.Phase.RUNNING && prompt.isBlank()) prompt = words
    }

    /** After the answer a tool was used for: what was added becomes the next message, or goes back to the box. */
    private fun sendHeld() {
        val words = held ?: return
        if (session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        held = null
        val own = prompt.isBlank()
        if (own) prompt = words
        if (foreground && idle() && replyKept && !historyFull && session.snapshot().phase == LocalTurnController.Phase.COMPLETE)
            sendRouted(words, history, clear = own, emptyList(), problem = "What you added could not be sent.")
        else if (!own) prompt = AddedWords.together(words, prompt)
    }

    // ---------------------------------------------------------------- Pinned projects

    private fun keepPins(next: List<String>) { pins = next; preferences().edit().putString("project_pins", PinnedProjects.write(next)).apply() }
    internal fun isPinned(project: WorkspaceStore.Project) = project.uid in pins
    internal fun turnPin(project: WorkspaceStore.Project) {
        // A project that is gone takes up no room.
        val here = projects.orEmpty().map { it.uid }
        val next = PinnedProjects.toggled(pins.filter { it in here }, project.uid, pinLimit)
        if (next == null) notice = "$pinLimit projects are pinned already. Unpin one" + (if (pinLimit < PinnedProjects.MOST) ", or allow more in Settings." else ".") to true
        else { keepPins(next); notice = null }
    }
    /** Pinned ones first, in the order they were pinned, then the others by when they were last opened. */
    internal fun sortedProjects(): Pair<List<WorkspaceStore.Project>, List<WorkspaceStore.Project>> {
        val all = projects.orEmpty()
        val top = PinnedProjects.shown(pins, all.map { it.uid }, pinLimit)
        return top.mapNotNull { uid -> all.firstOrNull { it.uid == uid } } to all.filter { it.uid !in top }.sortedByDescending { lastOpened(it.id) }
    }

    internal fun chooseQuality(one: ImageRequest.Quality) { imageQuality = one; preferences().edit().putString("image_quality", one.name).apply() }
    internal fun chooseShape(one: ImageRequest.Shape) { imageShape = one; preferences().edit().putString("image_shape", one.name).apply() }

    private fun sendImage() {
        if (!foreground || diskBusy || catalogLoading || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        refreshTurn()
        failure = null
        if (!hasAi()) { failure = AI_OFF; return }
        if (attached.any { !it.isPicture }) { failure = "A picture can be made from words and other pictures, not from files, sound or video."; return }
        if (attached.size > ImageRequest.MAX_REFERENCES) { failure = "Up to ${ImageRequest.MAX_REFERENCES} pictures can be used to make a new one."; return }
        if (prompt.isBlank()) { failure = "Say what the picture should show."; return }
        makeImage(prompt.trim(), attached, clear = true)
    }

    /** One picture, made by the first model of the chosen level that is available. It is not tried again by itself. */
    private fun makeImage(text: String, given: List<Attachment>, clear: Boolean, begin: () -> Unit = {}) {
        try {
            val quality = if (overDayLimit()) ImageRequest.Quality.LOW else imageQuality
            val request = ImageRequest(text, quality, imageShape, given.map { carried.getValue(it.id) }, dataRule.lets(privateChat, false))
            val call = ImageCall(request, ::nextLease, worker, stopper) { bytes ->
                try { imageMade = Pictures.made(bytes, "Picture.jpg"); true } catch (_: Exception) { false } }
            begin()
            attempt = null; toolTurn = null; turnCall = null; shelf.forgetUses()
            imageMade = null; imageCall = call
            sending = 0; givenNow = given
            turnStartedAt = android.os.SystemClock.elapsedRealtime(); elapsed = 0
            session.start(text, call)
            refreshTurn()
            if (shown.phase == LocalTurnController.Phase.RUNNING) {
                if (clear) { prompt = ""; attached = emptyList(); wantImage = false; wordsInstead = false }
                modeNow = RouterMode.IMAGE
                failure = null; page = Page.CHAT; askOnce()
            }
        } catch (_: RuntimeException) {
            replaced?.let { history = it; historyFull = it.full(); replaced = null }
            failure = "That picture could not be asked for. Shorten the words, or check the connection in Settings, under AI."
        }
    }

    /** Puts a picture back into the message box so that the next message can change it. */
    internal fun changePicture(what: Attachment) {
        viewing = null; viewingFrom = null
        if (session.snapshot().phase == LocalTurnController.Phase.RUNNING || attached.size >= Attachment.MAX) return
        val next = { if (attached.none { it.id == what.id }) attached = attached + what; wantImage = true; wantInteractive = false; page = Page.CHAT }
        if (what.id in carried) next() else carryAgain(listOf(what)) { next() }
    }

    internal fun makingPicture() = imageCall != null

    private var pictureCopy: Pair<String?, Attachment>? = null
    internal fun exportPicture(chat: String?, what: Attachment) { pictureCopy = chat to what; picker { if (what.isVideo) saveVideo.launch("GoreeCloud-AI-video.mp4") else savePicture.launch("GoreeCloud-AI-picture.jpg") } }
    private fun finishPicture(uri: android.net.Uri?) {
        val (chat, what) = pictureCopy ?: return
        pictureCopy = null
        if (uri == null) return
        val held = carried[what.id]
        val kind = if (what.isVideo) "video" else "picture"
        fileTask("Saving the $kind…") {
            try {
                val bytes = held ?: chatFiles.get(chat ?: throw IOException("Not saved"), what)
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                (if (what.isVideo) "Video saved." else "Picture saved.") to false
            } catch (_: Exception) { discard(uri); "The $kind could not be saved. Try again." to true }
        }
    }

    internal fun project() = projects?.firstOrNull { it.id == chatProject }
    internal fun viewedProject() = projects?.firstOrNull { it.id == viewed }

    /** The color the whole app wears right now, or null for its own. */
    private fun room(): String? = when (page) {
        Page.EDIT -> editor?.color
        Page.PROJECT, in OWN_PAGES -> viewedProject()?.color
        Page.CHAT -> project()?.color
        else -> null
    }

    internal fun openProject(id: Long, at: Tab = Tab.CHATS) {
        if (viewed != id) { files = null; newInstructions = null }
        viewed = id
        tab = at
        notice = null
        failure = null
        libraryStatus = null
        page = if (viewedProject() == null) Page.PROJECTS else Page.PROJECT
        if (page == Page.PROJECT) preferences().edit().putLong("opened.$id", System.currentTimeMillis()).apply()
        loadFiles()
    }

    /** Home lists the projects used most recently first. Ones not opened since this began keep their order. */
    internal fun lastOpened(id: Long) = preferences().getLong("opened.$id", 0L)

    internal fun leaveChat() {
        notice = null
        failure = null
        if (chatFrom != Page.PROJECT) page = chatFrom
        else if (viewedProject() != null) { page = Page.PROJECT; loadFiles() } else page = Page.HOME
    }

    /** Runs only once changed instructions are saved or dropped on purpose. */
    internal fun afterInstructions(next: () -> Unit) { if (newInstructions == null) next() else leaveInstructions = next }

    internal fun startEditor(existing: WorkspaceStore.Project?) {
        editor = if (existing == null) ProjectEdit(null, RoomColors.next(projects.orEmpty().map { it.color }))
            else ProjectEdit(existing, existing.color)
        notice = null
        failure = null
        page = Page.EDIT
    }

    internal fun leaveEditor() {
        page = if (editor?.existing != null) Page.PROJECT else Page.PROJECTS
        editor = null
        failure = null
    }

    /** Everything about projects runs on the disk thread and is read back before it is shown. */
    private fun projectTask(problem: String, task: (WorkspaceStore) -> Unit, done: () -> Unit) {
        if (diskBusy) { sayBusy(); return }
        diskBusy = true
        onDisk {
            var refused: String? = null
            val known = try { WorkspaceStore(applicationContext).use { task(it); it.projects() } }
                catch (invalid: IllegalArgumentException) { refused = invalid.message; null } catch (_: Exception) { null }
            runOnUiThread {
                diskBusy = false
                if (known == null) failure = if (refused == "Project capacity reached") "You can keep up to 64 projects. Delete one to make room." else problem
                else { projects = known; failure = null; done() }
            }
        }
    }

    internal fun saveEditor() {
        val edit = editor ?: return
        val old = edit.existing
        var id = old?.id ?: 0L
        projectTask("This project could not be saved. Use a one-line name.", { store ->
            if (old == null) {
                WorkspaceRules.text(edit.description, 2_048, false)
                id = store.create(edit.name)
                store.update(id, 0, edit.name, edit.description, "", "", edit.glyph, edit.color, "system")
            } else store.update(id, old.revision, edit.name, edit.description, old.instructions, old.model, edit.glyph, edit.color, old.theme)
        }) { editor = null; openProject(id) }
    }

    internal fun saveInstructions(next: () -> Unit = {}) {
        val project = viewedProject() ?: return
        val text = newInstructions ?: return
        projectTask("These instructions could not be saved. They may be too long.", { store ->
            store.update(project.id, project.revision, project.name, project.description, text, project.model, project.glyph, project.color, project.theme)
        }) { newInstructions = null; next() }
    }

    private fun deleteProject(project: WorkspaceStore.Project) {
        deletingProject = null
        if (!idle()) { sayBusy(); return }
        val inside = chats.filter { it.project == project.id }
        projectTask("This project could not be fully deleted. Try again.", { store ->
            // Its chats are kept, so they leave first. The project itself goes last.
            inside.forEach { library.move(it.id, 0) }
            projectFiles.removeAll(project.id)
            TaskStore(applicationContext).use { it.leave(project.id) }
            MemoryStore(applicationContext).use { it.leave(project.id) }
            store.remove(project.id)
        }) { preferences().edit().remove("opened.${project.id}").remove("prompts.${project.id}").apply(); chosenPrompts = null; shelf.cache.clear(project.id); memory.load(); keepPins(PinnedProjects.without(pins, project.uid)); if (chatProject == project.id) chatProject = 0L; page = Page.PROJECTS; refreshChats() }
    }

    private fun loadFiles() {
        val id = viewed
        onDisk {
            val listing = try { projectFiles.list(id) } catch (_: Exception) { null }
            runOnUiThread { if (viewed == id) { files = listing; if (listing == null) libraryStatus = "This project's files are unavailable right now." } }
        }
    }

    internal fun sentBytes() = files?.items.orEmpty().filter { it.on }.sumOf { it.bytes }

    internal fun chooseFiles() { if (!diskBusy) picker { pickFiles.launch(arrayOf("*/*")) } }

    /** Only the words are kept. A file that would not fit in a message is added switched off. */
    private fun addFiles(chosen: List<android.net.Uri>) {
        val project = viewed
        if (chosen.isEmpty() || project <= 0) return
        fileTask(if (chosen.size == 1) "Reading the file…" else "Reading ${chosen.size} files…") {
            val problems = ArrayList<String>()
            var room = OpenRouterRequest.MAX_SOURCE_BYTES - projectFiles.list(project).items.filter { it.on }.sumOf { it.bytes }
            chosen.take(ProjectFiles.MAX_FILES).forEach { uri ->
                val name = fileName(uri)
                try {
                    val read = contentResolver.openInputStream(uri)!!.use { FileText.read(it, name) }
                    val size = read.text.toByteArray().size
                    if (projectFiles.add(project, name, read.kind, read.text, size <= room).on) room -= size
                } catch (refused: FileText.Refused) { problems += "$name: ${refused.message}" }
                catch (_: Exception) { problems += "$name could not be added." }
            }
            runOnUiThread { loadFiles() }
            if (problems.isEmpty()) null else problems.take(3).joinToString("\n") to true
        }
    }

    private fun fileName(uri: android.net.Uri): String {
        val found = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: Exception) { null }
        return ProjectFiles.name(found ?: "File")
    }

    private fun filesTask(problem: String, task: () -> Unit) {
        if (diskBusy) { sayBusy(); return }
        diskBusy = true
        onDisk {
            val worked = try { task(); true } catch (_: Exception) { false }
            runOnUiThread { diskBusy = false; libraryStatus = if (worked) null else problem; loadFiles() }
        }
    }

    internal fun turnFile(item: ProjectFiles.Item, on: Boolean) = filesTask("That file could not be changed.") { projectFiles.turn(item, on) }
    internal fun removeUnreadable() { val id = viewed; filesTask("Those files could not be removed.") { projectFiles.removeUnreadable(id) } }
    internal fun removeFile(item: ProjectFiles.Item) { openFile = null; filesTask("That file could not be removed.") { projectFiles.remove(item) } }
    internal fun showFile(item: ProjectFiles.Item) = onDisk {
        val text = try { projectFiles.text(item) } catch (_: Exception) { null }
        runOnUiThread { if (text == null) libraryStatus = "That file could not be read." else if (foreground) openFile = item to text }
    }

    private class Added(val instructions: String, val sources: List<OpenRouterRequest.Source>, val contents: Map<String, ByteArray>)

    /**
     * Reads what this chat's project adds, straight from storage, so an edit made a moment ago always counts.
     * If any of it cannot be read, the message is held. It is never sent without it.
     */
    private fun withProject(given: List<Attachment>, base: OpenRouterHistory, send: (Added) -> Unit) {
        val id = chatProject
        val before = base.exchanges().takeLast(40).flatMap { it.given }
        val held = (given + before).mapNotNull { one -> carried[one.id]?.let { one.id to it } }.toMap()
        if (id == 0L && before.isEmpty()) { send(Added("", emptyList(), held)); return }
        val chat = chatId
        diskBusy = true
        onDisk {
            var problem = "This chat's project could not be read, so nothing was sent. You can move the chat out of it in the chat's menu."
            // An earlier picture that cannot be read is named as left out. One given now is never skipped silently.
            val contents = HashMap(held)
            if (chat != null) before.forEach { one -> if (one.id !in contents) try { contents[one.id] = chatFiles.get(chat, one) } catch (_: IOException) { } }
            val added = if (id == 0L) Added("", emptyList(), contents) else try {
                val instructions = WorkspaceStore(applicationContext).use { it.read(id).instructions }
                problem = "A file in this project could not be read, so nothing was sent. Check the project's files."
                val listing = projectFiles.list(id)
                if (listing.unreadable > 0) throw IOException("Unreadable")
                Added(instructions, listing.items.filter { it.on }.map { OpenRouterRequest.Source(it.name, projectFiles.text(it)) }, contents)
            } catch (_: Exception) { null }
            runOnUiThread {
                diskBusy = false
                if (foreground && chatProject == id) { if (added == null) failure = problem else send(added) }
            }
        }
    }

    private fun refreshTurn() {
        shown = session.snapshot()
        answeredBy = imageCall?.model() ?: turnCall?.answeredModel()
        if (shown.phase == LocalTurnController.Phase.RUNNING)
            elapsed = ((android.os.SystemClock.elapsedRealtime() - turnStartedAt) / 1000).toInt()
        // How quickly the server reads, so that nobody is kept waiting for minutes next time.
        val asked = attempt
        if (asked?.own == true && shown.reply.isNotEmpty() && firstWordOf != shown.id) {
            firstWordOf = shown.id
            val bytes = OpenRouterHistory.size(asked.text) + asked.base.recentFor(asked.text, serverRoom(true) ?: 0).exchanges().sumOf { OpenRouterHistory.size(it.prompt) + OpenRouterHistory.size(it.reply) } +
                asked.added.sources.sumOf { it.text.toByteArray().size } + asked.extras.given.sumOf { it.bytes }
            val before = preferences().getFloat("server_pace", 0f).toDouble()
            val now = HomeOrAway.pace(before, bytes, (android.os.SystemClock.elapsedRealtime() - turnStartedAt) / 1000.0)
            if (now != before) preferences().edit().putFloat("server_pace", now.toFloat()).apply()
        }
        if (shown.phase == LocalTurnController.Phase.COMPLETE && shown.id > recordedId) {
            recordedId = shown.id
            try {
                val drawn = imageMade.takeIf { imageCall != null }
                drawn?.let { (one, content) -> carried[one.id] = content }
                history = history.appendNext(shown, turnRun(), givenNow, toolTurn?.uses?.toList().orEmpty(), listOfNotNull(drawn?.first))
                if (imageCall != null) addSpent(turnRun()?.cost ?: 0.0)
                imageMade = null
                remember(history.exchanges().last().id, SmartRouter.Outcome.KEPT)
                if (!privateChat) memory.learn(history.exchanges().last().id, chatProject, shown.reply, toolTurn?.uses?.any { it.reached() } == true)
                if (sending > 0) history.exchanges().lastOrNull()?.let { filesSent[it.id] = sending }
                replaced = null
                replyKept = true
                persistChat()
            } catch (_: IllegalArgumentException) {
                replyKept = false
            }
            historyFull = history.full()
        }
        if (shown.phase == LocalTurnController.Phase.FAILED && attempt != null) {
            if (switchModel()) return
            // Only answers that broke say something about a level. A dropped connection or a busy service does not.
            if (shown.failure == LocalTurnController.Failure.EMPTY_REPLY || shown.failure == LocalTurnController.Failure.INVALID_REPLY ||
                shown.failure == LocalTurnController.Failure.INCOMPLETE_REPLY) remember(null, SmartRouter.Outcome.BROKEN) else attempt = null
        }
        if (shown.phase == LocalTurnController.Phase.FAILED) shown.failure?.let { if (shown.id != failedId) { failedId = shown.id; ReportDraft.failed(applicationContext, it) } }
        if (shown.phase == LocalTurnController.Phase.CANCELLED) attempt = null
        // Paid for even when the picture could not be used.
        if (shown.phase == LocalTurnController.Phase.FAILED && imageCall != null && shown.id != countedImage) { countedImage = shown.id; addSpent(imageCall?.run()?.cost ?: 0.0) }
        if (held != null && shown.phase != LocalTurnController.Phase.RUNNING) clock.post(::sendHeld)
        if (keepUnfinishedTools()) return
        val earlier = replaced
        if (earlier != null && shown.phase != LocalTurnController.Phase.RUNNING && shown.phase != LocalTurnController.Phase.IDLE) {
            // The new attempt did not finish or could not be kept. Put the earlier reply back.
            replaced = null
            failure = if (shown.phase == LocalTurnController.Phase.CANCELLED) "Stopped. The earlier reply is unchanged."
                else explain(shown.failure, modeNow) + " The earlier reply is unchanged."
            session.clear()
            shown = session.snapshot()
            recordedId = shown.id
            replyKept = true
            history = earlier
            historyFull = earlier.full()
        }
    }

    private var countedImage = 0L
    private var failedId = 0L

    /** When a tool may have done something, the chat keeps that even if the reply itself did not finish. */
    private fun keepUnfinishedTools(): Boolean {
        val uses = toolTurn?.uses?.toList().orEmpty()
        val stopped = shown.phase == LocalTurnController.Phase.CANCELLED
        if (privateChat || (!stopped && shown.phase != LocalTurnController.Phase.FAILED) || shown.id <= recordedId || uses.none { it.reached() }) return false
        recordedId = shown.id
        toolTurn = null
        val why = if (stopped) "You stopped this reply." else explain(shown.failure, modeNow)
        val said = shown.reply.trimEnd() + (if (shown.reply.isBlank()) "" else "\n\n") + "$why Tools were used before that. They are listed here."
        try {
            // An earlier reply that was being replaced stays, because this one is not a better answer.
            val base = replaced ?: history
            history = base.appendNext(LocalTurnController.Snapshot(shown.id, LocalTurnController.Phase.COMPLETE, shown.prompt, said, null), turnCall?.run(), givenNow, uses)
        } catch (_: IllegalArgumentException) { return false }
        replaced = null
        historyFull = history.full()
        session.clear()
        shown = session.snapshot()
        recordedId = shown.id
        replyKept = true
        persistChat()
        return true
    }

    /**
     * Asks the newest question again, leaving out the model that just answered. Both attempts are billed; only
     * the new reply is kept if it finishes.
     */
    internal fun askAgain(stronger: Boolean = false) {
        if (!idle() || !automatic) return
        refreshTurn()
        failure = null
        val unfinished = shown.phase == LocalTurnController.Phase.FAILED || shown.phase == LocalTurnController.Phase.CANCELLED
        val latest = history.exchanges().lastOrNull()
        val text = if (unfinished) shown.prompt else latest?.prompt ?: return
        val given = if (unfinished) givenNow else latest?.given.orEmpty()
        // What was given is read again from storage when this chat was opened from the list.
        if (given.any { it.id !in carried }) { carryAgain(given) { askAgain(stronger) }; return }
        val base = if (unfinished) history else history.withoutLatest()
        if (if (unfinished) imageCall != null else latest?.drawn?.isNotEmpty() == true) {
            makeImage(text, given, clear = false) { if (!unfinished) { replaced = history; history = base; historyFull = false } }
            return
        }
        if (!unfinished && latest != null) {
            val said = routed[latest.id]?.entry?.outcome
            if (said == SmartRouter.Outcome.KEPT) rate(latest.id, SmartRouter.Outcome.REPLACED)
        }
        sendRouted(text, base, clear = false, given, stronger, if (unfinished) null else latest?.run?.model, "That message could not be sent again.") {
            if (!unfinished) { replaced = history; history = base; historyFull = false }
        }
    }

    /** The message sent last went to the person's own server. */
    internal var ownNow by mutableStateOf(false)
    /** The model of that server, before it said itself who answers. */
    internal var askedModel: String? = null

    internal fun explain(problem: LocalTurnController.Failure?, mode: RouterMode? = null, own: Boolean = ownNow) = explained(problem, mode, own, dataRule != DataRule.NEVER && !privateChat)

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
        talk = ChatLibrary.newId()
        held = null
        chatTitle = ""
        chatProject = 0L
        filesSent.clear()
        savedCount = 0
        turnCall = null
        imageCall = null
        imageMade = null
        answeredBy = null
        recordedId = shown.id
        replaced = null
        attempt = null
        routed.clear()
        why = null
        privateChat = false
        roomOpen = false
        roomTold = ChatRoom.State.OPEN
        beside = null
        prompt = ""
        attached = emptyList()
        givenNow = emptyList()
        wantInteractive = false
        wantImage = false
        carried.keys.forEach { pictures.remove(it); pictures.remove("$it+"); missing.remove(it) }
        carried.clear()
        pdfs = emptyList()
        waves.clear()
        player.stop()
        answers.clear()
        failure = null
        notice = null
        resetReview = null
    }

    /** Leaves the chat but keeps what is in the message box, with its pictures and files. */
    private fun resetKeepingDraft() {
        val words = draft
        val waiting = attached
        val papers = pdfs
        val contents = waiting.mapNotNull { one -> carried[one.id]?.let { one.id to it } }
        val want = wantInteractive
        val picture = wantImage
        resetConversation()
        wantImage = picture
        draft = words
        attached = waiting
        pdfs = papers
        carried.putAll(contents)
        wantInteractive = want
    }

    internal fun stopTurn() {
        session.cancel(session.snapshot().id)
        refreshTurn()
    }

    private fun approve(review: OpenRouterRequest, text: String = prompt, clearDraft: Boolean = true) {
        if (!foreground || diskBusy || catalogLoading || pending !== review || session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        val submitted = reviewedPrompt
        clearReview()
        try {
            review.requirePrompt(text)
            val turn = OwnAi.call(line(), review, worker, stopper)
            ownNow = review.own
            askedModel = if (review.own) usedModel()?.id else null
            shelf.forgetUses()
            toolTurn = if (review.tools.isEmpty()) null else shelf.Turn(review.tools, chatProject).also { turn.withTools(it, ::nextLease) }
            turnCall = turn
            imageCall = null
            sending = review.sources.size
            givenNow = review.given
            turnStartedAt = android.os.SystemClock.elapsedRealtime()
            elapsed = 0
            session.start(submitted, turn)
            refreshTurn()
            if (shown.phase != LocalTurnController.Phase.FAILED) {
                if (clearDraft) { prompt = ""; attached = emptyList(); pdfs = emptyList(); wantInteractive = false; wordsInstead = false }
                attempt?.let { modeNow = it.mode }
                includeHistory = false
            }
            if (shown.phase == LocalTurnController.Phase.RUNNING) { failure = null; page = Page.CHAT; askOnce() }
        } catch (_: RuntimeException) {
            replaced?.let { history = it; historyFull = it.full(); replaced = null }
            failure = "Could not send. Check the connection in Settings, under AI."
        }
    }

    /** For the next step of the same message, also while the person is away. Called on the network thread. */
    private fun nextLease(): OpenRouterTurnCall.CredentialLease =
        OwnAi.Line(line(), GoreeAiProvider.OpenRouter)

    internal fun openServer(id: Long) { openedServer = id; openPage(Page.SERVER) }
    internal fun openTools(id: Long) { openedServer = id; openPage(Page.EACH_TOOL) }
    /** Whose permissions the page of a service shows. */
    internal var pickedAccount by mutableLongStateOf(0L)
    internal var openedService by mutableStateOf(ToolService.DESKTOP)
    internal fun openService(one: ToolService) { openedService = one; openPage(Page.SERVICE) }
    internal fun keepTool(got: ToolSigning.Got) {
        if (!ToolSigning.claim(got)) return
        val failed = { ToolSigning.taken(got, false) }
        val service = got.wish.service
        if (got.wish.again != 0L) shelf.again(got.wish.again, got, { ToolSigning.taken(got, true) }, failed)
        else if (service == null) failed()
        else shelf.connect(service, got.wish.account, got.wish.on, null, got, { ToolSigning.taken(got, true); if (page == Page.CONNECT) openConnected(service, it) }, failed)
    }
    /** The page of what was just connected. Mesh has one account, so it opens that. */
    internal fun openConnected(service: ToolService, id: Long) = if (service == ToolService.MESH) openServer(id) else openService(service)
    internal fun startConnect(one: ToolService) { openedService = one; shelf.problem = null; ToolSigning.cancel(); openPage(Page.CONNECT) }

    /** One tap. The key setup screen already stated where messages go, who pays and the price limit. */
    private fun sendAutomatic() {
        if (!foreground || diskBusy || catalogLoading ||
            session.snapshot().phase == LocalTurnController.Phase.RUNNING) return
        refreshTurn()
        failure = null
        history = history.settled()
        sendRouted(words(), history, clear = true, attached, problem = "That message is empty, too long, or has unsupported characters.")
    }

    /** A picture or file sent without words still needs a question. It shows in the chat like any other. */
    private fun words() = when {
        prompt.isNotBlank() || attached.isEmpty() -> prompt
        attached.all { it.isSound } -> if (attached.all { it.name == SPOKEN }) "Answer what I say in this recording." else "What do you hear in this?"
        attached.any { it.isSound } -> if (attached.any { it.name == SPOKEN }) "Answer what I say in the recording." else "What do you see and hear?"
        attached.size == 1 && attached[0].isVideo -> "What happens in this video?"
        attached.any { it.isVideo } -> "What do these show?"
        attached.any { one -> one.isPicture && pdfs.none { one.id in it.ids } } -> if (attached.count { it.isPicture } == 1) "What does this picture show?" else "What do these pictures show?"
        else -> "Summarize this."
    }

    // ---------------------------------------------------------------- Speaking, listening and playing

    internal fun withMicrophone(then: () -> Unit) {
        failure = null
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) then()
        else { afterMic = then; askMic.launch(android.Manifest.permission.RECORD_AUDIO) }
    }

    /** Opens the microphone for one message. */
    internal fun speak() = withMicrophone {
        player.stop()
        if (!ear.start()) failure = "The microphone could not be opened. Another app may be using it."
    }

    private fun together(words: String) = listOf(prompt.trim(), words).filter { it.isNotEmpty() }.joinToString(" ")
    private fun sendTo(target: Long?) { if (target == null) submit() else startIn(target) }

    internal fun sendSpoken(target: Long?) = ear.finish { words ->
        if (words.isEmpty() && own()) { ear.close(); failure = NO_WORDS } else if (words.isEmpty()) sendSound(target) else { prompt = together(words); ear.close(); sendTo(target) }
    }

    /** Puts the words into the message box, to change them first. */
    internal fun editSpoken() = ear.finish { words ->
        if (words.isNotEmpty()) prompt = together(words)
        ear.close()
        clock.post { try { composerFocus.requestFocus() } catch (_: IllegalStateException) { } }
    }

    internal fun sendSound(target: Long?) {
        val wav = ear.sound()
        ear.close()
        if (wav == null) { failure = "Nothing was heard."; return }
        if (attach(wav)) sendTo(target)
    }

    private fun attach(wav: ByteArray): Boolean {
        if (attached.size >= Attachment.MAX) { failure = "One message holds up to ${Attachment.MAX} things. Remove one to add this recording."; return false }
        if (attached.filter { it.isMedia }.sumOf { it.bytes } + wav.size > OpenRouterRequest.MAX_MEDIA_BYTES) { failure = "That is too much sound and video for one message."; return false }
        val one = Attachment.sound(SPOKEN, wav)
        carried[one.id] = wav
        attached = attached + one
        return true
    }

    /** What an attachment holds, from this message or from storage. */
    internal fun content(chat: String?, what: Attachment, then: (ByteArray?) -> Unit) {
        carried[what.id]?.let { then(it); return }
        onDisk {
            val read = try { chatFiles.get(chat ?: throw IOException("Not saved"), what) } catch (_: IOException) { null } catch (_: OutOfMemoryError) { null }
            runOnUiThread { if (read == null && what.id !in missing) missing += what.id; then(read) }
        }
    }

    internal fun hear(chat: String?, what: Attachment) {
        if (player.on == what.id) player.toggle() else content(chat, what) { if (it != null && foreground) player.sound(what.id, it) }
    }

    internal fun loadWave(chat: String?, what: Attachment) {
        if (what.id in waves) return
        content(chat, what) { wav -> if (wav != null) onDisk { val levels = Wav.levels(wav, Wav.HEADER, wav.size - Wav.HEADER, 60); runOnUiThread { waves[what.id] = levels } } }
    }

    /** A spoken conversation needs a voice on this phone and the microphone. */
    internal fun startTalk(target: Long?) = withMicrophone {
        player.stop()
        voice.fit("") { wrong ->
            if (!foreground || talking != null) return@fit
            if (wrong != null) failure = wrong.said else talking = Talk(this, target).also { Hey.hold(this, true); it.listen() }
        }
    }

    internal fun endTalk() { talking?.end(); talking = null; Hey.hold(this, false) }
    internal fun turnCaptions() { captions = !captions; preferences().edit().putBoolean("talk_captions", captions).apply() }

    /** Sends what was said as an ordinary message once nothing else is going on, and tells whether an answer began. */
    internal fun sayInTalk(words: String, wav: ByteArray?, target: Long?, tries: Int = 0, then: (Boolean) -> Unit) {
        if (talking == null) return
        if (!idle()) { if (tries < 900 && foreground) clock.postDelayed({ sayInTalk(words, wav, target, tries + 1, then) }, 150) else then(false); return }
        failure = null
        if (target == null && historyFull) { failure = "This chat cannot get any longer. Start a new one to continue."; then(false); return }
        wantImage = false; wantInteractive = false; wordsInstead = true
        prompt = words
        if (wav != null && !attach(wav)) { then(false); return }
        val before = shown.id
        if (target == null) sendAutomatic() else startIn(target)
        waitForAnswer(before, 0, then)
    }

    private fun waitForAnswer(before: Long, tries: Int, then: (Boolean) -> Unit) {
        if (shown.phase == LocalTurnController.Phase.RUNNING || shown.id > before && shown.phase != LocalTurnController.Phase.IDLE) { then(true); return }
        if (failure != null || tries > 300 || talking == null) { then(false); return }
        clock.postDelayed({ waitForAnswer(before, tries + 1, then) }, 100)
    }

    // ---------------------------------------------------------------- Pictures and files in messages

    internal fun canInteract() = automatic
    internal var linkPreviews by mutableStateOf(true)
    /** What the person wrote and what tools brought back in this chat. Only links from here are loaded. */
    internal fun givenTexts(): List<String> = history.exchanges().flatMap { one -> listOf(one.prompt) + one.used.map { it.got } } + shown.prompt.orEmpty()
    internal fun openLink(address: String) { if (Links.safe(address) == null || !browse(address)) notice = "This phone has no browser for that link." to true }
    /** Pictures come from OpenRouter only. */
    internal fun canDraw() = automatic && !own()

    /** What the model must know to write a tool: when asked for one, when changing one, or always if the person chose that. */
    private fun guide(want: Boolean, base: OpenRouterHistory, text: String, tools: ToolOffer = ToolOffer.NONE): String {
        // What is known goes along in every kind of chat but a private one. New facts come only from a project that allows it.
        val known = if (privateChat) "" else memory.told(chatProject)
        if (talking != null) return Spoken.GUIDE + known
        val last = base.exchanges().lastOrNull()?.reply.orEmpty()
        return toolGuide(want, base) + (if (tools.isEmpty) "" else "\n" + Levels.GUIDE) + (if (MadeFile.about(text) || MadeFile.`in`(last)) "\n" + MadeFile.GUIDE else "") + (if (!privateChat && memory.learns(chatProject)) "\n" + ProjectMemory.GUIDE else "") + (if (known.isEmpty()) "" else "\n" + known)
    }
    private fun toolGuide(want: Boolean, base: OpenRouterHistory): String {
        if (!interactive && !want && base.exchanges().lastOrNull()?.let { Answers.hasTool(it.reply) } != true) return ""
        return answers.guide().trimEnd() + if (want) "\n\nThe user asked for an interactive answer to this message. Include an interface if the request allows one.\n" else "\n"
    }

    internal fun choosePhotos() = picker { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }
    internal fun chooseMessageFiles() = picker { pickMessageFiles.launch(arrayOf("*/*")) }
    internal fun takePhoto() {
        try { camera.launch(androidx.core.content.FileProvider.getUriForFile(this, "$packageName.photos", cameraFile)) }
        catch (_: android.content.ActivityNotFoundException) { notice = "This phone has no camera app." to true }
        catch (_: SecurityException) { notice = "The camera app could not be opened." to true }
    }

    internal fun addPrompt(one: PromptStore.Prompt) {
        val before = if (prompt.isBlank()) "" else prompt.trimEnd() + "\n\n"
        if ((before + one.words).length > OpenRouterRequest.MAX_PROMPT_BYTES) { failure = "That prompt does not fit in one message."; return }
        val blank = PromptStore.blank(one.words)
        draft = TextFieldValue(before + one.words, if (blank == null) TextRange(before.length + one.words.length) else TextRange(before.length + blank[0], before.length + blank[1]))
        composerFocus.requestFocus()
    }

    internal fun removeAttached(what: Attachment) {
        // The pages of a PDF are one thing, and leave together.
        val gone = pdfs.firstOrNull { what.id in it.ids }?.ids ?: listOf(what.id)
        attached = attached.filter { it.id !in gone }
        gone.forEach { carried.remove(it) }
        pdfs = pdfs.filter { what.id !in it.ids }
        if (player.on == what.id) player.stop()
    }

    /** Pages keep drawings, tables and scans; words are shorter to read. */
    private fun fromPdf(name: String, file: ByteArray, count: Int, words: Boolean, room: Int): List<Pair<Attachment, ByteArray>> {
        if (!words) return Media.pagePictures(applicationContext, file, name, room)
        val read = FileText.read(file, name)
        val content = read.text.toByteArray()
        if (content.size > OpenRouterRequest.MAX_SOURCE_BYTES) throw FileText.Refused("It is too long for one message, which holds about " + ProjectFiles.pagesFor(OpenRouterRequest.MAX_SOURCE_BYTES) + " pages of files.")
        return listOf(Attachment.words(name, read.kind, read.text) to content)
    }

    internal fun turnPdf(pdf: Pdf) {
        val room = Attachment.MAX - attached.size + pdf.ids.size
        if (pdf.words && pdf.pages > room) { failure = "One message holds up to ${Attachment.MAX} things. Remove some to add ${pdf.pages} pages."; return }
        fileTask(if (pdf.words) "Making pictures of the pages…" else "Reading the words…") {
            try {
                val made = fromPdf(pdf.name, pdf.file, pdf.pages, !pdf.words, room)
                runOnUiThread {
                    val at = attached.indexOfFirst { it.id in pdf.ids }
                    if (at >= 0 && pdf in pdfs) {
                        made.forEach { (one, content) -> carried[one.id] = content }
                        val rest = attached.filter { it.id !in pdf.ids }
                        attached = rest.take(at) + made.map { it.first } + rest.drop(at)
                        pdf.ids.forEach { carried.remove(it) }
                        pdfs = pdfs.map { if (it === pdf) Pdf(pdf.name, pdf.file, pdf.pages, made.map { one -> one.first.id }, !pdf.words) else it }
                    }
                }
                null
            } catch (refused: FileText.Refused) { "${pdf.name}: ${refused.message}" to true }
        }
    }

    /** Everything is read and made smaller here, on the phone. The originals are never changed or kept. */
    private fun addToMessage(chosen: List<android.net.Uri>, photo: Boolean = false) {
        if (chosen.isEmpty()) return
        val free = Attachment.MAX - attached.size
        var pages = attached.filter { it.isWords }.sumOf { it.bytes }
        var lasting = attached.filter { it.isMedia }.sumOf { it.bytes }
        fileTask(if (chosen.size == 1) "Reading it…" else "Reading ${chosen.size} items…") {
            val problems = ArrayList<String>()
            val ready = ArrayList<Pair<Attachment, ByteArray>>()
            val papers = ArrayList<Pdf>()
            val own = own()
            var left = 0
            chosen.take(free.coerceAtLeast(0)).forEach { uri ->
                val name = if (photo) "Photo" else fileName(uri)
                if (ready.size >= free) { left++; return@forEach }
                val type = if (photo) "image/jpeg" else contentResolver.getType(uri)
                try {
                    val kind = Media.kind(type, name)
                    if (own && (type?.startsWith("image/") == true || kind != null)) { problems += "$name was not added. Your server reads words only."; return@forEach }
                    if (type?.startsWith("image/") == true) ready += Pictures.read(applicationContext, uri, name)
                    else if (kind != null) {
                        runOnUiThread { working = if (kind == Attachment.VIDEO) "Making the video smaller…" else "Reading the sound…" }
                        val read = if (kind == Attachment.VIDEO) Media.video(applicationContext, uri, name) else Media.sound(applicationContext, uri, name)
                        if (lasting + read.content.size > OpenRouterRequest.MAX_MEDIA_BYTES) problems += "$name does not fit. That is too much sound and video for one message."
                        else {
                            lasting += read.content.size
                            ready += read.what to read.content
                            if (read.cut) problems += "$name is long. Its first ${if (kind == Attachment.VIDEO) "minute goes" else (Attachment.MAX_SOUND_SECONDS / 60).toString() + " minutes go"} along."
                        }
                    } else {
                        val file = contentResolver.openInputStream(uri)!!.use { FileText.all(it) }
                        if (FileText.isPdf(file)) {
                            val count = Media.pages(applicationContext, file)
                            val room = free - ready.size
                            var words = own || count > room
                            val made = try { fromPdf(name, file, count, words, room) } catch (refused: FileText.Refused) {
                                // A scan has no words, so as many of its pages as fit go along as pictures.
                                if (!words || own || count < 1) throw refused
                                words = false
                                problems += "$name has no words to read, so its first " + (if (room == 1) "page goes" else "$room pages go") + " along as pictures."
                                fromPdf(name, file, count, false, room)
                            }
                            val size = made.filter { it.first.isWords }.sumOf { it.second.size }
                            if (size > OpenRouterRequest.MAX_SOURCE_BYTES - pages) problems += "$name is too long for this message."
                            else { pages += size; ready += made; papers += Pdf(name, file, count, made.map { it.first.id }, words) }
                            return@forEach
                        }
                        val read = FileText.read(file, name)
                        val content = read.text.toByteArray()
                        if (content.size > OpenRouterRequest.MAX_SOURCE_BYTES - pages) problems += "$name is too long for this message. One message holds about " +
                            ProjectFiles.pagesFor(OpenRouterRequest.MAX_SOURCE_BYTES) + " pages of files."
                        else { pages += content.size; ready += Attachment.words(name, read.kind, read.text) to content }
                    }
                } catch (refused: FileText.Refused) { problems += "$name: ${refused.message}" }
                catch (_: Exception) { problems += "$name could not be read." }
                catch (_: OutOfMemoryError) { problems += "$name is too large to read." }
            }
            if (photo) cameraFile.delete()
            if (chosen.size > free || left > 0) problems += "One message holds up to ${Attachment.MAX} pictures, files and recordings."
            runOnUiThread { ready.forEach { (one, content) -> carried[one.id] = content; attached = attached + one }; pdfs = pdfs + papers }
            if (problems.isEmpty()) null else problems.take(3).joinToString("\n") to true
        }
    }

    /** Brings back what an earlier message was given, so it can be asked again. */
    private fun carryAgain(given: List<Attachment>, next: () -> Unit) {
        val chat = chatId
        diskBusy = true
        onDisk {
            val read = given.map { one -> try { if (chat == null) null else one.id to chatFiles.get(chat, one) } catch (_: IOException) { null } }
            runOnUiThread {
                diskBusy = false
                if (chatId != chat) return@runOnUiThread
                read.filterNotNull().forEach { (id, content) -> carried[id] = content }
                if (read.any { it == null }) failure = "Something from that message is not on this phone, so it was not sent again." else next()
            }
        }
    }

    internal fun pictureKey(what: Attachment, large: Boolean) = what.id + if (large) "+" else ""

    /** Decodes one picture at about the size it is shown. The oldest ones are let go first. */
    internal fun loadPicture(chat: String?, what: Attachment, large: Boolean) {
        val key = pictureKey(what, large)
        if (pictures.containsKey(key)) return
        val held = carried[what.id]
        onDisk {
            val image = try { (held ?: chatFiles.get(chat ?: throw IOException("Not saved"), what)).let { if (what.isVideo) Media.frame(it, if (large) 900 else 400) else Pictures.show(it, if (large) 900 else 400) } } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            runOnUiThread {
                if (image == null) { if (what.id !in missing) missing += what.id }
                else if (!pictures.containsKey(key)) {
                    missing.remove(what.id)
                    pictures[key] = image
                    pictureOrder.addLast(key)
                    while (pictureOrder.size > 60) pictures.remove(pictureOrder.removeFirst())
                }
            }
        }
    }

    /** Looks through saved chats for what was given and made in them. Only chats that changed are opened again. */
    internal fun collect() {
        val listed = chats
        val rooms = projects.orEmpty()
        onDisk {
            val seen = HashSet<String>()
            listed.forEach { chat ->
                seen += chat.id
                if (gathered[chat.id]?.at != chat.updatedAt) try {
                    val exchanges = library.load(chat.id).exchanges()
                    gathered[chat.id] = Gathered(chat.updatedAt, exchanges.flatMap { one ->
                        one.stored().map { Triple(one.id, it, null as Made?) } + Made.find(one.reply).map { Triple(one.id, null as Attachment?, it) } }, Made.gist(exchanges.last().reply))
                } catch (_: Exception) { gathered.remove(chat.id) }
            }
            gathered.keys.retainAll(seen)
            val kept = listed.flatMap { chat -> gathered[chat.id]?.things.orEmpty().reversed().map { (id, given, made) -> Kept(chat, id, given, made) } }
            val papers = rooms.flatMap { room -> try { projectFiles.list(room.id).items.map { room to it } } catch (_: IOException) { emptyList() } }
            val found = Collected(kept.filter { it.given?.isPicture == true }, kept.filter { it.given?.isPicture == false }, kept.filter { it.made != null }, papers,
                listed.associate { it.id to gathered[it.id]?.words.orEmpty() })
            runOnUiThread { collected = found }
        }
    }

    internal fun openAtMessage(kept: Kept) {
        openAt = kept.exchange
        if (kept.chat.id == chatId) { openedChats++; page = Page.CHAT } else openChat(kept.chat, Page.HOME)
    }

    /** Null when nothing was ever backed up. */
    internal fun daysSinceBackup(): Long? = if (lastBackup == 0L) null else maxOf(0L, (System.currentTimeMillis() - lastBackup) / (24L * 60 * 60 * 1000))

    /** When chats with answers from scheduled tasks were last opened, so that Home stops calling them new. */
    internal fun readTimes(): Map<String, Long> = preferences().all.mapNotNull { (key, at) -> if (key.startsWith(READ) && at is Long) key.removePrefix(READ) to at else null }.toMap()
    private fun markRead(chat: String) {
        if (tasks.orEmpty().none { task -> task.results.any { it.chat == chat } }) return
        val kept = chats.mapTo(HashSet()) { it.id }
        preferences().edit().apply { readTimes().keys.filter { it !in kept }.forEach { remove(READ + it) }; putLong(READ + chat, System.currentTimeMillis()) }.apply()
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
            val result = try { task() } catch (_: Exception) { "That did not work. Nothing on this phone was changed." to true }
            runOnUiThread { diskBusy = false; working = null; if (result != null) notice = result }
        }
    }

    internal fun picker(open: () -> Unit) {
        try { open() } catch (_: android.content.ActivityNotFoundException) {
            notice = "This phone has no file picker, so a file cannot be chosen." to true
        }
    }

    private fun startBackup() {
        if (!idle()) return
        val pass = takePhrase()
        backupOpen = false
        fileTask("Encrypting your chats and projects…") {
            try {
                // Anything that cannot be read is reported and left out, never allowed to block the rest.
                val listing = library.list()
                val readable = listing.chats.filter { try { library.load(it.id); true } catch (_: IOException) { false } }
                var missed = listing.unreadable + listing.chats.size - readable.size
                val rooms = WorkspaceStore(applicationContext).use { store -> store.projects().map { it to store.archive(it) } }
                val uids = rooms.associate { it.first.id to it.first.uid }
                val papers = mutableListOf<ChatBackup.Entry>()
                rooms.forEach { (project, _) ->
                    val held = projectFiles.list(project.id)
                    missed += held.unreadable
                    held.items.forEach { item ->
                        try { projectFiles.text(item); papers += ChatBackup.paper(item, project.uid, projectFiles::text) }
                        catch (_: IOException) { missed++ }
                    }
                }
                val words = PromptStore(applicationContext).use { it.list() }
                var attachments = 0
                val talks = readable.flatMap { chat ->
                    // Each picture or file is opened once here, so one that is damaged cannot stop the whole backup.
                    val given = library.load(chat.id).exchanges().flatMap { it.stored() }.distinctBy { it.id }.filter { one ->
                        val fits = attachments < ChatBackup.MAX_GIVEN && try { chatFiles.get(chat.id, one); true } catch (_: IOException) { false }
                        if (fits) attachments++ else missed++
                        fits
                    }
                    listOf(ChatBackup.chat(chat, uids[chat.project].orEmpty(), library::load)) + given.map { ChatBackup.given(chat.id, it, chatFiles::get) }
                }
                val papersHere = docStore.list()
                missed += papersHere.unreadable
                // What projects remember, without what belonged to one that is gone.
                val memories = try { MemoryStore(applicationContext).use { it.facts() to it.rules() } } catch (_: Exception) { missed++; emptyList<ProjectMemory.Fact>() to emptyMap<Long, ProjectMemory.Rules>() }
                val facts = memories.first.filter { it.project == ProjectMemory.SHARED || it.project in uids }
                val rules = memories.second.filterKeys { it in uids }
                val tasksHere = try { TaskStore(applicationContext).use { it.list() } } catch (_: RuntimeException) { missed++; emptyList() }
                val entries = words.map { ChatBackup.prompt(it) } + papersHere.documents.map { ChatBackup.document(it) } + rooms.map { ChatBackup.room(it.second) } + papers +
                    rules.map { ChatBackup.rules(uids.getValue(it.key), it.value) } + facts.map { ChatBackup.fact(it, uids[it.project].orEmpty()) } +
                    tasksHere.map { ChatBackup.task(it.uid, AccountThings.job(it, uids[it.project].orEmpty())) } + talks
                if (entries.isEmpty()) return@fileTask "There is nothing to back up yet." to true
                workFile.outputStream().buffered().use { ChatBackup.write(it, pass, entries) }
                runOnUiThread {
                    backupAmounts = amounts(readable.size, rooms.size, papers.size, words.size, papersHere.documents.size, tasksHere.size, facts.size)
                    backupMissed = missed
                    if (foreground) picker { saveBackup.launch("GoreeCloud-AI-backup-" + java.time.LocalDate.now() + ".gcai") }
                    else onDisk { workFile.delete() }
                }
                null
            } catch (failed: Exception) {
                workFile.delete()
                throw failed
            } finally { pass.fill('\u0000') }
        }
    }

    private var backupAmounts = ""
    private var backupMissed = 0

    /** For example "3 chats, 1 project and 2 files". Kinds with nothing in them are left out. */
    private fun amounts(chats: Int, projects: Int, files: Int, prompts: Int = 0, documents: Int = 0, tasks: Int = 0, facts: Int = 0): String {
        val parts = listOf(chats to "chat", projects to "project", files to "file", documents to "document", prompts to "prompt", tasks to "scheduled task", facts to "remembered thing").filter { it.first > 0 }
            .map { (count, name) -> "$count $name" + if (count == 1) "" else "s" }
        return if (parts.size < 2) parts.joinToString() else parts.dropLast(1).joinToString() + " and " + parts.last()
    }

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
                val made = System.currentTimeMillis()
                preferences().edit().putLong("backup_at", made).apply()
                runOnUiThread { lastBackup = made }
                val missed = if (backupMissed > 0) " $backupMissed could not be read and were left out." else ""
                (backupAmounts + " backed up. The saved file was read back and matches." + missed) to (backupMissed > 0)
            } catch (_: Exception) {
                discard(uri)
                "The backup could not be saved there. Try a different place." to true
            } finally { workFile.delete() }
        }
    }

    internal fun chatsLabel(count: Int) = if (count == 1) "1 chat" else "$count chats"

    private fun receiveBackup(uri: android.net.Uri?) {
        if (uri == null) return
        fileTask("Opening the backup…") {
            try {
                contentResolver.openInputStream(uri)!!.use { source ->
                    val start = ByteArray(8)
                    var filled = 0
                    while (filled < start.size) { val n = source.read(start, filled, start.size - filled); if (n < 0) break; filled += n }
                    if (filled < start.size || !ChatBackup.looksLikeBackup(start)) return@fileTask "That file is not a GoreeCloud AI backup." to true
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
        fileTask("Restoring your backup…") {
            try {
                // The whole file must open correctly before anything on this phone changes.
                workFile.inputStream().buffered().use { ChatBackup.read(it, pass) { _, _, _ -> } }
                val result = Restoring(open)
                val problem = try {
                    WorkspaceStore(applicationContext).use { store ->
                        result.store = store
                        workFile.inputStream().buffered().use { ChatBackup.read(it, pass, result) }
                    }
                    null
                } catch (_: ChatLibrary.FullException) { "Chat storage is full, so the rest were not restored." }
                catch (_: Exception) { "Restoring stopped early. Nothing already on this phone was lost, and you can try again." }
                // Projects that came back are shown first, in the order they had.
                val now = System.currentTimeMillis()
                preferences().edit().apply { result.newRooms.forEachIndexed { i, id -> putLong("opened.$id", now - i) } }.apply()
                val current = open?.takeIf { result.openChanged }?.let { id ->
                    library.list().chats.firstOrNull { it.id == id }?.to(library.load(id))
                }
                runOnUiThread {
                    if (current != null && chatId == open) {
                        history = current.second; historyFull = history.full(); savedCount = history.exchanges().size; knownChat = current.first.id to current.second
                        chatProject = current.first.project; openedChats++; answers.clear()
                    }
                    refreshChats()
                    refreshPrompts()
                    refreshTasks()
                    memory.load()
                    docs.load()
                }
                result.said(problem) to (problem != null || result.needsLook())
            } catch (_: ChatBackup.PassphraseException) {
                "That passphrase did not open the backup. Nothing was changed." to true
            } finally { pass.fill('\u0000'); workFile.delete() }
        }
    }

    /** Puts a checked backup back piece by piece and counts what happened. */
    internal inner class Restoring(private val open: String?) : ChatBackup.Sink {
        lateinit var store: WorkspaceStore
        private val local = HashMap<String, Long>()
        private val back = HashSet<String>()
        val newRooms = mutableListOf<Long>()
        var openChanged = false
        private var wordsBack = 0; private var wordsHere = 0
        private var chatsBack = 0; private var chatsHere = 0; private var chatsKept = 0
        private var roomsHere = 0; private var roomsOut = 0
        private var filesBack = 0; private var filesHere = 0; private var filesOut = 0; private var filesOff = 0

        override fun room(room: ChatBackup.Room) {
            val here = store.find(room.uid)
            if (here != 0L) { local[room.uid] = here; roomsHere++; return }
            val id = try { store.restore(room) }
                catch (_: IllegalArgumentException) { roomsOut++; return }
            local[room.uid] = id; back += room.uid; newRooms += id
        }

        override fun prompt(prompt: PromptStore.Prompt) {
            try { PromptStore(applicationContext).use { if (it.restore(prompt)) wordsBack++ else wordsHere++ } } catch (_: IllegalArgumentException) { wordsOut++ }
        }

        private var docsBack = 0; private var docsHere = 0; private var docsOut = 0
        override fun document(document: DocStore.Saved) {
            try { if (docStore.restore(document)) docsBack++ else docsHere++ } catch (_: IOException) { docsOut++ }
        }

        private var factsBack = 0; private var factsHere = 0; private var factsOut = 0
        // Read once, because every fact is opened with the phone's own key.
        private val remembered by lazy { MemoryStore(applicationContext).use { it.facts() }.toMutableList() }
        override fun fact(fact: ProjectMemory.Fact, room: String) {
            val project = if (room.isEmpty()) ProjectMemory.SHARED else local[room] ?: run { factsOut++; return }
            try {
                when (MemoryStore(applicationContext).use { it.restore(remembered, ProjectMemory.Fact(fact.id, project, fact.words, fact.at)) }) {
                    ProjectMemory.Back.ADD -> factsBack++
                    ProjectMemory.Back.HERE -> factsHere++
                    else -> factsOut++
                }
            } catch (_: IOException) { factsOut++ }
        }
        /** Only for a project that came back. What was decided on this phone stays. */
        override fun rules(room: String, rules: ProjectMemory.Rules) { if (room in back) MemoryStore(applicationContext).use { it.rules(local.getValue(room), rules) } }

        private var tasksBack = 0; private var tasksHere = 0; private var tasksOut = 0
        override fun task(id: String, job: AccountThings.Job) {
            val project = if (job.project.isEmpty()) 0L else local[job.project] ?: 0L
            try { if (TaskStore(applicationContext).use { it.restore(id, job, project, System.currentTimeMillis()) }) tasksBack++ else tasksHere++ } catch (_: IllegalArgumentException) { tasksOut++ }
        }

        override fun paper(paper: ChatBackup.Paper) {
            val project = local[paper.room] ?: run { filesOut++; return }
            // Never lets a restored file push a project over what one message can carry.
            val sent = projectFiles.list(project).items.filter { it.on }.sumOf { it.bytes }
            val fits = sent + paper.text.toByteArray().size <= OpenRouterRequest.MAX_SOURCE_BYTES
            try {
                if (!projectFiles.restore(project, paper, paper.on && fits)) filesHere++
                else { filesBack++; if (paper.on && !fits) filesOff++ }
            } catch (_: FileText.Refused) { filesOut++ }
        }

        override fun chat(chat: ChatLibrary.Summary, room: String, history: OpenRouterHistory) {
            val placed = ChatLibrary.Summary(chat.id, chat.title, chat.updatedAt, local[room] ?: 0L, chat.pinned)
            val outcome = library.restore(placed, history, room in back)
            if (outcome != ChatLibrary.Restored.KEPT) sound += chat.id
            when (outcome) {
                ChatLibrary.Restored.ADDED -> chatsBack++
                ChatLibrary.Restored.UPDATED -> { chatsBack++; if (chat.id == open) openChanged = true }
                ChatLibrary.Restored.SAME -> chatsHere++
                else -> chatsKept++
            }
        }

        // Chats that now match the backup, so what was given in them can go back too.
        private val sound = HashSet<String>()
        override fun given(chat: String, what: Attachment, content: ByteArray) {
            if (chat in sound && !chatFiles.has(chat, what.id)) chatFiles.put(chat, what, content)
        }

        private var wordsOut = 0
        fun needsLook() = docsOut + wordsOut + factsOut + tasksOut + chatsKept + roomsOut + filesOut + filesOff > 0

        fun said(problem: String?): String {
            val restored = amounts(chatsBack, newRooms.size, filesBack, wordsBack, docsBack, tasksBack, factsBack)
            val here = amounts(chatsHere, roomsHere, filesHere, wordsHere, docsHere, tasksHere, factsHere)
            return listOfNotNull(
                if (restored.isNotEmpty()) "$restored restored." else if (problem == null) "Nothing new to restore." else null,
                if (here.isNotEmpty()) "$here already here." else null,
                if (chatsKept > 0) chatsLabel(chatsKept) + " differed, so this phone's version was kept." else null,
                if (roomsOut > 0) "You already have 64 projects, so " + amounts(0, roomsOut, 0) + " could not be added." else null,
                if (wordsOut > 0) amounts(0, 0, 0, wordsOut) + " could not be added." else null,
                if (docsOut > 0) amounts(0, 0, 0, 0, docsOut) + " could not be added." else null,
                if (tasksBack > 0) "Scheduled tasks are off until you turn them on." else null,
                if (tasksOut > 0) amounts(0, 0, 0, tasks = tasksOut) + " could not be added." else null,
                if (factsOut > 0) amounts(0, 0, 0, facts = factsOut) + " could not be added." else null,
                if (filesOut > 0) amounts(0, 0, filesOut) + " could not be added." else null,
                if (filesOff > 0) amounts(0, 0, filesOff) + " switched off, because the project would send too much." else null,
                problem
            ).joinToString(" ")
        }
    }

    internal fun startText(chat: ChatLibrary.Summary) {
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

    internal fun openPage(next: Page) {
        picking = null; undo = null
        notice = null
        failure = null
        libraryStatus = null
        if (next == Page.MODEL && page != Page.MODEL) modelFrom = page
        if (next == Page.AI && page != Page.AI) aiFrom = page
        if (page == Page.DOCUMENT && next != Page.DOCUMENT) { stopDocument(); docs.finish() }
        page = next
    }

    private fun goBack() {
        when (page) {
            // Leaving the app never leads into another account that waits behind this one.
            Page.HOME -> if (shown.phase == LocalTurnController.Phase.RUNNING && finishAway || Accounts.screens.any { it.key != account && !it.value.isFinishing }) moveTaskToBack(true)
                else { clearReview(); stopTurn(); finish() }
            Page.CHAT -> if (privateChat) leaving { openPage(Page.HOME) } else leaveChat()
            Page.PROJECT -> afterInstructions { if (tab == Tab.CHATS) openPage(Page.PROJECTS) else tab = Tab.CHATS }
            Page.EDIT -> leaveEditor()
            Page.MODEL -> { val from = modelFrom; openPage(from) }
            Page.AI -> { val from = aiFrom; openPage(from) }
            Page.HELP, Page.HEY -> openPage(Page.SETTINGS)
            Page.DATA -> if (dataWanted != null) dataWanted = null else { val from = dataFrom; openPage(from) }
            Page.RECENT -> if (picking != null) picking = null else openPage(Page.HOME)
            Page.ARCHIVE -> if (picking != null) picking = null else openPage(Page.RECENT)
            Page.REPORT -> { reportProblem = null; openPage(Page.HELP) }
            Page.REPORT_READ -> { reportProblem = null; openPage(Page.REPORT) }
            Page.PROMPT -> { promptEdit = null; openPage(promptFrom) }
            Page.TASK -> if (taskEdit?.let { it.changed() && (it.old != null || it.words.isNotBlank() || it.title.isNotBlank()) } == true) leaveTask = true else { taskEdit = null; openPage(Page.SCHEDULED) }
            Page.SERVER -> { val service = shelf.find(openedServer)?.service; if (service == null || service == ToolService.MESH) openPage(Page.PLUGINS) else openService(service) }
            Page.CONNECT -> { ToolSigning.cancel(); if (openedService != ToolService.MESH && shelf.servers.orEmpty().any { it.service == openedService }) openPage(Page.SERVICE) else openPage(Page.PLUGINS) }
            Page.EACH_TOOL -> { val service = shelf.find(openedServer)?.service; if (service == null || service == ToolService.MESH) openPage(Page.SERVER) else openService(service) }
            Page.ADD_SERVER, Page.SERVICE -> openPage(Page.PLUGINS)
            Page.PROJECT_FACTS -> openPage(Page.PROJECT_MEMORY)
            Page.PROJECT_TOOLS, Page.PROJECT_MEMORY, Page.PROJECT_PROMPTS -> openProject(viewed)
            Page.DOCUMENT -> { stopDocument(); docs.finish(); val from = docFrom; openPage(from) }
            else -> openPage(Page.HOME)
        }
    }

    // ---------------------------------------------------------------- Documents

    private fun toDocument() { docProblem = null; docAsk = TextFieldValue(""); docFrom = if (page == Page.DOCUMENT) docFrom else page; notice = null; failure = null; page = Page.DOCUMENT }
    internal fun openDocument(one: DocStore.Saved) = leaving { afterInstructions { docs.open(one); toDocument() } }
    internal fun newDocument(title: String = "", body: String = "") = leaving { afterInstructions { docs.start(title, body); toDocument() } }
    internal fun keepAsDocument(reply: String) { val draft = Doc.kept(reply, chatTitle); newDocument(draft.title, draft.body) }

    /** Sends the document with one request and shows the answer as a proposal. Stops when the page is left. */
    internal fun askDocument() {
        if (docBusy || !foreground) return
        docProblem = null
        val ask = docAsk.text.trim()
        docs.keep()
        val body = docs.body()
        val problem = when {
            !hasAi() -> AI_OFF
            !automatic -> "Choose a Router Mode to ask for changes."
            session.snapshot().phase == LocalTurnController.Phase.RUNNING || catalogLoading || diskBusy -> "Wait until the reply in your chat is finished."
            OpenRouterHistory.size(body) > MAX_CHANGE -> "This document is too long to change in one go. About ${ProjectFiles.pagesFor(MAX_CHANGE)} pages is the most."
            else -> null
        }
        if (problem != null) { docProblem = problem; return }
        try {
            val sources = if (body.isBlank()) emptyList() else listOf(OpenRouterRequest.Source("document.md", "# " + Doc.title(docs.title.text) + "\n\n" + body))
            val choice = SmartRouter.choose(ask, body.length, null, routeLog, day.ceiling(), overDayLimit(), false, null)
            val mode = inWords(routerMode.forMessage(choice.kind, false, overDayLimit()))
            val home = own() || mixed() && HomeOrAway.decide(server(), HomeOrAway.Message(choice.kind, OpenRouterHistory.size(ask), OpenRouterHistory.size(body), false, false, false, false), routeLog, overDayLimit()).home
            val request = if (home) OpenRouterRequest.forServer(usedModel()?.id.orEmpty(), ask, OpenRouterHistory.empty(), "", sources, OpenRouterRequest.Extras.NONE, Doc.GUIDE)
                else OpenRouterRequest.automatic(ask, OpenRouterHistory.empty(), "", sources, choice.level, choice.avoid, OpenRouterRequest.MAX_BUILD_TOKENS, Doc.GUIDE, true).routedBy(mode, "").letKeep(dataRule.lets(false, mode == RouterMode.FREE))
            val turn = OwnAi.call(line(), request, worker, stopper)
            val own = LocalTurnSession()
            val document = docs.id
            docTurn = own
            docBusy = true
            own.start(ask, turn)
            clock.post(object : Runnable {
                override fun run() {
                    val now = own.snapshot()
                    if (now.phase == LocalTurnController.Phase.RUNNING) { clock.postDelayed(this, 150); return }
                    addSpent(turn.run().cost)
                    if (request.own && now.phase == LocalTurnController.Phase.FAILED) serverBackAt = System.currentTimeMillis() + 120_000
                    if (docTurn !== own) return
                    docTurn = null
                    docBusy = false
                    if (now.phase == LocalTurnController.Phase.COMPLETE && docs.id == document && page == Page.DOCUMENT) {
                        val draft = Doc.answer(OpenRouterHistory.storable(now.reply), docs.title.text)
                        if (draft.body.isBlank() && body.isNotBlank()) docProblem = "The answer was empty, so nothing changed."
                        else { docAsk = TextFieldValue(""); docs.propose(draft) }
                    } else if (now.phase == LocalTurnController.Phase.FAILED) docProblem = explain(now.failure, mode, request.own) + " Your document is unchanged."
                }
            })
        } catch (_: RuntimeException) { docBusy = false; docTurn = null; docProblem = "That could not be sent. Your document is unchanged." }
    }

    internal fun stopDocument() {
        val own = docTurn ?: return
        docTurn = null
        docBusy = false
        own.cancel(own.snapshot().id)
        docProblem = "Stopped. Your document is unchanged."
    }

    private fun documentText() = "# " + Doc.title(docs.title.text) + "\n\n" + docs.body() + "\n"

    /** Puts the words in the message box of a new chat, like any other file. Nothing is sent. */
    internal fun useDocument() {
        docs.keep()
        val name = Doc.title(docs.title.text); val text = documentText()
        if (text.toByteArray().size > OpenRouterRequest.MAX_SOURCE_BYTES) { docProblem = "This document is too long for one message."; return }
        newChat {
            val one = Attachment.words(ChatBackup.fileName(name, ".md"), "md", text)
            carried[one.id] = text.toByteArray()
            attached = attached + one
        }
    }

    internal fun shareDocument() {
        docs.keep()
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_SUBJECT, Doc.title(docs.title.text)).putExtra(android.content.Intent.EXTRA_TEXT, documentText())
        picker { try { startActivity(android.content.Intent.createChooser(send, "Share document")) } catch (_: RuntimeException) { docProblem = "This document is too long to share as text. Save a copy instead." } }
    }

    private var fileCopy: ByteArray? = null
    private val saveFile = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { finishFile(it) }
    internal fun keepFile(file: MadeFile, bytes: ByteArray) { fileCopy = bytes; picker { saveFile.launch(file.name()) } }
    private fun finishFile(uri: android.net.Uri?) {
        val bytes = fileCopy
        fileCopy = null
        if (uri == null) return
        onDisk {
            val failed = try { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes!!) }; false } catch (_: Exception) { discard(uri); true }
            runOnUiThread { notice = if (failed) "The copy could not be saved. Try again." to true else "The copy is saved." to false }
        }
    }

    private var documentCopy: String? = null
    internal fun exportDocument() { docs.keep(); documentCopy = documentText(); picker { saveDocument.launch(ChatBackup.fileName(Doc.title(docs.title.text), ".md")) } }
    private fun finishDocument(uri: android.net.Uri?) {
        val text = documentCopy
        documentCopy = null
        if (uri == null) return
        onDisk {
            val failed = try { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text!!.toByteArray()) }; false } catch (_: Exception) { discard(uri); true }
            runOnUiThread { docProblem = if (failed) "The copy could not be saved. Try again." else null }
        }
    }

    /** Drafts and tool servers live in their own screen, for everything or for one project. */
    internal fun openWorkspace(project: Long = 0L, drafts: Boolean = false) {
        startActivity(android.content.Intent().setClassName(packageName, "com.goreecloud.ai.preview.MainActivity")
            .putExtra("project", project).putExtra("drafts", drafts).putExtra(Accounts.ACCOUNT, account)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    /** Builds the reviewed request for a manually chosen model. Nothing is sent here. */
    private fun prepareReview() {
        failure = null
        val want = wantInteractive
        val given = attached
        val text = words()
        val base = if (includeHistory) history.recentFor(text) else OpenRouterHistory.empty()
        withProject(given, base) { added ->
            try {
                refreshTurn()
                check(!historyFull)
                val request = OpenRouterRequest.approvedWithHistory(model, provider, tokens.toIntOrNull() ?: 0, text,
                    base, added.instructions, added.sources, OpenRouterRequest.Extras(given, added.contents), guide(want, base, text), true).letKeep(dataRule.lets(privateChat, false))
                reviewedPrompt = text
                pending = request
            } catch (_: RuntimeException) {
                failure = "Check the model, provider, output limit and total reviewed context."
            }
        }
    }

    @Composable private fun Chat() {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val running = shown.phase == LocalTurnController.Phase.RUNNING
        fun rest() { focus.clearFocus(); keyboard?.hide() }
        LaunchedEffect(shown.id, shown.phase) {
            while (shown.phase == LocalTurnController.Phase.RUNNING) {
                delay(100)
                refreshTurn()
            }
        }
        BackHandler { rest(); if (guide != null) guideBack() else if (menuOpen) menuOpen = false else goBack() }
        // Whoever goes to another page has finished speaking and listening on this one.
        LaunchedEffect(page) { if (talking == null) ear.close(); if (page != Page.CHAT) player.stop() }
        LaunchedEffect(menuOpen) { if (menuOpen && talking == null) ear.rest() }
        // A service signed the person in while the browser was in front. It is kept by the account that asked for it.
        ToolSigning.got?.let { got -> if (got.wish.space == account) LaunchedEffect(got) { keepTool(got) } }
        // Signed out: nothing of this account is shown until the same person signs in again.
        if (locked) { SignInPage(true); return }
        if (guide != null) { GuidePage(); return }
        if (accountStep != null) { AccountFlow(); return }
        // What is saved takes a moment to read the first time. Until then there is nothing to welcome anybody to.
        if (!welcomed) { Lately(Unit) { Column(Modifier.fillMaxSize().statusBarsPadding().padding(start = 24.dp, end = 24.dp, top = 40.dp).testTag("loading-app")) { Mark(44); Spacer(Modifier.height(34.dp)); Spine(6) } }; return }
        WithMenu(page != Page.EDIT && page != Page.ACCOUNT && page != Page.PROMPT && page != Page.PROJECT && page !in OWN_PAGES && page != Page.DATA && page != Page.SERVICE && page != Page.SERVER && page != Page.EACH_TOOL && page != Page.CONNECT && page != Page.MODEL && page != Page.DOCUMENT && page != Page.TASK && page != Page.AI && page != Page.HELP && page != Page.HEY && page != Page.REPORT && page != Page.REPORT_READ, ::rest) { Arriving(page, motionAllowed(applicationContext)) {
            when (page) {
                Page.HOME -> HomePage(::rest)
                Page.PROJECT -> viewedProject()?.let { ProjectPage(it, { rest(); goBack() }, ::rest) } ?: Spacer(Modifier.fillMaxSize())
                Page.EDIT -> editor?.let { EditPage(it, { rest(); goBack() }) }
                Page.CHAT -> ChatPage({ rest(); goBack() }, ::rest)
                Page.SEARCH -> SearchPage({ rest(); goBack() }, ::rest)
                Page.SETTINGS -> PlainPage("Settings", { rest(); goBack() }, menu = true) { SettingsPage(running, it) }
                Page.HELP -> PlainPage("Help", { rest(); goBack() }) { HelpPage(it) }
                Page.HEY -> PlainPage("Hey GoreeCloud", { rest(); goBack() }) { HeyPage(it) }
                Page.REPORT -> ReportPage { rest(); goBack() }
                Page.REPORT_READ -> ReportReadPage { goBack() }
                Page.AI -> ai?.let { GoreeAiSettings(it, Screens.shared, { rest(); goBack() }, text = if (mixed()) BOTH else GoreeAiText()) } ?: Spacer(Modifier.fillMaxSize())
                Page.MODEL -> PlainPage("Router Mode", { rest(); goBack() }) { ModelPage(running, hasAi(), it, ::rest) }
                Page.PINNED -> PinnedPage(::rest)
                Page.PROJECTS -> ProjectsPage(::rest)
                Page.AGENTS -> AgentsPage()
                Page.ACCOUNT -> AccountPage { rest(); goBack() }
                Page.RECENT -> ChatsPage(false, ::rest)
                Page.ARCHIVE -> ChatsPage(true, ::rest)
                Page.PLUGINS -> PluginsPage()
                Page.DOCUMENT -> DocumentPage({ goBack() }, ::rest)
                Page.SERVER -> shelf.find(openedServer)?.let { ServerPage(it) { rest(); goBack() } } ?: Spacer(Modifier.fillMaxSize())
                Page.EACH_TOOL -> shelf.find(openedServer)?.let { EachToolPage(it) { rest(); goBack() } } ?: Spacer(Modifier.fillMaxSize())
                Page.SERVICE -> ServicePage(openedService) { rest(); goBack() }
                Page.CONNECT -> ConnectPage(openedService) { rest(); goBack() }
                Page.DATA -> dataWanted?.let { DataWarning(it) { rest(); goBack() } } ?: DataPage { rest(); goBack() }
                Page.PROJECT_TOOLS -> viewedProject()?.let { ProjectToolsPage(it) { rest(); goBack() } } ?: Spacer(Modifier.fillMaxSize())
                Page.PROJECT_MEMORY -> viewedProject()?.let { ProjectMemoryPage(it) { rest(); goBack() } } ?: Spacer(Modifier.fillMaxSize())
                Page.PROJECT_FACTS -> viewedProject()?.let { ProjectFactsPage(it) { rest(); goBack() } } ?: Spacer(Modifier.fillMaxSize())
                Page.PROJECT_PROMPTS -> viewedProject()?.let { ProjectPromptsPage(it) { rest(); goBack() } } ?: Spacer(Modifier.fillMaxSize())
                Page.ADD_SERVER -> PlainPage("Add a tool server", { rest(); goBack() }) { AddServerPage(it) }
                Page.PROMPTS -> PromptsPage(::rest)
                Page.SCHEDULED -> ScheduledPage(::rest)
                Page.TASK -> taskEdit?.let { TaskPage(it, { goBack() }, ::rest) } ?: Spacer(Modifier.fillMaxSize())
                Page.PROMPT -> promptEdit?.let { edit -> PlainPage(if (edit.old == null) "New prompt" else "Edit prompt", { rest(); goBack() }) { PromptPage(edit, it) } } ?: Spacer(Modifier.fillMaxSize())
            }
        } }
        opening?.let { chat -> Lately(chat.id) { ChatBones(chat.title) } }
        WhySheet()
        AccountsSheet()
        ModeSheet()
        ScreensSheet()
        GoneSheet()
        RoomSheet()
        Viewer()
        Reviews()
        BackupDialogs()
        talking?.let { TalkScreen(it) }
        WidgetSheet()
        Tips((page == Page.HOME || page == Page.CHAT) && !running && !menuOpen && talking == null && !choosingMode && !roomOpen && why == null && prompt.isBlank() && attached.isEmpty() && WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) == 0)
    }

    /** News about files, saving and sending, just above where the person is typing. */
    @Composable internal fun StatusLines(modifier: Modifier = Modifier) {
        val running = shown.phase == LocalTurnController.Phase.RUNNING
        val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        Column(modifier) {
            Progress()
            libraryStatus?.let { Notice(it, live) }
            if (page == Page.CHAT && historyFull && !running) Notice("This chat cannot get any longer. Start a new one to continue.")
            if (page == Page.CHAT && !replyKept) Notice("The newest reply is too long to keep in this chat. Copy it if you need it.")
            failure?.let { Notice(it, live) }
            if (page == Page.CHAT && !privateChat && !own()) shelf.missing(chatProject).forEach { (one, why) -> Notice(one.place.label + " cannot be used now. " + why, live.testTag("tool-missing"), problem = false) {
                TextButton(onClick = { openServer(one.place.id) }, modifier = Modifier.testTag("tool-missing-open")) { Text("Look") } } }
            if (ai != null && !hasAi() && failure != AI_OFF) Notice("AI is off, so nothing can be sent.", problem = false) {
                TextButton(onClick = { openPage(Page.AI) }, modifier = Modifier.testTag("connect-ai")) { Text("Connect") } }
            if (shelf.question != null && page != Page.CHAT) Notice("A tool is waiting for your answer.", live, problem = false) {
                TextButton(onClick = { openPage(Page.CHAT) }, modifier = Modifier.testTag("tool-waiting")) { Text("Answer") } }
        }
    }

    @Composable private fun Progress() {
        val live = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        working?.let { Notice(it, live.testTag("connected-working"), problem = false) }
        notice?.let { (text, problem) -> Notice(text, live.testTag("connected-notice"), problem = problem) }
    }

    @Composable private fun PhraseFields(repeat: Boolean) {
        var visible by remember { mutableStateOf(false) }
        val mode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden
        val limit = InputTransformation.maxLengthReject(ChatBackup.MAX_PASSPHRASE)
        val shape = RoundedCornerShape(16.dp)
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
            AlertDialog(onDismissRequest = { closeBackupDialogs() }, modifier = tagged, title = { Text("Back up chats and projects") },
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
        if (restoreReady) AlertDialog(onDismissRequest = { closeBackupDialogs() }, modifier = tagged, title = { Text("Restore from a backup") },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Enter the passphrase you chose when you made this backup.")
                PhraseFields(repeat = false)
            } },
            confirmButton = { TextButton(enabled = foreground && !diskBusy && phrase.text.isNotEmpty(), onClick = { startRestore() },
                modifier = Modifier.testTag("connected-restore-start")) { Text("Restore") } },
            dismissButton = { TextButton(onClick = { closeBackupDialogs() }) { Text("Cancel") } })
    }

    @Composable private fun Group(title: String) = Text(title, style = MaterialTheme.typography.titleSmall, color = palette.soft,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp).semantics { heading() })

    @Composable internal fun Setting(title: String, detail: String, icon: Int, modifier: Modifier = Modifier,
        control: (@Composable () -> Unit)? = null) {
        Row(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(icon, palette.action, Modifier.align(Alignment.Top).padding(top = 1.dp))
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = palette.soft)
            }
            control?.invoke()
        }
    }

    @Composable private fun SettingsPage(running: Boolean, modifier: Modifier) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            Group("AI")
            val state = ai?.state
            val watches = own() || mixed()
            LaunchedEffect(watches) {
                serverMemory = null; serverThere = null
                // The page shows how the server is doing while it is open.
                while (watches) { val said = ai?.let { OwnAi.status(it) }; serverThere = said != null; serverMemory = said?.let { ServerModels.memory(it) }; delay(15_000) }
            }
            Setting("Your AI", if (mixed()) "Your server and OpenRouter" + (if (serverThere == false) ". Your server cannot be reached now" else ", both connected") else when (state?.chosen) {
                    GoreeAiProvider.GoreeCloudAi -> "GoreeCloud AI server" + when (serverThere) { true -> ", connected"; false -> ", cannot be reached now"; null -> "" }
                    GoreeAiProvider.OpenRouter -> "OpenRouter, key saved"
                    null -> if (state?.saved.isNullOrEmpty()) "Off. Connect your own server or an OpenRouter key" else "Off. Your details stay saved"
                }, if (own()) R.drawable.gcai_glyph_server else R.drawable.gcai_glyph_lock,
                Modifier.clickable(enabled = !running && !catalogLoading, role = Role.Button) { openPage(Page.AI) }.testTag("connected-ai")) { Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18) }
            if (state?.saved?.size == 2) Setting("Who answers", if (mixed()) "Picked for each message" else if (own()) "Only your server" else if (hasAi()) "Only OpenRouter" else "Nobody. AI is off", R.drawable.gcai_glyph_sparkle,
                Modifier.clickable(enabled = !running && !catalogLoading, role = Role.Button) { choosingMode = true }.testTag("settings-who")) { Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18) }
            serverMemory?.let { left ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 13.dp).semantics(mergeDescendants = true) {}.testTag("server-memory"), verticalAlignment = Alignment.CenterVertically) {
                    Ring(100 - left.percent, if (left.state == "ok") palette.action else if (left.state == "low") palette.number else palette.danger)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text("Memory on your server", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text("${left.percent}% free", style = MaterialTheme.typography.bodyMedium, color = palette.soft)
                    }
                    Text(left.said(), style = MaterialTheme.typography.bodyMedium, color = palette.soft)
                }
            }
            if (GoreeAiProvider.OpenRouter in state?.saved.orEmpty()) {
            Group("OpenRouter")
            if (mixed()) Text("Used when your server is not enough.", style = MaterialTheme.typography.bodyMedium, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 4.dp))
            if (own()) Text("Used only when you choose it.", style = MaterialTheme.typography.bodyMedium, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 4.dp))
            Setting("Router Mode", if (!automatic) "One exact model: " + model.ifBlank { "not chosen yet" } else if (routerMode == RouterMode.PICK) "Picked for each message" else routerMode.label + " for every message",
                R.drawable.gcai_glyph_router, Modifier.clickable(enabled = !running, role = Role.Button) { openPage(Page.MODEL) }.testTag("connected-model-settings")) {
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
            Setting("Daily limit", (if (dayLimit > 0) dollars(dayLimit / 100.0) else "None") + ", with " + dollars(spentToday()) + " used today", R.drawable.gcai_glyph_cost,
                Modifier.clickable(enabled = !running, role = Role.Button) { openPage(Page.MODEL) }.testTag("settings-day-limit")) { Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18) }
            Setting("Providers that collect data", dataRule.label, R.drawable.gcai_glyph_shield, Modifier.clickable(enabled = !running, role = Role.Button) { openData() }.testTag("settings-data")) {
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
            }
            Group("Replies")
            if (newcomer()) Setting("Tool servers and drafts", "Save an MCP server, or write a message for later. Chats can use tools once an AI is connected.",
                R.drawable.gcai_glyph_tools, Modifier.clickable(role = Role.Button) { openWorkspace() }.testTag("connected-open-workspace")) {
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
            Setting("Interactive answers", if (interactive) "Any reply can include a small tool, such as a calculator or a quiz. It runs on this phone and cannot send or change anything." + (if (own()) "" else " Every message costs slightly more.")
                else "Only when you ask for one with the + button. Turn on to let any reply include one." + (if (own()) "" else " Every message then costs slightly more."), R.drawable.gcai_glyph_interactive) {
                Switch(checked = interactive, enabled = !running, onCheckedChange = {
                    interactive = it; preferences().edit().putBoolean("interactive_answers", it).apply() },
                    modifier = Modifier.testTag("connected-interactive").semantics { contentDescription = "Interactive answers" })
            }
            Setting("Link previews", if (linkPreviews) "Loads the title and picture of links that you wrote or a tool gave. The site then sees this phone's address. Never in private chats." else "Off. Links show their name and site only.", R.drawable.gcai_glyph_globe) {
                Switch(checked = linkPreviews, onCheckedChange = { linkPreviews = it; preferences().edit().putBoolean("link_previews", it).apply(); if (!it) LinkPeek.forget() },
                    modifier = Modifier.testTag("settings-links").semantics { contentDescription = "Link previews" })
            }
            Group("Voice")
            Setting("Hey GoreeCloud", if (Hey.on(this@ConnectedChatActivity)) Hey.state.said else "Off. Call it without touching the phone", R.drawable.gcai_glyph_mic, Modifier.clickable(role = Role.Button) { failure = null; openPage(Page.HEY) }.testTag("settings-hey")) {
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
            Group("Projects")
            Setting("Pinned projects", "Up to ${PinnedProjects.MOST} at the top", R.drawable.gcai_glyph_pinned) {
                Stepper(pinLimit, 1..PinnedProjects.MOST, "pinned projects", "settings-pins") { pinLimit = it; preferences().edit().putInt("project_pin_limit", it).apply() }
            }
            Group("Appearance")
            Setting("Frosted glass", if (canGlass) "The sidebar, message box and top bar show a blurred view of the page behind them. Turn this off for solid surfaces."
                else if (android.os.Build.VERSION.SDK_INT < 31) "Needs Android 12 or newer. Surfaces are solid on this phone." else "Off, because Android is set to stronger contrast or fewer blur effects.", R.drawable.gcai_glyph_glass) {
                Switch(checked = glass && canGlass, enabled = canGlass, onCheckedChange = { glass = it; preferences().edit().putBoolean("glass", it).apply() },
                    modifier = Modifier.testTag("connected-glass").semantics { contentDescription = "Frosted glass" })
            }
            Group("Privacy")
            Setting("Save chats", "Encrypted on this phone only. Turning this off keeps chats already saved.",
                R.drawable.gcai_glyph_save) {
                Switch(checked = saveChats, enabled = !running, onCheckedChange = { changeSaving(it) },
                    modifier = Modifier.testTag("connected-save-chats").semantics { contentDescription = "Save chats" })
            }
            Setting("Screenshots", Screens.said(), R.drawable.gcai_glyph_phone, Modifier.clickable(role = Role.Button) { choosingScreens = true }.testTag("settings-screens")) {
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
            Group("Chats on this phone")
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
            val nothing = chats.isEmpty() && projects.isNullOrEmpty() && tasks.isNullOrEmpty()
            Setting("Back up chats and projects", if (nothing) "Nothing saved yet" else "Save one encrypted file with your " + amounts(chats.size, projects.orEmpty().size, 0, prompts.size, tasks = tasks.orEmpty().size) +
                ". Project files, what projects remember, and the pictures, sounds and videos in chats are included. Your AI key or access token, tool servers, drafts outside a project and what the Smart Router learned are not.",
                R.drawable.gcai_glyph_download, Modifier.clickable(enabled = !running && !diskBusy && !nothing, role = Role.Button) {
                    clearPhrase(); notice = null; backupOpen = true }.testTag("connected-backup"))
            Setting("Restore from a backup", "Add chats and projects from a backup file. Nothing on this phone is overwritten.", R.drawable.gcai_glyph_upload,
                Modifier.clickable(enabled = !running && !diskBusy, role = Role.Button) {
                    notice = null; picker { pickBackup.launch(arrayOf("*/*")) } }.testTag("connected-restore"))
            Column(Modifier.padding(horizontal = 20.dp)) { Progress() }
            Group("Help")
            Setting("Help", "Setup, tips, widgets and reporting a problem", R.drawable.gcai_glyph_question, Modifier.clickable(role = Role.Button) { openPage(Page.HELP) }.testTag("settings-help")) {
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
            Group("About")
            Setting("Version " + BuildConfig.VERSION_NAME.removeSuffix("-connected-candidate"), "Development build, not a stable release. Icons by Phosphor, MIT license. Hey GoreeCloud uses sherpa-onnx, Apache License 2.0, and ONNX Runtime, MIT license.", R.drawable.gcai_glyph_info)
            failure?.let { Notice(it, Modifier.padding(horizontal = 20.dp)) }
        }
    }

    @Composable private fun ModelPage(running: Boolean, keyReady: Boolean, modifier: Modifier, rest: () -> Unit) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            Setting(if (automatic) routerMode.label else "One exact model", if (automatic) routerMode.does else "You review every message before it is sent", if (automatic) routerMode.icon else R.drawable.gcai_glyph_star,
                Modifier.clickable(enabled = !running, role = Role.Button) { choosingMode = true }.testTag("router-mode")) { Text("Change", style = MaterialTheme.typography.labelLarge, color = palette.action) }
            if (automatic) RouterPart(running)
            if (!automatic) Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                HorizontalDivider(color = palette.line)
                Text("Use exact OpenRouter names. You review every message before it is sent.",
                    style = MaterialTheme.typography.bodyMedium, color = palette.soft)
                val shape = RoundedCornerShape(16.dp)
                OutlinedTextField(model, { if (it.length <= 128) model = it }, label = { Text("Model ID") }, shape = shape,
                    singleLine = true, enabled = !running, modifier = Modifier.fillMaxWidth().testTag("connected-model"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = foreground && !diskBusy && !running && !catalogLoading && keyReady,
                        onClick = { rest(); catalogReview = true },
                        modifier = Modifier.testTag("connected-catalog-load")) { Text("Load model catalog") }
                    if (catalogLoading) TextButton(onClick = { stopCatalog(); catalogStatus = "Catalog stopped." }) { Text("Cancel") }
                    else if (catalog.isNotEmpty()) TextButton(onClick = { catalogOpen = true }) { Text("Browse models") }
                }
                if (catalogLoading) ListBones("Asking OpenRouter for its models", Modifier.padding(top = 8.dp), 4) else catalogStatus?.let {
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

    @Composable private fun MoveRow(name: String, project: WorkspaceStore.Project?, current: Boolean, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(enabled = !current, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            if (project == null) Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) { Glyph(R.drawable.gcai_glyph_chat, palette.soft) }
            else Emblem(project.glyph, project.color, 40.dp)
            Text(name, style = MaterialTheme.typography.bodyLarge, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
            if (current) Glyph(R.drawable.gcai_glyph_check, palette.action, size = 20)
        }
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
        moving?.let { chat ->
            AlertDialog(onDismissRequest = { moving = null }, title = { Text("Move to a project") },
                text = { LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    if (chat.project != 0L) item { MoveRow("No project", null, false) { moveChat(chat, 0) } }
                    items(projects.orEmpty(), key = { it.id }) { MoveRow(it.name, it, it.id == chat.project) { moveChat(chat, it.id) } }
                } },
                confirmButton = { TextButton(onClick = { moving = null }) { Text("Cancel") } })
        }
        if (movingPicked) AlertDialog(onDismissRequest = { movingPicked = false }, title = { Text("Move to a project") },
            text = { LazyColumn(Modifier.heightIn(max = 380.dp)) {
                if (picked().any { it.project != 0L }) item { MoveRow("No project", null, false) { movePicked(0) } }
                items(projects.orEmpty(), key = { it.id }) { MoveRow(it.name, it, false) { movePicked(it.id) } }
            } },
            confirmButton = { TextButton(onClick = { movingPicked = false }) { Text("Cancel") } })
        if (deletingPicked) picked().let { all -> AlertDialog(onDismissRequest = { deletingPicked = false },
            title = { Text(if (all.size == 1) "Delete this chat?" else "Delete ${all.size} chats?") },
            text = { Text((if (all.size == 1) "\u201c" + all[0].title + "\u201d is" else "They are") + " deleted for good" + (if (Accounts.list(this@ConnectedChatActivity).all.any { it.id == account && it.home == AccountList.Home.SERVER }) ", here and on your server" else "") + ". Only a backup you made can bring back what is gone. To keep them out of the way, archive them instead.") },
            confirmButton = { TextButton(enabled = foreground, onClick = { deletePicked() }, modifier = Modifier.testTag("picked-delete-yes")) { Text("Delete", color = palette.danger) } },
            dismissButton = { TextButton(onClick = { deletingPicked = false }) { Text("Keep") } }) }
        deletingProject?.let { project ->
            val inside = chats.count { it.project == project.id }
            AlertDialog(onDismissRequest = { deletingProject = null }, title = { Text("Delete this project?") },
                text = { Text("\u201c" + project.name + "\u201d, its instructions, files and drafts will be permanently deleted from this phone. Only a backup you made can bring them back. " +
                    if (inside == 0) "It has no saved chats." else "Its " + chatsLabel(inside) + " will be kept on Home.") },
                confirmButton = { TextButton(enabled = foreground && !diskBusy, onClick = { deleteProject(project) }) { Text("Delete project", color = palette.danger) } },
                dismissButton = { TextButton(onClick = { deletingProject = null }) { Text("Cancel") } })
        }
        if (leaveTask) AlertDialog(onDismissRequest = { leaveTask = false }, title = { Text("Leave without saving?") }, text = { Text("What you changed in this task is not saved.") },
            confirmButton = { TextButton(onClick = { leaveTask = false; taskEdit = null; openPage(Page.SCHEDULED) }) { Text("Leave") } },
            dismissButton = { TextButton(onClick = { leaveTask = false }) { Text("Keep editing") } })
        leaveInstructions?.let { next ->
            AlertDialog(onDismissRequest = { leaveInstructions = null }, title = { Text("Save your changes?") },
                text = { Text("You changed this project's instructions.") },
                confirmButton = { TextButton(enabled = !diskBusy, onClick = { leaveInstructions = null; saveInstructions(next) }) { Text("Save") } },
                dismissButton = { TextButton(onClick = { leaveInstructions = null; newInstructions = null; next() }) { Text("Discard") } })
        }
        openFile?.let { (item, text) ->
            AlertDialog(onDismissRequest = { openFile = null }, title = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("These are the words the model reads from this file.")
                    Text(if (text.length > 20_000) text.take(20_000) + "\u2026" else text, style = MaterialTheme.typography.bodyMedium, color = palette.text,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp).background(palette.well, RoundedCornerShape(16.dp))
                            .verticalScroll(rememberScrollState()).padding(16.dp).testTag("project-file-text"))
                } },
                confirmButton = { TextButton(onClick = { openFile = null }) { Text("Done") } },
                dismissButton = { TextButton(enabled = !diskBusy, onClick = { removeFile(item) }) { Text("Remove file", color = palette.danger) } })
        }
        endPrivate?.let { next ->
            AlertDialog(onDismissRequest = { endPrivate = null }, title = { Text("End this private chat?") },
                text = { Text("It was never saved, so it will be gone from this phone. This does not delete anything from OpenRouter.") },
                confirmButton = { TextButton(onClick = { endPrivateChat(next) }) { Text("End chat") } },
                dismissButton = { TextButton(onClick = { endPrivate = null }) { Text("Stay") } })
        }
        resetReview?.let { fresh ->
            AlertDialog(onDismissRequest = { resetReview = null },
                title = { Text("Start a new chat?") },
                text = { Text("The open chat is not saved. Starting a new one clears it. " + (if (fresh.sends) "What you just typed is kept and sent. " else "") + "This does not delete anything from OpenRouter.") },
                confirmButton = { TextButton(onClick = { resetReview = null; fresh.go() }) { Text("New chat") } },
                dismissButton = { TextButton(onClick = { resetReview = null }) { Text("Cancel") } })
        }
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
                        Text(if (review.mayKeep) "This provider may keep what you send, or train on it. You allowed that in Settings. No fallback." else "Zero-retention routing requested; upstream policy is not independently verified. No fallback.")
                        if (review.guide.isNotEmpty()) {
                            Text("How to write interactive answers, sent first", style = MaterialTheme.typography.titleSmall)
                            Text(review.guide)
                        }
                        if (review.instructions.isNotEmpty()) {
                            Text("Project instructions to send", style = MaterialTheme.typography.titleSmall)
                            Text(review.instructions)
                        }
                        if (review.sources.isNotEmpty()) Text("Project files to send in full: " + review.sources.joinToString(", ") { it.name })
                        if (review.given.isNotEmpty()) Text("Pictures and files to send in full: " + review.given.joinToString(", ") { it.name })
                        if (review.history.exchanges().isNotEmpty()) {
                            Text("Earlier completed exchanges to resend", style = MaterialTheme.typography.titleSmall)
                            review.history.exchanges().forEach { exchange ->
                                Text("You: " + exchange.prompt)
                                if (exchange.given.isNotEmpty()) Text("With: " + exchange.given.joinToString(", ") { it.name })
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
                    if (chargeAccepted) approve(review, reviewedPrompt)
                }) { Text("Send to OpenRouter") } },
                dismissButton = { TextButton(onClick = { clearReview() }) { Text("Cancel") } })
        }
    }
}
