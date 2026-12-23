package com.goreecloud.ai.preview

import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.provider.Settings
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.unit.dp
import com.goreecloud.ui.material3.GoreeCloudExpressiveTheme
import com.goreecloud.ui.material3.GoreeExpressiveSegments
import com.goreecloud.ui.material3.GoreeSegment
import kotlinx.coroutines.launch

/** Offline preview: no implicit context, network access or synthetic replies. */
class MainActivity : ComponentActivity() {
    // Keep editor contents in RAM across configuration changes, never in a Bundle or database.
    class LandingDraftMemory : ViewModel() {
        val prompt = mutableStateOf("")
        val selectedId = mutableStateOf<Long?>(null)
        fun clear() {
            prompt.value = ""
            selectedId.value = null
        }
    }
    private class ProjectDraftMemory : ViewModel() {
        private var projectId: Long? = null
        val prompt = mutableStateOf("")
        val editingDraft = mutableStateOf<WorkspaceStore.Draft?>(null)
        fun enter(id: Long?) {
            if (projectId != id) {
                clear()
                projectId = id
            }
        }
        fun clear() {
            prompt.value = ""
            editingDraft.value = null
        }
    }
    private class PersonalDraftMemory : ViewModel() {
        val prompt = mutableStateOf("")
        val editing = mutableStateOf<PersonalDraftStore.Draft?>(null)
        fun clear() {
            prompt.value = ""
            editing.value = null
        }
    }
    private val personalDraft by lazy {
        ViewModelProvider(this, viewModelFactory { initializer { PersonalDraftMemory() } })[PersonalDraftMemory::class.java]
    }
    private val landingDraft by lazy { ViewModelProvider(this)[LandingDraftMemory::class.java] }
    private val projectDraft by lazy {
        ViewModelProvider(this, viewModelFactory { initializer { ProjectDraftMemory() } })[ProjectDraftMemory::class.java]
    }
    /** Unsaved title edits and searches live only in memory across configuration changes. */
    private class ConversationTitleMemory : ViewModel() {
        val text = mutableStateOf("")
        val titleFilter = mutableStateOf("")
        private var id = -1L
        private var revision = -1L

        fun bind(target: PersonalConversationStore.Conversation?) {
            val nextId = target?.id ?: -1L
            val nextRevision = target?.revision ?: -1L
            if (id == nextId && revision == nextRevision) return
            id = nextId
            revision = nextRevision
            text.value = target?.title ?: ""
        }

        fun clear() {
            id = -1L
            revision = -1L
            text.value = ""
        }
    }
    private val conversationTitle by lazy {
        ViewModelProvider(this, viewModelFactory { initializer { ConversationTitleMemory() } })[ConversationTitleMemory::class.java]
    }
    private lateinit var store: WorkspaceStore
    private lateinit var mcpStore: McpDefinitionStore
    private lateinit var openRouterVault: OpenRouterKeyVault
    private var showConnections by mutableStateOf(false)
    private lateinit var personalStore: PersonalDraftStore
    private lateinit var conversationStore: PersonalConversationStore
    private var showConversations by mutableStateOf(false)
    private var conversations by mutableStateOf(emptyList<PersonalConversationStore.Conversation>())
    private var conversationSelection by mutableStateOf<PersonalConversationStore.Conversation?>(null)
    private var conversationHistory by mutableStateOf(emptyList<PersonalConversationStore.Turn>())
    private var showPersonal by mutableStateOf(false)
    private var personalDrafts by mutableStateOf(emptyList<PersonalDraftStore.Draft>())
    private var project by mutableStateOf<WorkspaceStore.Project?>(null)
    private var projects by mutableStateOf(emptyList<WorkspaceStore.Project>())
    private var drafts by mutableStateOf(emptyList<WorkspaceStore.Draft>())
    private var settings by mutableStateOf(false)
    private var showProjects by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private data class Review(val title: String, val message: String, val action: () -> Unit)
    private var review by mutableStateOf<Review?>(null)

    private val connected = BuildConfig.CONNECTED_CANDIDATE

    private fun openConnectedChat(draft: String? = null, project: Long = 0L, chat: String? = null) {
        startActivity(android.content.Intent().setClassName(packageName,
            "com.goreecloud.ai.preview.ConnectedChatActivity").putExtra("draft", draft)
            .putExtra("project", project).putExtra("chat", chat)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A normal launch of the connected build opens the chat. Its menu leads back to this workspace.
        if (savedInstanceState == null && BuildConfig.CONNECTED_CANDIDATE &&
            intent?.hasCategory(android.content.Intent.CATEGORY_LAUNCHER) == true) {
            openConnectedChat()
            finish()
            return
        }
        store = WorkspaceStore(this)
        mcpStore = McpDefinitionStore(this, store)
        openRouterVault = OpenRouterKeyVault(this)
        personalStore = PersonalDraftStore(this)
        conversationStore = PersonalConversationStore(this)
        safely {
            val id = savedInstanceState?.getLong("project", -1L) ?: -1L
            val restoredConversationId = savedInstanceState?.getLong("selectedConversation", -1L) ?: -1L
            val asked = if (savedInstanceState == null) intent.getLongExtra("project", 0L) else 0L
            if (id >= 0) open(id)
            else if (asked > 0) open(asked)
            else if (savedInstanceState?.getBoolean("conversationsPage") == true)
                openConversations(restoredConversationId, restoreDraft = true)
            else if (savedInstanceState?.getBoolean("personalPage") == true) openPersonal()
            else home(savedInstanceState?.getBoolean("projectsPage") ?: false)
        }
        showConnections = savedInstanceState?.getBoolean("connectionsPage") == true
        setContent { Workspace() }
    }
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        val asked = intent.getLongExtra("project", 0L)
        if (asked > 0 && project?.id != asked) safely { open(asked) }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("project", project?.id ?: -1L)
        outState.putBoolean("projectsPage", showProjects)
        outState.putBoolean("connectionsPage", showConnections)
        outState.putBoolean("personalPage", showPersonal)
        outState.putBoolean("conversationsPage", showConversations)
        outState.putLong("selectedConversation", if (showConversations) conversationSelection?.id ?: -1L else -1L)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() {
        if (::conversationStore.isInitialized) conversationStore.close()
        if (::personalStore.isInitialized) personalStore.close()
        if (::mcpStore.isInitialized) mcpStore.close()
        if (::store.isInitialized) store.close()
        super.onDestroy()
    }
    private fun safely(action: () -> Unit) {
        try { action() }
        catch (e: IllegalArgumentException) { error = e.message ?: "Review input." }
        catch (_: SQLiteException) { error = "Local workspace unavailable. Reopen before retrying." }
        catch (_: IllegalStateException) { error = "Local workspace unavailable. Reopen before retrying." }
    }
    private fun home(projectList: Boolean = true) {
        val loaded = store.projects()
        projectDraft.enter(null)
        personalDraft.clear()
        projects = loaded
        showPersonal = false
        personalDrafts = emptyList()
        showConversations = false
        conversations = emptyList()
        conversationTitle.titleFilter.value = ""
        clearConversationSelection()
        showProjects = projectList
        project = null
        drafts = emptyList()
        settings = false
    }
    private fun open(id: Long) {
        val loaded = store.read(id)
        val saved = store.drafts(id)
        projectDraft.enter(id)
        personalDraft.clear()
        showPersonal = false
        personalDrafts = emptyList()
        showConversations = false
        conversations = emptyList()
        conversationTitle.titleFilter.value = ""
        clearConversationSelection()
        project = loaded
        drafts = saved
        settings = false
    }
    private fun openPersonal() {
        val loaded = personalStore.drafts()
        projectDraft.enter(null)
        project = null
        drafts = emptyList()
        settings = false
        showProjects = false
        personalDrafts = loaded
        showPersonal = true
        showConversations = false
        conversations = emptyList()
        conversationTitle.titleFilter.value = ""
        clearConversationSelection()
    }
    private fun clearConversationSelection(preserveTitleDraft: Boolean = false) {
        conversationSelection = null
        conversationHistory = emptyList()
        if (!preserveTitleDraft) conversationTitle.clear()
    }
    private fun openConversationDetail(id: Long) {
        val item = conversationStore.read(id)
        val history = conversationStore.turns(item.id, item.revision)
        conversationSelection = item
        conversationHistory = history
        conversationTitle.bind(item)
    }
    private fun openConversations(restoreId: Long = -1L, restoreDraft: Boolean = false) {
        val loaded = conversationStore.conversations()
        projectDraft.enter(null)
        personalDraft.clear()
        project = null
        drafts = emptyList()
        settings = false
        showProjects = false
        showPersonal = false
        personalDrafts = emptyList()
        conversations = loaded
        if (!restoreDraft) conversationTitle.titleFilter.value = ""
        clearConversationSelection(preserveTitleDraft = restoreDraft)
        showConversations = true
        // Reload saved content; retain a volatile draft only for the same ID and revision.
        if (loaded.any { it.id == restoreId }) openConversationDetail(restoreId)
        else conversationTitle.bind(null)
    }
    private fun confirm(title: String, message: String, action: () -> Unit) {
        review = Review(title, message, action)
    }
    private fun leave(dirty: Boolean, action: () -> Unit) {
        if (dirty) confirm("Discard unsaved edits?", "Only explicitly saved content is retained.", action)
        else safely(action)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable private fun Workspace() {
        val p = project
        val systemDark = isSystemInDarkTheme()
        val dark = when (p?.theme) { "dark" -> true; "light" -> false; else -> systemDark }
        val accent = Color(android.graphics.Color.parseColor(p?.color ?: "#2563EB"))
        val reduceMotion = Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        SideEffect {
            val transparent = android.graphics.Color.TRANSPARENT
            val bars = if (dark) SystemBarStyle.dark(transparent)
                else SystemBarStyle.light(transparent, transparent)
            enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        ShellTheme(accent, dark, reduceMotion) {
            Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp)) {
                    val enlarged = LocalDensity.current.fontScale > 1.2f
                    // The connected app gives each page its own title and Back, like the chat.
                    if (!connected) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_ai_mark), contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(28.dp))
                        Text("GoreeCloud AI", modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium)
                        if (!enlarged) Text("Offline preview", style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (enlarged) Text("Offline preview", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Synthetic data only · Nothing is sent",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 4.dp))
                    }
                    if (showConnections) key(p?.id) { ConnectionsScreen(p) }
                    else if (p == null) {
                        if (showConversations) ConversationsScreen()
                        else if (showPersonal) PersonalScreen()
                        else if (connected) HubScreen()
                        else if (showProjects) HomeScreen() else LandingScreen()
                    }
                    else key(p.id, p.revision, settings) {
                        if (settings) SettingsScreen(p) else ProjectScreen(p)
                    }
                }
            }
            review?.let { r ->
                AlertDialog(onDismissRequest = { review = null },
                    title = { Text(r.title) }, text = { Text(r.message) },
                    confirmButton = { TextButton(onClick = { review = null; safely(r.action) }) { Text("Confirm") } },
                    dismissButton = { TextButton(onClick = { review = null }) { Text("Cancel") } })
            }
            error?.let { message ->
                AlertDialog(onDismissRequest = { error = null }, title = { Text("Review workspace") },
                    text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } })
            }
        }
    }
    @Composable private fun ShellTheme(accent: Color, dark: Boolean, reduceMotion: Boolean, content: @Composable () -> Unit) {
        if (connected) ChatTheme(dark, content)
        else GoreeCloudExpressiveTheme(customAccent = accent, darkTheme = dark, reduceMotion = reduceMotion, content = content)
    }

    /** The same top row as the chat: Back, one title, and at most one action. */
    @Composable private fun PageHeader(title: String, backName: String, onBack: () -> Unit, action: (@Composable () -> Unit)? = null) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.offset(x = (-12).dp).testTag("page-back").semantics { contentDescription = backName }) {
                Glyph("back")
            }
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            action?.invoke()
        }
    }

    @Composable private fun HubRow(glyph: String, title: String, detail: String, tag: String, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick)
            .testTag(tag).heightIn(min = 60.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(glyph, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Glyph("chevron", Modifier, MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    private fun pagePadding(usual: Int) = PaddingValues(top = if (connected) 0.dp else usual.dp, bottom = usual.dp)

    @Composable private fun SectionTitle(text: String) = Text(text, style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp).semantics { heading() })

    /** Projects and tools in the connected app. It only offers what works here and says what does not yet. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Composable private fun HubScreen() {
        var creating by remember { mutableStateOf(false) }
        var name by remember { mutableStateOf("") }
        var draftCount by remember { mutableIntStateOf(0) }
        var serverCount by remember { mutableIntStateOf(0) }
        var olderCount by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { safely {
            draftCount = personalStore.drafts().size
            serverCount = mcpStore.list(McpDefinitionStore.PERSONAL).definitions.size
            olderCount = conversationStore.conversations().size
        } }
        BackHandler { finish() }
        PageHeader("Projects and tools", "Back to chat", { finish() })
        LazyColumn(Modifier.fillMaxSize().testTag("hub-screen"), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                SectionTitle("Projects")
                Text("Give a topic its own instructions, chats and drafts. A chat follows a project only when you start it there.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(projects, key = { it.id }) { ProjectTile(it) { safely { open(it.id) } } }
            if (projects.size < WorkspaceRules.MAX_PROJECTS) item {
                TextButton(onClick = { name = ""; creating = true }, contentPadding = PaddingValues(horizontal = 0.dp),
                    modifier = Modifier.heightIn(min = 52.dp).testTag("hub-new-project")) {
                    Glyph("plus", tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(16.dp))
                    Text("New project", style = MaterialTheme.typography.bodyLarge)
                }
            }
            item {
                SectionTitle("Tools")
                HubRow("globe", "Tool servers", if (serverCount == 0) "Add an MCP server and see which tools it offers. Chat cannot use them yet."
                    else (if (serverCount == 1) "1 server saved." else "$serverCount servers saved.") + " Chat cannot use them yet.",
                    "open-connections") { showConnections = true }
                SectionTitle("Writing")
                HubRow("book", "Drafts", when (draftCount) { 0 -> "Write something now and use it in a chat later."
                    1 -> "1 draft"; else -> "$draftCount drafts" }, "open-personal-drafts") { safely { openPersonal() } }
                // Only for people who already have them. New chats are saved in the chat menu.
                if (olderCount > 0) HubRow("save", "Older local conversations", "Saved before chat was connected. Read only.",
                    "open-personal-conversations") { safely { openConversations() } }
            }
        }
        if (creating) AlertDialog(onDismissRequest = { creating = false }, modifier = Modifier.semantics { testTagsAsResourceId = true },
            title = { Text("New project") },
            text = { Field("Project name", name, 128, modifier = Modifier.testTag("hub-project-name")) { name = it } },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { safely { val id = store.create(name); creating = false; open(id) } },
                modifier = Modifier.testTag("hub-create-project")) { Text("Create project") } },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } })
    }

    /** Start or reopen a chat in this project, with the instructions it will send in plain view. */
    @Composable private fun ProjectChats(p: WorkspaceStore.Project, go: (() -> Unit) -> Unit) {
        val soft = MaterialTheme.colorScheme.onSurfaceVariant
        var chats by remember { mutableStateOf<List<ChatLibrary.Summary>?>(null) }
        var unavailable by remember { mutableStateOf(false) }
        LaunchedEffect(p.id) {
            chats = withContext(Dispatchers.IO) {
                try { ChatLibrary(applicationContext).list().chats.filter { it.project == p.id } } catch (_: java.io.IOException) { null }
            }
            unavailable = chats == null
        }
        Column(Modifier.fillMaxWidth()) {
            Button(onClick = { go { openConnectedChat(project = p.id) } }, colors = quietButton(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("project-new-chat")) { Text("New chat in this project") }
            SectionTitle("Instructions")
            Text(p.instructions.ifBlank { "None yet. Add some and every chat in this project will follow them." }, maxLines = 5,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                color = if (p.instructions.isBlank()) soft else MaterialTheme.colorScheme.onSurface)
            Box(Modifier.clickable(role = Role.Button) { settings = true }.heightIn(min = 48.dp).widthIn(min = 48.dp)
                .testTag("project-edit-instructions"), contentAlignment = Alignment.CenterStart) {
                Text(if (p.instructions.isBlank()) "Add instructions" else "Edit instructions",
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            SectionTitle("Chats")
            val known = chats
            if (known.isNullOrEmpty()) Text(if (unavailable) "Saved chats are unavailable right now." else if (known == null) "Opening saved chats…" else "Chats you start here will appear in this list.",
                style = MaterialTheme.typography.bodyLarge, color = soft)
            known?.forEach { chat ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) { go { openConnectedChat(chat = chat.id) } }
                    .heightIn(min = 52.dp).testTag("project-chat"), verticalAlignment = Alignment.CenterVertically) {
                    Text(chat.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Glyph("chevron", Modifier, soft)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    /** One saved draft in the connected app. Using it fills the chat composer and sends nothing. */
    @Composable private fun DraftRow(text: String, editing: Boolean, unsaved: Boolean, onEdit: () -> Unit, onRemove: () -> Unit) {
        Column(Modifier.fillMaxWidth()) {
            Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 6, overflow = TextOverflow.Ellipsis)
            Row(Modifier.offset(x = (-12).dp)) {
                // Closing this page makes Back in the chat leave the app, and Projects and tools start fresh.
                TextButton(onClick = { leave(unsaved) { openConnectedChat(text); finish() } }, modifier = Modifier.testTag("draft-use-in-chat")) { Text("Use in chat") }
                TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(enabled = !editing, onClick = onRemove) { Text("Remove") }
            }
            HorizontalDivider()
        }
    }

    @Composable private fun Field(label: String, value: String, limit: Int,
                                  multiline: Boolean = false, modifier: Modifier = Modifier,
                                  onChange: (String) -> Unit) {
        OutlinedTextField(value = value, onValueChange = { if (it.length <= limit) onChange(it) },
            label = { Text(label) }, singleLine = !multiline, minLines = if (multiline) 3 else 1,
            maxLines = if (multiline) 6 else 1, modifier = modifier.fillMaxWidth())
    }
    private fun glyphResource(name: String): Int = when (name) {
        "folder" -> R.drawable.gcai_glyph_folder; "code" -> R.drawable.gcai_glyph_code
        "book" -> R.drawable.gcai_glyph_book; "brain" -> R.drawable.gcai_glyph_brain
        "briefcase" -> R.drawable.gcai_glyph_briefcase; "house" -> R.drawable.gcai_glyph_house
        "flask" -> R.drawable.gcai_glyph_flask; "palette" -> R.drawable.gcai_glyph_palette
        "shield" -> R.drawable.gcai_glyph_shield; "star" -> R.drawable.gcai_glyph_star
        "globe" -> R.drawable.gcai_glyph_globe; "heart" -> R.drawable.gcai_glyph_heart
        "back" -> R.drawable.gcai_glyph_back; "plus" -> R.drawable.gcai_glyph_plus
        "settings" -> R.drawable.gcai_glyph_settings; "chevron" -> R.drawable.gcai_glyph_chevron
        "save" -> R.drawable.gcai_glyph_save; "spark" -> R.drawable.gcai_glyph_spark
        "menu" -> R.drawable.gcai_glyph_menu
        else -> R.drawable.gcai_glyph_folder
    }
    @Composable private fun Glyph(name: String, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
        Icon(painterResource(glyphResource(name)), contentDescription = null, modifier = modifier.size(22.dp), tint = tint)
    }
    @Composable private fun GlyphTile(name: String, bg: Color, fg: Color, size: Int = 44) {
        Surface(color = bg, contentColor = fg, shape = RoundedCornerShape(14.dp), modifier = Modifier.size(size.dp)) {
            Box(contentAlignment = Alignment.Center) { Glyph(name) }
        }
    }
    private fun accentColor(value: String): Color = try {
        Color(android.graphics.Color.parseColor(value))
    } catch (_: IllegalArgumentException) { Color(0xFF64748B) }

    @Composable private fun ProjectTile(p: WorkspaceStore.Project, onClick: () -> Unit) {
        Surface(onClick = onClick, color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(vertical = 8.dp, horizontal = if (connected) 0.dp else 4.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GlyphTile(p.glyph, accentColor(p.color).copy(alpha = .15f), MaterialTheme.colorScheme.onSurface)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!connected || p.description.isNotBlank()) Text(p.description.ifBlank { "Local project" }, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Glyph("chevron", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    @Composable private fun LandingScreen() {
        var prompt by landingDraft.prompt
        var selectedId by landingDraft.selectedId
        var expanded by remember { mutableStateOf(false) }
        var destinationFilter by remember { mutableStateOf("") }
        var creatingDestinationProject by remember { mutableStateOf(false) }
        var destinationProjectName by remember { mutableStateOf("") }
        val destinationPageSize = 8
        var destinationLimit by remember { mutableIntStateOf(destinationPageSize) }
        val chosen = projects.firstOrNull { it.id == selectedId }
        val focus = LocalFocusManager.current
        val dirty = prompt.isNotEmpty()
        val keyboard = LocalSoftwareKeyboardController.current
        val closeDestinationPicker: () -> Unit = {
            expanded = false
            destinationFilter = ""
            destinationLimit = destinationPageSize
            focus.clearFocus()
            keyboard?.hide()
        }
        val leaveLanding: (() -> Unit) -> Unit = { next ->
            leave(dirty) {
                landingDraft.clear()
                next()
            }
        }
        BackHandler(enabled = expanded || dirty) {
            if (expanded) closeDestinationPicker() else leaveLanding { finish() }
        }
        val beginDestinationCreation: () -> Unit = {
            focus.clearFocus()
            keyboard?.hide()
            creatingDestinationProject = true
        }
        if (creatingDestinationProject) {
            val dismissCreation = { creatingDestinationProject = false; destinationProjectName = "" }
            AlertDialog(
                modifier = Modifier.semantics { testTagsAsResourceId = true },
                onDismissRequest = dismissCreation,
                title = { Text("Create a local project") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("The new project will be selected. Your draft stays in the editor until you save it.")
                        Field("Project name", destinationProjectName, 128,
                            modifier = Modifier.testTag("home-new-destination-name")) { destinationProjectName = it }
                    }
                },
                dismissButton = { TextButton(onClick = dismissCreation) { Text("Cancel") } },
                confirmButton = {
                    TextButton(enabled = destinationProjectName.isNotBlank(), onClick = {
                        safely {
                            val id = store.create(destinationProjectName)
                            projects = store.projects()
                            selectedId = id
                            dismissCreation()
                            closeDestinationPicker()
                        }
                    }, modifier = Modifier.testTag("home-create-destination-confirm")) { Text("Create project") }
                }
            )
        }
        val landingScroll = rememberLazyListState()
        val landingScope = rememberCoroutineScope()
        LaunchedEffect(expanded) { if (expanded) landingScroll.scrollToItem(0) }
        val composer: @Composable () -> Unit = {
                Surface(shape = if (expanded) MaterialTheme.shapes.extraSmall else MaterialTheme.shapes.extraLarge,
                    color = if (expanded) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainerLow,
                    border = if (expanded) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!expanded) {
                            Text("New conversation draft", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
                            TextField(value = prompt, onValueChange = { if (it.length <= 32768) prompt = it },
                                placeholder = { Text("Write a message…") }, minLines = 1, maxLines = 4,
                                modifier = Modifier.fillMaxWidth().testTag("home-draft-editor"),
                                shape = RoundedCornerShape(16.dp),
                                colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                            TextButton(onClick = {
                                if (projects.isEmpty()) beginDestinationCreation()
                                else {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    destinationFilter = ""
                                    expanded = true
                                }
                            }, modifier = Modifier.fillMaxWidth().testTag("home-draft-project")) {
                                Glyph("folder"); Spacer(Modifier.width(8.dp))
                                Text(chosen?.let { "Project: " + it.name } ?: if (projects.isEmpty()) "Create a project" else "Choose a project",
                                    modifier = Modifier.weight(1f), maxLines = 2)
                                Glyph("chevron")
                            }
                        }
                        if (expanded) {
                            Text("Choose a project", style = MaterialTheme.typography.titleMedium)
                            if (dirty) Text("Your draft text is kept while you choose.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = closeDestinationPicker,
                                modifier = Modifier.testTag("home-close-destination-picker")) { Text("Close project picker") }
                            if (destinationLimit > destinationPageSize) {
                                TextButton(onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    destinationLimit = destinationPageSize
                                    landingScope.launch { landingScroll.scrollToItem(0) }
                                }, modifier = Modifier.testTag("home-collapse-destinations")) {
                                    Text("Show first $destinationPageSize projects")
                                }
                            }
                            OutlinedTextField(
                                value = destinationFilter,
                                onValueChange = { query ->
                                    if (query.length <= 128) {
                                        destinationFilter = query
                                        destinationLimit = destinationPageSize
                                    }
                                },
                                label = { Text("Filter destination projects") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("home-destination-filter"),
                                trailingIcon = if (destinationFilter.isEmpty()) null else ({
                                    val clearSearch: () -> Unit = {
                                        destinationFilter = ""
                                        destinationLimit = destinationPageSize
                                        focus.clearFocus()
                                        keyboard?.hide()
                                    }
                                    Box(
                                        modifier = Modifier.size(48.dp).clip(CircleShape)
                                            .clickable(role = Role.Button, onClick = clearSearch)
                                            .clearAndSetSemantics {
                                                testTag = "home-clear-destination-filter"
                                                contentDescription = "Clear destination filter"
                                                role = Role.Button
                                                onClick { clearSearch(); true }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("×", style = MaterialTheme.typography.titleLarge)
                                    }
                                })
                            )
                            val searchTerms = destinationFilter.split(' ', '\t', '\n', '\r').filter { it.isNotBlank() }
                            val matching = if (searchTerms.isEmpty()) projects else {
                                val (nameMatches, descriptionMatches) = projects.filter { candidate ->
                                    searchTerms.all { term ->
                                        candidate.name.contains(term, ignoreCase = true) ||
                                            candidate.description.contains(term, ignoreCase = true)
                                    }
                                }.partition { candidate ->
                                    searchTerms.all { candidate.name.contains(it, ignoreCase = true) }
                                }
                                nameMatches + descriptionMatches
                            }
                            if (searchTerms.isNotEmpty() || matching.isEmpty() || matching.size > destinationPageSize) {
                                val shownCount = minOf(destinationLimit, matching.size)
                                val resultSummary = when {
                                    matching.isEmpty() -> "No matching destination projects."
                                    matching.size > destinationPageSize && searchTerms.isEmpty() ->
                                        "Showing $shownCount of ${matching.size} projects"
                                    matching.size > destinationPageSize ->
                                        "Showing $shownCount of ${matching.size} matching projects"
                                    matching.size == 1 -> "1 matching project"
                                    else -> "${matching.size} matching projects"
                                }
                                Text(resultSummary, style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("home-destination-result-summary")
                                        .semantics { liveRegion = LiveRegionMode.Polite })
                            }
                            matching.take(destinationLimit).forEach { item ->
                                TextButton(onClick = {
                                    val assignDestination = {
                                        selectedId = item.id
                                        closeDestinationPicker()
                                    }
                                    if (dirty && selectedId != item.id && selectedId != null) {
                                        focus.clearFocus()
                                        keyboard?.hide()
                                        confirm("Change draft destination?",
                                            "Your text will be kept. Saving it will use the newly selected project.",
                                            assignDestination)
                                    } else assignDestination()
                                }, modifier = Modifier.fillMaxWidth().testTag("home-destination-option-" + item.id)) {
                                    Glyph(item.glyph); Spacer(Modifier.width(8.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        if (item.description.isNotBlank()) Text(item.description,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (selectedId == item.id) Text("Current destination",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            if (matching.size > destinationLimit) {
                                val nextCount = minOf(destinationPageSize, matching.size - destinationLimit)
                                TextButton(onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    destinationLimit += nextCount
                                }, modifier = Modifier.testTag("home-show-more-destinations")) {
                                    Text(if (nextCount == 1) "Show 1 more project" else "Show $nextCount more projects")
                                }
                            }
                            if (projects.size < WorkspaceRules.MAX_PROJECTS) {
                                TextButton(onClick = beginDestinationCreation,
                                    modifier = Modifier.testTag("home-create-destination-from-picker")) {
                                    Text("Create a new project")
                                }
                            }
                        }
                        if (!expanded) {
                            if (dirty) {
                                TextButton(onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    confirm("Clear this draft?", "Only the text in this editor will be cleared. Saved drafts and the selected project stay unchanged.") {
                                        prompt = ""
                                    }
                                }, modifier = Modifier.testTag("home-clear-draft-text")) { Text("Clear draft text") }
                            }
                            if (chosen != null) {
                                TextButton(onClick = { selectedId = null; focus.clearFocus() },
                                    modifier = Modifier.testTag("home-clear-project")) { Text("Clear project selection") }
                            }
                            if (chosen == null && prompt.isNotBlank()) {
                                Text(
                                    "Save to Personal drafts, or choose a project.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(start = 6.dp).testTag("home-draft-destination-hint")
                                )
                            }
                            Button(enabled = chosen != null && prompt.isNotBlank(), onClick = {
                                safely {
                                    val target = chosen ?: return@safely
                                    val value = WorkspaceRules.text(prompt, 32768, true)
                                    confirm("Save local draft?", "This draft stays in " + target.name + ". No request is sent.") {
                                        store.saveDraft(target.id, value); landingDraft.clear(); open(target.id)
                                    }
                                }
                            }, modifier = Modifier.fillMaxWidth().testTag("home-save-draft")) {
                                Glyph("save"); Spacer(Modifier.width(8.dp)); Text("Save draft locally")
                            }
                            if (chosen == null && prompt.isNotBlank()) {
                                OutlinedButton(onClick = {
                                    safely {
                                        if (selectedId != null) return@safely
                                        val value = WorkspaceRules.text(prompt, 32768, true)
                                        focus.clearFocus()
                                        keyboard?.hide()
                                        confirm("Save personal draft?", "This draft stays on this device, outside any project. Nothing is sent.") {
                                            personalStore.save(value)
                                            landingDraft.clear()
                                            openPersonal()
                                        }
                                    }
                                }, modifier = Modifier.fillMaxWidth().testTag("home-save-personal-draft")) {
                                    Text("Save to Personal drafts")
                                }
                            }
                            Text("Local drafts only. AI responses are not connected.", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
        }
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val navigationScope = rememberCoroutineScope()
        val closeNavigation: () -> Unit = { navigationScope.launch { drawerState.close() }; Unit }
        BackHandler(drawerState.isOpen) { closeNavigation() }
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = !expanded && drawerState.isOpen,
            drawerContent = {
                ModalDrawerSheet {
                    Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("Workspace", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = closeNavigation) { Text("Close") }
                        }
                        TextButton(onClick = { closeNavigation(); leaveLanding { home(true) } },
                            modifier = Modifier.fillMaxWidth().testTag("open-projects")) {
                            Glyph("folder"); Spacer(Modifier.width(8.dp)); Text("Projects", modifier = Modifier.weight(1f))
                        }
                        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(onClick = { closeNavigation(); leaveLanding { openPersonal() } },
                                modifier = Modifier.fillMaxWidth().testTag("open-personal-drafts")) {
                                Glyph("book"); Spacer(Modifier.width(6.dp)); Text("Personal drafts")
                            }
                            TextButton(onClick = {
                                closeNavigation()
                                // Opening saved history is not a decision to discard the Home editor.
                                focus.clearFocus()
                                keyboard?.hide()
                                safely { openConversations() }
                            }, modifier = Modifier.fillMaxWidth().testTag("open-personal-conversations")) {
                                Glyph("book"); Spacer(Modifier.width(6.dp)); Text("Personal conversations")
                            }
                            TextButton(onClick = { closeNavigation(); showConnections = true },
                                modifier = Modifier.fillMaxWidth().testTag("open-connections")) {
                                Glyph("settings"); Spacer(Modifier.width(8.dp)); Text("Models and connections", modifier = Modifier.weight(1f))
                            }
                            if (BuildConfig.CONNECTED_CANDIDATE) TextButton(onClick = {
                                closeNavigation()
                                focus.clearFocus()
                                keyboard?.hide()
                                openConnectedChat()
                            }, modifier = Modifier.fillMaxWidth().testTag("open-connected-chat")) {
                                Glyph("globe"); Spacer(Modifier.width(8.dp))
                                Text("Chat", modifier = Modifier.weight(1f))
                            }
                            HorizontalDivider()
                            Text("Recent projects", style = MaterialTheme.typography.titleMedium)
                            if (projects.isEmpty()) {
                                Text("No projects yet", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                TextButton(onClick = { closeNavigation(); leaveLanding { home(true) } }) { Glyph("plus"); Text("Create your first project") }
                            } else {
                                projects.take(3).forEach { item -> ProjectTile(item) { closeNavigation(); leaveLanding { open(item.id) } } }
                                if (projects.size > 3) TextButton(onClick = { closeNavigation(); leaveLanding { home(true) } }) { Text("Browse projects (" + projects.size + ")") }
                            }
                        }
                    }
                }
            }
        ) {
            BoxWithConstraints(Modifier.fillMaxSize().testTag("conversation-home")) {
                if (expanded) {
                    LazyColumn(Modifier.fillMaxSize(), state = landingScroll,
                        contentPadding = PaddingValues(bottom = 12.dp)) {
                        item { composer() }
                    }
                } else {
                    val viewport = maxHeight
                    // The editor stays in this composition through IME, text changes and resize.
                    // The whole workspace can scroll when text or the viewport needs more room.
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        Column(Modifier.fillMaxWidth().heightIn(min = viewport),
                            verticalArrangement = Arrangement.SpaceBetween) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    navigationScope.launch { drawerState.open() }
                                }, modifier = Modifier.testTag("open-navigation").semantics {
                                    contentDescription = "Open navigation"
                                }) { Glyph("menu") }
                                Text(chosen?.name ?: "Personal workspace", modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge, maxLines = 2,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("What would you like to work on?", style = MaterialTheme.typography.headlineMedium,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                            Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp)) {
                                composer()
                            }
                        }
                    }
                }
            }
        }
    }
    @Composable private fun ConnectionsScreen(p: WorkspaceStore.Project?) {
        val scope = p?.id ?: McpDefinitionStore.PERSONAL
        var snapshot by remember { mutableStateOf<McpDefinitionStore.Snapshot?>(null) }
        var label by remember { mutableStateOf("") }
        var endpoint by remember { mutableStateOf("") }
        var purpose by remember { mutableStateOf("general") }
        val dirty = label.isNotEmpty() || endpoint.isNotEmpty()
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        var keyConfigured by remember { mutableStateOf<Boolean?>(null) }
        var keyDialog by remember { mutableStateOf(false) }
        var fixtureKey by remember { mutableStateOf("") }
        fun readKeyStatus() { safely { keyConfigured = openRouterVault.configured(scope) } }
        val back = { leave(dirty) { showConnections = false } }
        fun reload() { safely { snapshot = mcpStore.list(scope) } }
        LaunchedEffect(scope) { reload(); readKeyStatus() }
        if (keyDialog) {
            val dismiss = { fixtureKey = ""; keyDialog = false }
            AlertDialog(onDismissRequest = dismiss,
                title = { Text("OpenRouter credential storage") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Synthetic test keys only (gcai-test-…). Real API keys are rejected. No network request is made.")
                        OutlinedTextField(value = fixtureKey,
                            onValueChange = { if (it.length <= 512) fixtureKey = it },
                            label = { Text("Test API key") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth().testTag("openrouter-key-fixture"))
                    }
                },
                confirmButton = {
                    TextButton(enabled = fixtureKey.isNotBlank(), onClick = {
                        val bytes = fixtureKey.toByteArray(Charsets.UTF_8)
                        try {
                            safely {
                                openRouterVault.saveFixture(scope, bytes)
                                dismiss(); readKeyStatus()
                            }
                        } finally { bytes.fill(0); fixtureKey = "" }
                    }) { Text("Store encrypted test key") }
                },
                dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
        }
        BackHandler(onBack = back)
        LazyColumn(Modifier.fillMaxSize().testTag("connections-screen"),
            contentPadding = pagePadding(8),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                if (connected) PageHeader("Tool servers", "Back", { back() })
                else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = "Back to workspace" }) { Glyph("back") }
                    Text("Models and connections", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                }
                if (!connected || p != null) Text(p?.name ?: "Personal workspace", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!connected) item {
                Text("OpenRouter", style = MaterialTheme.typography.titleMedium)
                Text("Not connected. Real keys and cloud requests are disabled in this offline build.",
                    style = MaterialTheme.typography.bodyMedium)
                Text(when (keyConfigured) {
                    true -> "Encrypted test key stored"
                    false -> "No test key stored"
                    null -> "Credential status not verified"
                }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { keyDialog = true }, enabled = keyConfigured != null) {
                    Text(if (keyConfigured == true) "Replace test API key" else "Set test API key")
                }
                if (keyConfigured == true) TextButton(onClick = {
                    confirm("Remove test API key?", "Remove only this workspace's encrypted test key.") {
                        openRouterVault.remove(scope); readKeyStatus()
                    }
                }) { Text("Remove test API key") }
                HorizontalDivider(Modifier.padding(top = 12.dp))
            }
            item {
                if (!connected) Text("MCP server definitions", style = MaterialTheme.typography.titleMedium)
                Text(if (BuildConfig.CONNECTED_CANDIDATE)
                    "Save the address of an MCP server, then check which tools it offers. Checking never runs a tool, and chat cannot use them yet. Do not put a password or token in the address."
                    else "Save synthetic HTTPS definitions in this workspace. No server is contacted, no tools are discovered, and nothing is authorized. Never include secrets in an endpoint.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!connected) TextButton(onClick = { reload() }) { Text("Reload definitions") }
            }
            val current = snapshot
            if (current != null) {
                items(current.definitions, key = { it.id }) { definition ->
                    Column(Modifier.fillMaxWidth()) {
                        Text(definition.label, style = MaterialTheme.typography.titleMedium)
                        Text(definition.endpoint, style = MaterialTheme.typography.bodySmall)
                        Text(if (connected) definition.purpose.replaceFirstChar { it.uppercase() } else "Not connected · " + definition.purpose, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (BuildConfig.CONNECTED_CANDIDATE) TextButton(enabled = !dirty, onClick = {
                            startActivity(android.content.Intent().setClassName(packageName,
                                "com.goreecloud.ai.preview.McpInventoryActivity")
                                .putExtra("scope", scope).putExtra("revision", current.revision)
                                .putExtra("definition", definition.id))
                        }, modifier = Modifier.testTag("mcp-open-discovery")) { Text("Check tools") }
                        TextButton(onClick = {
                            confirm("Remove MCP definition?", "Only this local definition in " + (p?.name ?: "Personal") + " is removed.") {
                                mcpStore.remove(scope, current.revision, definition.id); reload()
                            }
                        }) { Text(if (connected) "Remove" else "Remove definition") }
                        HorizontalDivider()
                    }
                }
                if (current.definitions.isEmpty()) item { Text(if (connected) "No servers saved yet." else "No saved definitions") }
                if (current.definitions.size < McpDefinitionStore.MAX) {
                    item { Text("Add an MCP server", style = MaterialTheme.typography.titleMedium) }
                    item { Field(if (connected) "Name" else "Connection name", label, 64, modifier = Modifier.testTag("mcp-name")) { label = it } }
                    item { Field(if (connected) "Address, starting with https://" else "HTTPS endpoint", endpoint, 512, modifier = Modifier.testTag("mcp-endpoint")) { endpoint = it } }
                    item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = purpose == "general", onClick = { purpose = "general" }, label = { Text("General") })
                        FilterChip(selected = purpose == "search", onClick = { purpose = "search" }, label = { Text("Search") })
                    } }
                    item { Button(enabled = label.isNotBlank() && endpoint.isNotBlank(), onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        safely {
                            val name = McpDefinitionStore.label(label)
                            val url = McpDefinitionStore.endpoint(endpoint)
                            val selectedPurpose = McpDefinitionStore.purpose(purpose)
                            confirm(if (connected) "Save this server?" else "Save MCP definition?", "Workspace: " + (p?.name ?: "Personal") + "\n" + name + "\n" + url + "\nNo network request is sent.") {
                                mcpStore.add(scope, current.revision, name, url, selectedPurpose)
                                label = ""; endpoint = ""; purpose = "general"; reload()
                            }
                        }
                    }, colors = if (connected) quietButton() else ButtonDefaults.buttonColors(), modifier = Modifier.testTag("mcp-save")) { Text(if (connected) "Save server" else "Save definition") } }
                }
            }
        }
    }
    @Composable private fun HomeScreen() {
        var name by remember { mutableStateOf("") }
        var search by remember { mutableStateOf("") }
        val focus = LocalFocusManager.current
        val query = search.trim()
        val visible = if (query.isEmpty()) projects else projects.filter {
            it.name.contains(query, ignoreCase = true)
        }
        BackHandler { leave(name.isNotEmpty()) { home(false) } }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 16.dp)) {
            item {
                TextButton(onClick = { leave(name.isNotEmpty()) { home(false) } }) { Glyph("back"); Text("Home") }
                Text("Your local projects", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                if (projects.isNotEmpty()) {
                    Field("Filter projects by name", search, 128) { search = it }
                    if (search.isNotEmpty()) {
                        TextButton(onClick = { search = ""; focus.clearFocus() }) { Text("Clear filter") }
                    }
                }
                Field("New project name", name, 128) { name = it }
                Button(enabled = name.isNotBlank(), onClick = { safely { open(store.create(name)) } }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Glyph("plus"); Spacer(Modifier.width(8.dp)); Text("Create project")
                }
            }
            if (projects.isEmpty()) item { Text("No projects yet. Create one to begin.") }
            if (projects.isNotEmpty() && visible.isEmpty()) item { Text("No matching projects.") }
            items(visible, key = { it.id }) { p ->
                ProjectTile(p) { leave(name.isNotEmpty()) { open(p.id) } }
            }
        }
    }
    @Composable private fun ProjectScreen(p: WorkspaceStore.Project) {
        var prompt by projectDraft.prompt
        var editingDraft by projectDraft.editingDraft
        var draftFilter by remember { mutableStateOf("") }
        val focus = LocalFocusManager.current
        val draftQuery = draftFilter.trim()
        val visibleDrafts = if (draftQuery.isEmpty()) drafts else drafts.filter {
            it.text.contains(draftQuery, ignoreCase = true)
        }
        val draftDirty = prompt != (editingDraft?.text ?: "")
        fun resetEditor() { projectDraft.clear() }
        fun loadDraft(draft: WorkspaceStore.Draft, edit: Boolean) {
            val load = { prompt = draft.text; editingDraft = if (edit) draft else null }
            if (draftDirty && prompt != draft.text) {
                confirm("Replace the unsaved draft?",
                    "The current editor text will be replaced. Saved drafts stay unchanged.", load)
            } else load()
        }
        BackHandler { leave(draftDirty) { home() } }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = pagePadding(16)) {
            item {
                if (connected) PageHeader(p.name, "Back to projects", { leave(draftDirty) { home() } }) {
                    IconButton(onClick = { leave(draftDirty) { resetEditor(); settings = true } },
                        modifier = Modifier.semantics { contentDescription = "Project settings" }) { Glyph("settings") }
                }
                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { leave(draftDirty) { home() } }) { Glyph("back"); Text("All projects") }
                    TextButton(onClick = { leave(draftDirty) { resetEditor(); settings = true } }) {
                        Glyph("settings"); Text("Project settings")
                    }
                }
                if (connected) { if (p.description.isNotBlank()) Text(p.description, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlyphTile(p.glyph, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, 52)
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.titleLarge)
                        Text(p.description.ifBlank { "Local workspace" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (p.model.isNotBlank()) Text("Preferred model: " + p.model, style = MaterialTheme.typography.bodySmall)
            }
            if (connected) item { ProjectChats(p) { action -> leave(draftDirty) { action(); finish() } } }
            item {
                if (connected) SectionTitle("Drafts") else Text("Local conversation drafts", style = MaterialTheme.typography.titleMedium)
                val selected = editingDraft
                if (selected != null) {
                    Text("Editing a saved draft")
                    if (!draftDirty) Text("No unsaved changes", style = MaterialTheme.typography.bodySmall)
                }
                Field(if (connected) { if (selected == null) "New draft" else "Edit draft" }
                    else if (selected == null) "New draft (not sent)" else "Edit saved draft (not sent)",
                    prompt, 32768, true) { prompt = it }
                Button(enabled = draftDirty && prompt.isNotBlank(), onClick = {
                    safely {
                        val value = WorkspaceRules.text(prompt, 32768, true)
                        confirm(if (selected == null) "Save local draft?" else "Update saved draft?",
                            "This text remains in the selected project. No request is sent.") {
                            if (selected == null) store.saveDraft(p.id, value)
                            else store.updateDraft(p.id, selected.id, selected.text, value)
                            resetEditor()
                            drafts = store.drafts(p.id)
                        }
                    }
                }, colors = if (connected) quietButton() else ButtonDefaults.buttonColors(), modifier = Modifier.padding(top = 8.dp).testTag("draft-save-action")) {
                    Text(if (connected) "Save draft" else if (selected == null) "Save draft locally" else "Update draft locally") }
                if (prompt.isNotEmpty() || selected != null) {
                    TextButton(onClick = {
                        confirm("Clear the draft editor?", "Saved drafts will stay unchanged.") { resetEditor() }
                    }) { Text("Clear draft editor") }
                }
            }
            if (drafts.isEmpty()) item {
                if (connected) Text("No drafts in this project yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Glyph("book"); Column { Text("No saved drafts.", style = MaterialTheme.typography.titleSmall)
                            Text("Saved text will appear here.", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            else item {
                Column {
                    Field("Filter saved drafts", draftFilter, 128) { draftFilter = it }
                    if (draftFilter.isNotEmpty()) {
                        TextButton(onClick = { draftFilter = ""; focus.clearFocus() }) { Text("Clear draft filter") }
                    }
                    if (visibleDrafts.isEmpty()) Text("No matching saved drafts.")
                }
            }
            items(visibleDrafts, key = { it.id }) { draft ->
                if (connected) {
                    DraftRow(draft.text, editingDraft?.id == draft.id, draftDirty, { loadDraft(draft, true) }) {
                        confirm("Remove this draft?", "It will be deleted from this phone.") {
                            store.removeDraft(p.id, draft.id)
                            drafts = store.drafts(p.id)
                        }
                    }
                    return@items
                }
                Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) { Text(draft.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(14.dp)) }
                TextButton(onClick = { loadDraft(draft, false) }) { Text("Copy to draft editor") }
                TextButton(onClick = { loadDraft(draft, true) }) { Text("Edit saved draft") }
                TextButton(enabled = editingDraft?.id != draft.id, onClick = {
                    confirm("Remove saved draft?", "This removes the local record, not a secure erase guarantee.") {
                        store.removeDraft(p.id, draft.id)
                        drafts = store.drafts(p.id)
                    }
                }) { Text("Remove saved draft") }
                HorizontalDivider()
            }
        }
    }
    @Composable private fun PersonalScreen() {
        var prompt by personalDraft.prompt
        var editing by personalDraft.editing
        var filter by remember { mutableStateOf("") }
        val dirty = prompt != (editing?.text ?: "")
        val visible = personalDrafts.filter { it.text.contains(filter.trim(), ignoreCase = true) }
        fun reset() { personalDraft.clear() }
        fun load(draft: PersonalDraftStore.Draft) {
            val action = { prompt = draft.text; editing = draft }
            if (dirty) confirm("Replace the unsaved draft?", "Saved personal drafts stay unchanged.", action)
            else action()
        }
        BackHandler { leave(dirty) { home(false) } }
        LazyColumn(Modifier.fillMaxSize().testTag("personal-drafts"),
            verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = pagePadding(16)) {
            item {
                if (connected) PageHeader("Drafts", "Back", { leave(dirty) { home(false) } })
                else {
                TextButton(onClick = { leave(dirty) { home(false) } }) { Glyph("back"); Text("Home") }
                Text("Personal drafts", style = MaterialTheme.typography.titleLarge)
                Text("No project · Local only · No AI request is sent", style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                if (editing != null && !connected) Text("Editing a saved personal draft")
                Field(if (connected) { if (editing == null) "New draft" else "Edit draft" } else if (editing == null) "New personal draft" else "Edit personal draft", prompt, 32768, true,
                    modifier = Modifier.testTag("personal-draft-editor")) { prompt = it }
                Button(enabled = dirty && prompt.isNotBlank(), onClick = {
                    safely {
                        val value = WorkspaceRules.text(prompt, 32768, true)
                        val target = editing
                        confirm(if (target == null) "Save personal draft?" else "Update personal draft?",
                            "This remains in the independent personal workspace. Nothing is sent.") {
                            if (target == null) personalStore.save(value)
                            else personalStore.update(target.id, target.revision, value)
                            personalDrafts = personalStore.drafts()
                            reset()
                        }
                    }
                }, colors = if (connected) quietButton() else ButtonDefaults.buttonColors(), modifier = Modifier.testTag("personal-save-draft")) {
                    Text(if (connected) "Save draft" else if (editing == null) "Save personal draft" else "Update personal draft")
                }
                if (prompt.isNotEmpty() || editing != null) TextButton(onClick = {
                    confirm("Clear the editor?", "Saved drafts stay unchanged.") { reset() }
                }) { Text("Clear editor") }
            }
            if (personalDrafts.isEmpty()) item { Text(if (connected) "No drafts yet." else "No saved personal drafts.") }
            else item {
                Field(if (connected) "Search drafts" else "Filter personal drafts", filter, 128,
                    modifier = Modifier.testTag("personal-draft-filter")) { filter = it }
                if (filter.isNotEmpty()) {
                    TextButton(onClick = { filter = "" },
                        modifier = Modifier.testTag("clear-personal-draft-filter")) { Text("Clear draft filter") }
                }
                if (visible.isEmpty()) {
                    Text("No matching personal drafts.", modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    })
                }
            }
            items(visible, key = { it.id }) { draft ->
                if (connected) {
                    DraftRow(draft.text, editing?.id == draft.id, dirty, { load(draft) }) {
                        confirm("Remove this draft?", "It will be deleted from this phone.") {
                            personalStore.remove(draft.id, draft.revision)
                            personalDrafts = personalStore.drafts()
                        }
                    }
                    return@items
                }
                Text(draft.text, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { load(draft) }) { Text("Edit personal draft") }
                TextButton(enabled = !dirty && landingDraft.prompt.value.isEmpty(), onClick = {
                    if (!dirty && landingDraft.prompt.value.isEmpty()) {
                        confirm("Copy to Home editor?", "The saved personal draft stays unchanged. The copy is unsaved and nothing is sent.") {
                            check(landingDraft.prompt.value.isEmpty())
                            home(false)
                            landingDraft.selectedId.value = null
                            landingDraft.prompt.value = draft.text
                        }
                    }
                }) { Text("Copy to Home editor") }
                TextButton(enabled = editing?.id != draft.id, onClick = {
                    confirm("Remove personal draft?", "This removes the local record, not a secure erase guarantee.") {
                        personalStore.remove(draft.id, draft.revision)
                        personalDrafts = personalStore.drafts()
                    }
                }) { Text("Remove personal draft") }
                HorizontalDivider()
            }
        }
    }
    @Composable private fun ConversationSaveStatus(target: PersonalConversationStore.Conversation) {
        var requests by remember(target.id, target.revision) { mutableIntStateOf(0) }
        var checking by remember(target.id, target.revision) { mutableStateOf(false) }
        var status by remember(target.id, target.revision) { mutableStateOf<String?>(null) }
        var confirmedReceipt by remember(target.id, target.revision) { mutableStateOf<String?>(null) }
        var reviewedReceipt by remember(target.id, target.revision) { mutableStateOf<String?>(null) }
        LaunchedEffect(target.id, target.revision, requests) {
            if (requests == 0) return@LaunchedEffect
            val receipt = reviewedReceipt
            reviewedReceipt = null
            confirmedReceipt = null
            status = try {
                val (dismissed, attempts) = withContext(Dispatchers.IO) {
                    val removed = receipt?.let { conversationStore.acknowledgeCommittedRecovery(target.id, it) }
                    removed to conversationStore.recoveryAttempts(target.id)
                }
                confirmedReceipt = attempts.firstOrNull { it.saved != null }?.receipt
                val unknown = attempts.count { it.saved == null }
                val committed = attempts.size - unknown
                val result = when {
                    unknown > 0 -> "Unconfirmed saves: $unknown. Check saved exchanges before trying again." +
                        (if (committed > 0) " Confirmed saves: $committed." else "")
                    committed > 0 -> "Confirmed saves: $committed."
                    else -> "No save recovery records."
                }
                when (dismissed) {
                    true -> "Confirmed notice dismissed. $result"
                    false -> "That notice is no longer available. $result"
                    null -> result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                if (receipt == null) "Couldn’t check saved exchanges."
                else "Couldn’t verify dismissal. Check save status again."
            }
            checking = false
        }
        TextButton(enabled = !checking, onClick = {
            if (!checking) {
                checking = true
                status = null
                requests++
            }
        }) { Text("Check save status") }
        val available = confirmedReceipt
        if (!checking && available != null) {
            TextButton(onClick = {
                if (!checking && confirmedReceipt == available) {
                    reviewedReceipt = available
                    checking = true
                    status = null
                    requests++
                }
            }) { Text("Dismiss one confirmed save notice") }
            Text("Dismisses only the notice. Saved exchanges stay here.",
                style = MaterialTheme.typography.bodySmall)
        }
        if (checking) Text("Checking saved exchanges…",
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        status?.let {
            Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall)
        }
    }

    @Composable private fun ConversationsScreen() {
        val target = conversationSelection
        val turns = conversationHistory
        var title by conversationTitle.text
        var titleFilter by conversationTitle.titleFilter
        val term = titleFilter.trim()
        // Match only the already loaded titles. Do not fetch turns or store the query.
        val visibleConversations = if (term.isEmpty()) conversations else conversations.filter {
            it.title.contains(term, ignoreCase = true)
        }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val dirty = title != (target?.title ?: "")
        fun clearSelection() {
            clearConversationSelection()
            title = ""
        }
        fun refresh() {
            conversations = conversationStore.conversations()
            clearSelection()
        }
        fun goBack() {
            leave(dirty) {
                if (target != null) clearSelection() else home(false)
            }
        }
        BackHandler { goBack() }
        LazyColumn(Modifier.fillMaxSize().testTag("personal-conversations"),
            verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = pagePadding(16)) {
            item {
                if (connected) PageHeader(target?.title ?: "Older local conversations", "Back", { goBack() })
                else {
                TextButton(onClick = { goBack() }) { Glyph("back"); Text(if (target == null) "Home" else "All conversations") }
                Text(if (target == null) "Personal conversations" else target.title,
                    style = MaterialTheme.typography.titleLarge)
                Text("Local only · Synthetic data only", style = MaterialTheme.typography.bodySmall)
                Text("AI replies are not connected. Saved history is read-only in this preview.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (landingDraft.prompt.value.isNotEmpty()) Text(
                    "Your unsaved Home draft is still open.",
                    modifier = Modifier.testTag("home-draft-open-in-library"),
                    style = MaterialTheme.typography.bodySmall)
            }
            if (target == null && (conversations.isNotEmpty() || titleFilter.isNotEmpty())) item {
                OutlinedTextField(value = titleFilter,
                    onValueChange = { if (it.length <= 128) titleFilter = it },
                    label = { Text("Search conversation titles") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); keyboard?.hide() }),
                    modifier = Modifier.fillMaxWidth().testTag("conversation-title-filter"))
                if (titleFilter.isNotEmpty()) TextButton(onClick = {
                    titleFilter = ""
                    focus.clearFocus()
                    keyboard?.hide()
                }, modifier = Modifier.testTag("clear-conversation-title-filter")) {
                    Text("Clear title search")
                }
                if (conversations.isNotEmpty() && visibleConversations.isEmpty()) Text("No conversations match that title.",
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            item {
                Field(if (target == null) "New conversation title" else "Conversation title", title, 128,
                    modifier = Modifier.testTag("conversation-title")) { title = it }
                Button(enabled = title.isNotBlank() && dirty, onClick = {
                    focus.clearFocus(); keyboard?.hide()
                    val value = title
                    confirm(if (target == null) "Create local conversation?" else "Rename conversation?",
                        "Only the title is saved locally. No AI request is sent.") {
                        if (target == null) {
                            val id = conversationStore.create(value)
                            conversations = conversationStore.conversations()
                            openConversationDetail(id)
                        } else {
                            conversationStore.rename(target.id, target.revision, value)
                            conversations = conversationStore.conversations()
                            openConversationDetail(target.id)
                        }
                    }
                }, modifier = Modifier.fillMaxWidth().testTag("save-conversation-title")) {
                    Text(if (target == null) "Create conversation" else "Rename conversation")
                }
                TextButton(onClick = { leave(dirty) { refresh() } }) { Text("Refresh saved conversations") }
            }
            if (target == null) {
                if (conversations.isEmpty()) item { Text("No saved conversations.") }
                items(visibleConversations, key = { it.id }) { item ->
                    OutlinedCard(onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        leave(dirty) { openConversationDetail(item.id) }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleMedium)
                            Text("Open saved conversation", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            } else {
                item { ConversationSaveStatus(target) }
                if (turns.isEmpty()) item { Text("No saved exchanges.") }
                itemsIndexed(turns, key = { _, item -> item.id }) { index, turn ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("You", style = MaterialTheme.typography.labelMedium)
                        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                            Text(turn.prompt, modifier = Modifier.padding(12.dp))
                        }
                        Text("Assistant · Saved reply", style = MaterialTheme.typography.labelMedium)
                        Text(turn.reply, style = MaterialTheme.typography.bodyMedium)
                        // Browsing does not grant permission to replace the current Home draft.
                        TextButton(enabled = !dirty && landingDraft.prompt.value.isEmpty(), onClick = {
                            if (!dirty && landingDraft.prompt.value.isEmpty()) {
                                confirm("Reuse this prompt?", "Only the prompt is copied to an unsaved Home draft. No reply or conversation history is included.") {
                                    check(landingDraft.prompt.value.isEmpty())
                                    home(false)
                                    landingDraft.selectedId.value = null
                                    landingDraft.prompt.value = turn.prompt
                                }
                            }
                        }, modifier = Modifier.testTag("reuse-conversation-prompt-" + index)) {
                            Text("Use prompt in Home draft")
                        }
                        HorizontalDivider()
                    }
                }
                item {
                    TextButton(onClick = {
                        confirm("Remove conversation?", "This removes its local saved exchanges. It is not a secure erase guarantee.") {
                            conversationStore.remove(target.id, target.revision)
                            refresh()
                        }
                    }, modifier = Modifier.testTag("remove-conversation")) { Text("Remove conversation") }
                }
            }
        }
    }
    @Composable private fun AppearancePicker(glyph: String, color: String, theme: String,
                                                  onGlyph: (String) -> Unit, onColor: (String) -> Unit, onTheme: (String) -> Unit) {
        Text("Appearance", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GlyphTile(glyph, accentColor(color).copy(alpha = .20f), MaterialTheme.colorScheme.onSurface, 52)
            Column { Text("Project icon", style = MaterialTheme.typography.titleSmall)
                Text(glyph.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodySmall) }
        }
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val columns = if (LocalDensity.current.fontScale > 1.2f) 2 else 4
        WorkspaceRules.GLYPHS.toList().chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { option ->
                    val isSelected = option == glyph
                    val label = option.replaceFirstChar { it.uppercase() }
                    val shape = RoundedCornerShape(16.dp)
                    val action = { onGlyph(option) }
                    Box(Modifier.weight(1f).heightIn(min = 60.dp).clip(shape)
                        .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                        .then(if (isSelected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                        .selectable(isSelected, role = Role.RadioButton, onClick = action)
                        .clearAndSetSemantics {
                            testTag = "appearance-glyph-$option"
                            contentDescription = "$label icon"
                            role = Role.RadioButton
                            selected = isSelected
                            onClick { action(); true }
                        }, contentAlignment = Alignment.Center) {
                        Column(Modifier.padding(vertical = 8.dp, horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Glyph(option, tint = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(option.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                        }
                    }
                }
            }
        }
        }
        Text("Project color", style = MaterialTheme.typography.titleSmall)
        val palette = listOf("Slate" to "#64748B", "Blue" to "#2563EB", "Teal" to "#0D9488",
            "Green" to "#15803D", "Violet" to "#7C3AED", "Rose" to "#BE185D", "Amber" to "#B45309", "Sky" to "#0369A1")
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val columns = if (LocalDensity.current.fontScale > 1.2f) 2 else 4
        palette.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { (label, hex) ->
                    val isSelected = color.equals(hex, ignoreCase = true)
                    val shape = RoundedCornerShape(14.dp)
                    val action = { onColor(hex) }
                    Box(Modifier.weight(1f).heightIn(min = 58.dp).clip(shape)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .then(if (isSelected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
                        .selectable(isSelected, role = Role.RadioButton, onClick = action)
                        .clearAndSetSemantics {
                            testTag = "appearance-color-${label.lowercase()}"
                            contentDescription = "$label color"
                            role = Role.RadioButton
                            selected = isSelected
                            onClick { action(); true }
                        }, contentAlignment = Alignment.Center) {
                        Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Surface(color = accentColor(hex), shape = RoundedCornerShape(50), modifier = Modifier.size(28.dp)) {}
                            Text(label, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
        }
        Field("Custom color (#RRGGBB)", color, 7, onChange = onColor)
        Text("Theme", style = MaterialTheme.typography.titleSmall)
        GoreeExpressiveSegments(WorkspaceRules.THEMES.map { GoreeSegment(it, it.replaceFirstChar { c -> c.uppercase() }) },
            theme, onTheme, Modifier.fillMaxWidth())
    }
    @Composable private fun SettingsScreen(p: WorkspaceStore.Project) {
        var name by remember { mutableStateOf(p.name) }
        var description by remember { mutableStateOf(p.description) }
        var instructions by remember { mutableStateOf(p.instructions) }
        var model by remember { mutableStateOf(p.model) }
        var glyph by remember { mutableStateOf(p.glyph) }
        var color by remember { mutableStateOf(p.color) }
        var theme by remember { mutableStateOf(p.theme) }
        val dirty = name != p.name || description != p.description || instructions != p.instructions ||
            model != p.model || glyph != p.glyph || color != p.color || theme != p.theme
        val cancel = { leave(dirty) { settings = false } }
        BackHandler(onBack = cancel)
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = cancel, modifier = Modifier.semantics { contentDescription = "Back to project" }) { Glyph("back") }
                Text("Project settings", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Field("Name", name, 128) { name = it }
                if (connected) {
                    Field("Instructions for chats in this project", instructions, 16384, true,
                        modifier = Modifier.testTag("project-instructions")) { instructions = it }
                    Text("Sent to OpenRouter and the model with every message in this project's chats. Keep private details out.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AppearancePicker(glyph, color, theme, { glyph = it }, { color = it }, { theme = it })
                HorizontalDivider()
                if (!connected) Text("Project context", style = MaterialTheme.typography.titleMedium)
                Field("Description", description, 2048, true) { description = it }
                if (!connected) Field("Saved instructions (not sent)", instructions, 16384, true) { instructions = it }
                if (!connected) Field("Model preference (not connected)", model, 128) { model = it }
                TextButton(enabled = !dirty, onClick = { showConnections = true },
                    modifier = Modifier.fillMaxWidth().testTag("open-project-connections")) {
                    Glyph("settings"); Spacer(Modifier.width(8.dp)); Text(if (connected) "Tool servers for this project" else "Project MCP connections")
                }
            }
            HorizontalDivider()
            Button(enabled = dirty, onClick = {
                safely {
                    val n = WorkspaceRules.name(name)
                    val de = WorkspaceRules.text(description, 2048, false)
                    val ins = WorkspaceRules.text(instructions, 16384, false)
                    val m = WorkspaceRules.text(model, 128, false)
                    val gl = WorkspaceRules.glyph(glyph)
                    val co = WorkspaceRules.color(color)
                    val th = WorkspaceRules.theme(theme)
                    confirm("Save this project's settings?", if (connected) "Chats in this project will use these instructions from their next message."
                        else "Name: $n · Glyph: $gl · Color: $co · Theme: $th. Instructions and model preference remain local.") {
                        store.update(p.id, p.revision, n, de, ins, m, gl, co, th)
                        open(p.id)
                    }
                }
            }, colors = if (connected) quietButton() else ButtonDefaults.buttonColors(), modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("project-settings-save")) { Glyph("save"); Spacer(Modifier.width(8.dp)); Text(if (connected) "Save settings" else "Review and save settings") }
        }
    }
}
