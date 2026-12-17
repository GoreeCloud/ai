package com.goreecloud.ai.preview

import android.database.sqlite.SQLiteException
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import com.goreecloud.ui.material3.GoreeCloudExpressiveTheme

/** Offline preview: no implicit context, network access or synthetic replies. */
class MainActivity : ComponentActivity() {
    private lateinit var store: WorkspaceStore
    private var project by mutableStateOf<WorkspaceStore.Project?>(null)
    private var projects by mutableStateOf(emptyList<WorkspaceStore.Project>())
    private var drafts by mutableStateOf(emptyList<WorkspaceStore.Draft>())
    private var settings by mutableStateOf(false)
    private var showProjects by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private data class Review(val title: String, val message: String, val action: () -> Unit)
    private var review by mutableStateOf<Review?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = WorkspaceStore(this)
        safely {
            val id = savedInstanceState?.getLong("project", -1L) ?: -1L
            if (id < 0) home(savedInstanceState?.getBoolean("projectsPage") ?: false) else open(id)
        }
        setContent { Workspace() }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong("project", project?.id ?: -1L)
        outState.putBoolean("projectsPage", showProjects)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() {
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
        projects = loaded
        showProjects = projectList
        project = null
        drafts = emptyList()
        settings = false
    }
    private fun open(id: Long) {
        val loaded = store.read(id)
        val saved = store.drafts(id)
        project = loaded
        drafts = saved
        settings = false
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
        GoreeCloudExpressiveTheme(customAccent = accent, darkTheme = dark, reduceMotion = reduceMotion) {
            Surface(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }, color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 20.dp)) {
                    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("GoreeCloud AI", style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f))
                        Surface(shape = MaterialTheme.shapes.extraLarge,
                            color = MaterialTheme.colorScheme.secondaryContainer) {
                            Text("Offline preview", modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Text("Synthetic data only. No AI requests are sent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp))
                    HorizontalDivider()
                    if (p == null) {
                        if (showProjects) HomeScreen() else LandingScreen()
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
    @Composable private fun Field(label: String, value: String, limit: Int,
                                  multiline: Boolean = false, modifier: Modifier = Modifier,
                                  onChange: (String) -> Unit) {
        OutlinedTextField(value = value, onValueChange = { if (it.length <= limit) onChange(it) },
            label = { Text(label) }, singleLine = !multiline, minLines = if (multiline) 3 else 1,
            maxLines = if (multiline) 6 else 1, modifier = modifier.fillMaxWidth())
    }
    @Composable private fun LandingScreen() {
        var prompt by remember { mutableStateOf("") }
        var selectedId by remember { mutableStateOf<Long?>(null) }
        var expanded by remember { mutableStateOf(false) }
        val chosen = projects.firstOrNull { it.id == selectedId }
        val focus = LocalFocusManager.current
        val dirty = prompt.isNotEmpty()
        BackHandler(enabled = dirty) { leave(true) { finish() } }
        LazyColumn(Modifier.fillMaxSize().testTag("conversation-home"),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(vertical = 20.dp)) {
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Home", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = { leave(dirty) { home(true) } },
                        modifier = Modifier.testTag("open-projects")) { Text("Projects") }
                }
                Spacer(Modifier.height(16.dp))
                Text("What would you like to work on?", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(8.dp))
                Text("Prepare a private conversation draft. AI responses are not connected yet.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item {
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("New conversation draft", style = MaterialTheme.typography.titleMedium)
                        if (projects.isEmpty()) {
                            Text("Create a project first to choose where your draft is stored.")
                            Button(onClick = { home(true) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Create your first project")
                            }
                        } else {
                            Box {
                                OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()
                                    .testTag("home-draft-project")) {
                                    Text(chosen?.let { "Project: " + it.name } ?: "Choose a project")
                                }
                                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                    projects.forEach { item ->
                                        DropdownMenuItem(text = { Text(item.name) }, onClick = {
                                            if (dirty && selectedId != item.id && selectedId != null) {
                                                expanded = false
                                                confirm("Change draft destination?",
                                                    "Your text will be kept. Saving it will use the newly selected project.") {
                                                    selectedId = item.id
                                                }
                                            } else { selectedId = item.id; expanded = false }
                                        })
                                    }
                                }
                            }
                            if (chosen != null) {
                                TextButton(onClick = { selectedId = null; focus.clearFocus() },
                                    modifier = Modifier.testTag("home-clear-project")) { Text("Clear project selection") }
                            }
                            Field("Write a draft (not sent)", prompt, 32768, true, Modifier.testTag("home-draft-editor")) { prompt = it }
                            Button(enabled = chosen != null && prompt.isNotBlank(), onClick = {
                                safely {
                                    val target = chosen ?: return@safely
                                    val value = WorkspaceRules.text(prompt, 32768, true)
                                    confirm("Save local draft?", "This draft stays in " + target.name + ". No request is sent.") {
                                        store.saveDraft(target.id, value)
                                        prompt = ""
                                        open(target.id)
                                    }
                                }
                            }, modifier = Modifier.fillMaxWidth().testTag("home-save-draft")) {
                                Text("Save draft locally")
                            }
                        }
                    }
                }
            }
            item {
                Text("Your workspace", style = MaterialTheme.typography.titleLarge)
                Text("Manage independent projects, instructions, appearance and saved drafts.",
                    style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = { leave(dirty) { home(true) } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Browse projects (" + projects.size + ")")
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
                TextButton(onClick = { leave(name.isNotEmpty()) { home(false) } }) { Text("Home") }
                Text("Your local projects", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                if (projects.isNotEmpty()) {
                    Field("Filter projects by name", search, 128) { search = it }
                    if (search.isNotEmpty()) {
                        TextButton(onClick = { search = ""; focus.clearFocus() }) { Text("Clear filter") }
                    }
                }
                Field("New project name", name, 128) { name = it }
                Button(onClick = { safely { open(store.create(name)) } }, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Create project")
                }
            }
            if (projects.isEmpty()) item { Text("No projects yet. Create one to begin.") }
            if (projects.isNotEmpty() && visible.isEmpty()) item { Text("No matching projects.") }
            items(visible, key = { it.id }) { p ->
                OutlinedButton(onClick = { leave(name.isNotEmpty()) { open(p.id) } }, modifier = Modifier.fillMaxWidth()) {
                    Text(p.name + " · " + p.glyph)
                }
            }
        }
    }
    @Composable private fun ProjectScreen(p: WorkspaceStore.Project) {
        var prompt by remember { mutableStateOf("") }
        var editingDraft by remember { mutableStateOf<WorkspaceStore.Draft?>(null) }
        var draftFilter by remember { mutableStateOf("") }
        val focus = LocalFocusManager.current
        val draftQuery = draftFilter.trim()
        val visibleDrafts = if (draftQuery.isEmpty()) drafts else drafts.filter {
            it.text.contains(draftQuery, ignoreCase = true)
        }
        val draftDirty = prompt != (editingDraft?.text ?: "")
        fun resetEditor() { prompt = ""; editingDraft = null }
        fun loadDraft(draft: WorkspaceStore.Draft, edit: Boolean) {
            val load = { prompt = draft.text; editingDraft = if (edit) draft else null }
            if (draftDirty && prompt != draft.text) {
                confirm("Replace the unsaved draft?",
                    "The current editor text will be replaced. Saved drafts stay unchanged.", load)
            } else load()
        }
        BackHandler { leave(draftDirty) { home() } }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 16.dp)) {
            item {
                TextButton(onClick = { leave(draftDirty) { home() } }) { Text("All projects") }
                Text(p.name, style = MaterialTheme.typography.headlineSmall)
                Text(p.glyph + " · " + p.theme, style = MaterialTheme.typography.labelLarge)
                Text(p.description.ifEmpty { "No description" })
                Text("Model preference: " + p.model.ifEmpty { "Not set" })
                OutlinedButton(onClick = { leave(draftDirty) { settings = true } }) { Text("Project settings") }
            }
            item {
                HorizontalDivider()
                Text("Local conversation drafts", style = MaterialTheme.typography.titleLarge)
                val selected = editingDraft
                if (selected != null) {
                    Text("Editing a saved draft")
                    if (!draftDirty) Text("No unsaved changes", style = MaterialTheme.typography.bodySmall)
                }
                Field(if (selected == null) "New draft (not sent)" else "Edit saved draft (not sent)",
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
                }, modifier = Modifier.padding(top = 8.dp).testTag("draft-save-action")) { Text(if (selected == null) "Save draft locally" else "Update draft locally") }
                if (prompt.isNotEmpty() || selected != null) {
                    TextButton(onClick = {
                        confirm("Clear the draft editor?", "Saved drafts will stay unchanged.") { resetEditor() }
                    }) { Text("Clear draft editor") }
                }
            }
            if (drafts.isEmpty()) item { Text("No saved drafts.") }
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
                Text(draft.text, style = MaterialTheme.typography.bodyLarge)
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
    @Composable private fun Choice(label: String, values: Array<String>, value: String, onChange: (String) -> Unit) {
        var expanded by remember { mutableStateOf(false) }
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) { Text("$label: $value") }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                values.forEach { option ->
                    DropdownMenuItem(text = { Text(option) }, onClick = { expanded = false; onChange(option) })
                }
            }
        }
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
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = cancel) { Text("Back to project") }
            Text("Project settings", style = MaterialTheme.typography.titleLarge)
            Field("Name", name, 128) { name = it }
            Field("Description", description, 2048, true) { description = it }
            Field("Saved instructions (not sent)", instructions, 16384, true) { instructions = it }
            Field("Model preference (not connected)", model, 128) { model = it }
            Choice("Glyph", WorkspaceRules.GLYPHS, glyph) { glyph = it }
            Field("Accent color (#RRGGBB)", color, 7) { color = it }
            Choice("Theme", WorkspaceRules.THEMES, theme) { theme = it }
            Button(enabled = dirty, onClick = {
                safely {
                    val n = WorkspaceRules.name(name)
                    val de = WorkspaceRules.text(description, 2048, false)
                    val ins = WorkspaceRules.text(instructions, 16384, false)
                    val m = WorkspaceRules.text(model, 128, false)
                    val gl = WorkspaceRules.glyph(glyph)
                    val co = WorkspaceRules.color(color)
                    val th = WorkspaceRules.theme(theme)
                    confirm("Save this project's settings?", "Name: $n · Glyph: $gl · Color: $co · Theme: $th. Instructions and model preference remain local.") {
                        store.update(p.id, p.revision, n, de, ins, m, gl, co, th)
                        open(p.id)
                    }
                }
            }) { Text("Review and save settings") }
        }
    }
}
