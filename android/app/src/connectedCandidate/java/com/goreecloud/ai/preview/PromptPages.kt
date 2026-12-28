package com.goreecloud.ai.preview

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** What is being typed on the prompt page. [old] is null for a new one. */
internal class PromptEdit(val old: PromptStore.Prompt?) {
    var title by mutableStateOf(old?.title ?: "")
    var words by mutableStateOf(old?.words ?: "")
    var shelf by mutableStateOf(old?.shelf ?: PromptStore.SHELVES[0])
    var pinned by mutableStateOf(old?.pinned ?: false)
    fun changed() = title != (old?.title ?: "") || words != (old?.words ?: "") || shelf != (old?.shelf ?: PromptStore.SHELVES[0]) || pinned != (old?.pinned ?: false)
}

@Composable
internal fun ConnectedChatActivity.PromptsPage(rest: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var shelf by remember { mutableStateOf("All") }
    var using by remember { mutableStateOf<PromptUse?>(null) }
    val wanted = query.trim()
    val found = prompts.filter { (shelf == "All" || it.shelf == shelf) && (wanted.isEmpty() || it.title.contains(wanted, true) || it.words.contains(wanted, true)) }
    ListPage("Prompt Library", "prompts-page", { NewButton("New", "prompts-new") { rest(); editPrompt(null) } }) {
        item(key = "find") {
            LineField(query, "Search prompts", Modifier.padding(horizontal = 20.dp).testTag("prompts-search")) { query = it }
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                (listOf("All") + PromptStore.SHELVES).forEach { name -> Shelf(name, name == shelf) { shelf = name } }
            }
            HorizontalDivider(color = palette.line)
            Spacer(Modifier.height(6.dp))
        }
        items(found, key = { it.uid }) { PromptRow(it, edit = true) }
        if (found.isEmpty()) item { Text(if (prompts.isEmpty()) "No prompts yet. Add one you use often." else "No prompt matches.", style = MaterialTheme.typography.bodyLarge,
            color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) }
        if (prompts.isNotEmpty()) item(key = "where") {
            PageTitle("Where to use one", Modifier.padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 4.dp), 20)
            PromptUse.entries.forEach { one -> FactRow(Modifier.clickable(role = Role.Button) { rest(); using = one }.testTag("prompts-use-" + one.name.lowercase()), one.icon, one.title, one.does) { Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18) } }
        }
    }
    using?.let { one -> UsePrompt(one) { using = null } }
}

/** The three places a prompt can go to. */
private enum class PromptUse(val title: String, val does: String, val icon: Int) {
    CHAT("In a new chat", "Goes into the message box", R.drawable.gcai_glyph_chat), PROJECT("In a project", "It is one tap away in every new chat there", R.drawable.gcai_glyph_folders), TASK("As a scheduled task", "Asks by itself at a set time", R.drawable.gcai_glyph_clock)
}

/** First which prompt, then for a project also where. */
@Composable
private fun ConnectedChatActivity.UsePrompt(use: PromptUse, close: () -> Unit) {
    var chosen by remember { mutableStateOf<PromptStore.Prompt?>(null) }
    val rooms = projects.orEmpty()
    AlertDialog(onDismissRequest = close, containerColor = palette.raised, title = { Text(if (chosen == null) "Which prompt?" else "In which project?") }, confirmButton = { TextButton(onClick = close) { Text("Cancel") } }, text = {
        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()).testTag("prompt-choice")) {
            val prompt = chosen
            if (prompt == null) prompts.forEach { one -> ChoiceLine(one.title) { when (use) { PromptUse.CHAT -> { close(); usePrompt(one) }; PromptUse.PROJECT -> chosen = one; PromptUse.TASK -> { close(); editTask(TaskEdit(null, one.title.take(TaskStore.MAX_TITLE), one.words)) } } } }
            else if (rooms.isEmpty()) Text("There is no project yet. Make one in Projects.", style = MaterialTheme.typography.bodyLarge)
            else rooms.forEach { room -> ChoiceLine(room.name) { choosePrompt(room.id, prompt, true); close(); openProject(room.id); openPage(ConnectedChatActivity.Page.PROJECT_PROMPTS) } }
        }
    })
}
@Composable
private fun ChoiceLine(text: String, onClick: () -> Unit) = Box(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).testTag("prompt-choice-line").heightIn(min = 52.dp).padding(vertical = 12.dp), contentAlignment = Alignment.CenterStart) { Text(text, style = rowTitle, color = palette.text) }

@Composable
private fun Shelf(name: String, on: Boolean, onClick: () -> Unit) {
    Column(Modifier.width(IntrinsicSize.Max).clickable(role = Role.Tab, onClick = onClick).semantics { selected = on }.heightIn(min = 48.dp).testTag("prompts-shelf-" + name.lowercase()),
        verticalArrangement = Arrangement.Bottom) {
        Text(name, style = MaterialTheme.typography.titleMedium, color = if (on) palette.text else palette.soft, modifier = Modifier.padding(bottom = 9.dp))
        HorizontalDivider(thickness = 3.dp, color = if (on) palette.action else androidx.compose.ui.graphics.Color.Transparent)
    }
}

/** Tapping starts a new chat with the words filled in. Nothing is sent. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConnectedChatActivity.PromptRow(prompt: PromptStore.Prompt, edit: Boolean, here: Boolean = false) {
    Row(Modifier.fillMaxWidth().combinedClickable(role = Role.Button, onLongClickLabel = "Edit " + prompt.title, onLongClick = { editPrompt(prompt) }) { if (here) fillPrompt(prompt) else usePrompt(prompt) }
        .testTag("prompt-row").padding(start = 24.dp, end = if (edit) 12.dp else 24.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(prompt.title, style = rowTitle.copy(fontWeight = FontWeight.SemiBold), color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(prompt.words.replace('\n', ' '), style = rowDetail, color = palette.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (prompt.pinned) Icon(androidx.compose.ui.res.painterResource(R.drawable.gcai_glyph_pin), contentDescription = "Pinned", tint = palette.action, modifier = Modifier.padding(start = 12.dp).size(18.dp))
        if (edit) GlyphButton(R.drawable.gcai_glyph_edit, "Edit " + prompt.title, "prompt-edit", tint = palette.soft, size = 20) { editPrompt(prompt) }
    }
}

@Composable
internal fun ConnectedChatActivity.PromptPage(edit: PromptEdit, modifier: Modifier) {
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        OutlinedTextField(edit.title, { if (it.length <= 60) edit.title = it.replace("\n", "") }, label = { Text("Name") }, singleLine = true, shape = shape,
            modifier = Modifier.fillMaxWidth().testTag("prompt-title"))
        OutlinedTextField(edit.words, { if (it.length <= PromptStore.MAX_WORDS / 2) edit.words = it }, label = { Text("Prompt") }, minLines = 5, maxLines = 12, shape = shape,
            supportingText = { Text("Put [square brackets] around anything you fill in each time.") }, modifier = Modifier.fillMaxWidth().testTag("prompt-words"))
        Text("Shelf", style = rowTitle, color = palette.text)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            PromptStore.SHELVES.forEach { name -> Shelf(name, name == edit.shelf) { edit.shelf = name } }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Show on Home and in Pinned", style = rowTitle, color = palette.text, modifier = Modifier.weight(1f))
            Switch(checked = edit.pinned, onCheckedChange = { edit.pinned = it }, modifier = Modifier.testTag("prompt-pin").semantics { contentDescription = "Show on Home and in Pinned" })
        }
        failure?.let { Notice(it) }
        Button(enabled = !diskBusy && edit.title.isNotBlank() && edit.words.isNotBlank() && edit.changed(), onClick = { savePrompt() }, colors = quietButton(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("prompt-save")) { Text("Save prompt") }
        if (edit.old != null) TextButton(enabled = !diskBusy, onClick = { deletePrompt(edit.old) }, modifier = Modifier.testTag("prompt-delete")) { Text("Delete prompt", color = palette.danger) }
        Spacer(Modifier.height(12.dp))
    }
}
