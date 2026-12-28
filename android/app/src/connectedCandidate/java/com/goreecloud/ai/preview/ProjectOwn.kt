package com.goreecloud.ai.preview

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.IOException

/** What the projects of one account remember and decided, for its screen. Everything is written in the background and shown once it is kept. */
@Stable
internal class MemoryDesk(private val context: android.content.Context, private val onDisk: (() -> Unit) -> Unit) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    var facts by mutableStateOf<List<ProjectMemory.Fact>>(emptyList())
        private set
    private var rules by mutableStateOf<Map<Long, ProjectMemory.Rules>>(emptyMap())
    /** False until it was read. Nothing is learned or told before that. */
    var ready by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
    /** What the newest reply taught, by its message, so it can be taken back at once. */
    var fresh by mutableStateOf<Pair<Long, List<ProjectMemory.Fact>>?>(null)
        private set

    private fun work(what: String, change: (MemoryStore) -> Unit, done: () -> Unit = {}) = onDisk {
        val now = try { MemoryStore(context).use { change(it); it.facts() to it.rules() } } catch (_: IOException) { null } catch (_: RuntimeException) { null }
        main.post { if (now == null) problem = what else { facts = now.first; rules = now.second; ready = true; problem = null; done() } }
    }
    fun load() = work("What is remembered cannot be read right now.", { })
    fun rules(project: Long): ProjectMemory.Rules = rules[project] ?: ProjectMemory.Rules.FIRST
    fun minutes(project: Long) = if (ready) rules(project).minutes else 0
    fun change(project: Long, to: ProjectMemory.Rules) = work("That could not be changed.", { it.rules(project, to) })
    fun mine(project: Long): List<ProjectMemory.Fact> = ProjectMemory.of(facts, project, rules(project).remember(true))
    /** What a chat of this project is told, or nothing. */
    fun told(project: Long): String = if (!ready) "" else ProjectMemory.told(ProjectMemory.of(facts, project, rules(project)))
    fun learns(project: Long) = ready && project != 0L && rules(project).remember

    fun learn(message: Long, project: Long, reply: String, usedTools: Boolean) {
        if (!learns(project)) return
        val into = if (rules(project).here) project else ProjectMemory.SHARED
        val now = System.currentTimeMillis()
        val new = ProjectMemory.learned(reply, usedTools, facts).map { ProjectMemory.Fact(ChatLibrary.newId(), into, it, now) }
        if (new.isNotEmpty()) work("Something new could not be remembered.", { it.add(new) }) { fresh = message to new }
    }
    fun undo() { val gone = fresh?.second ?: return; work("That could not be taken back.", { all -> gone.forEach { all.remove(it.id) } }) { fresh = null } }
    fun remove(fact: ProjectMemory.Fact) = work("That could not be deleted.", { it.remove(fact.id) })
    fun write(fact: ProjectMemory.Fact) = work("That could not be saved.", { it.add(listOf(fact)) })
    fun clear(facts: List<ProjectMemory.Fact>) = work("That could not be deleted.", { all -> facts.forEach { all.remove(it.id) } })
}

/** The name of the project small, and the name of the page below it. */
@Composable
internal fun OwnFrame(project: WorkspaceStore.Project, title: String, tag: String, back: () -> Unit, body: @Composable ColumnScope.() -> Unit) = AccountFrame(null, back, tag, top = {
    val p = palette
    Text(project.name, fontSize = 15.sp, lineHeight = 20.sp, color = p.onFieldSoft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
    Text(title, style = titleLine(30), color = p.onField, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 2.dp).semantics { heading() })
}, body = body)

@Composable
private fun Head(text: String) = Text(text, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, color = palette.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 4.dp).semantics { heading() })

@Composable
private fun ConnectedChatActivity.OwnTrouble() { memory.problem?.let { ToolWords(it, problem = true) } }

@Composable
internal fun ConnectedChatActivity.ProjectMemoryPage(project: WorkspaceStore.Project, back: () -> Unit) {
    val p = palette
    val rules = memory.rules(project.id); val mine = memory.mine(project.id)
    fun set(to: ProjectMemory.Rules) = memory.change(project.id, to)
    OwnFrame(project, "Memory and cache", "project-memory", back) {
        OwnTrouble()
        Head("Memory")
        FactRow(Modifier, R.drawable.gcai_glyph_brain, "Remember things from here", if (rules.remember) "Only you can see them" else "Nothing is learned or used here") {
            Switch(rules.remember, { set(rules.remember(it)) }, enabled = memory.ready, modifier = Modifier.testTag("memory-on").semantics { contentDescription = "Remember things from here" }) }
        FactRow(Modifier, R.drawable.gcai_glyph_lock, "Keep them in this project", if (rules.here) "Other chats do not learn them" else "Other chats can know them too") {
            Switch(rules.here, { set(rules.here(it)) }, enabled = memory.ready && rules.remember, modifier = Modifier.testTag("memory-here").semantics { contentDescription = "Keep them in this project" }) }
        FactRow(Modifier.clickable(role = Role.Button) { openPage(ConnectedChatActivity.Page.PROJECT_FACTS) }.testTag("memory-facts"), R.drawable.gcai_glyph_list, "What it remembers", things(mine.size)) { Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18) }

        Head("How far back it reads")
        val usual = reachOfApp(); val now = rules.reach.ifEmpty { usual.name }
        Row(Modifier.padding(horizontal = 24.dp, vertical = 8.dp).fillMaxWidth().clip(CircleShape).background(p.raised).padding(4.dp).selectableGroup()) {
            listOf("SHORT" to "Short", "NORMAL" to "Normal", "LONG" to "Long").forEach { (name, label) ->
                val on = now == name
                Box(Modifier.weight(1f).clip(CircleShape).background(if (on) p.action else Color.Transparent).clickable(role = Role.RadioButton) { set(rules.reach(name)) }.semantics { selected = on }
                    .testTag("reach-" + label.lowercase()).heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) p.onAction else p.text, textAlign = TextAlign.Center) }
            }
        }
        Text("Up to %,d tokens. ".format(java.util.Locale.US, ChatRoom.Reach.named(now).usual / 4 / 1000 * 1000) + if (now == "SHORT") "Costs the least." else "Longer costs more.",
            fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp).testTag("reach-said"))

        Head("Cache")
        FactRow(Modifier, R.drawable.gcai_glyph_retry, "Reuse what was just read", if (rules.reuse) "Faster and cheaper in long chats" else "Every message is read as if it were new") {
            Switch(rules.reuse, { set(rules.reuse(it)) }, enabled = memory.ready, modifier = Modifier.testTag("cache-reuse").semantics { contentDescription = "Reuse what was just read" }) }
        var choosing by remember { mutableStateOf(false) }
        Box { FactRow(Modifier.clickable(enabled = memory.ready, role = Role.Button) { choosing = true }.testTag("cache-minutes"), R.drawable.gcai_glyph_clock, "Keep tool answers", "") { Text(kept(rules.minutes), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.action) }
            DropdownMenu(choosing, { choosing = false }, containerColor = p.raised) { ProjectMemory.Rules.MINUTES.forEach { one -> MenuLine(kept(one), if (one == rules.minutes) R.drawable.gcai_glyph_check else R.drawable.gcai_glyph_clock) { choosing = false; set(rules.minutes(one)) } } } }
        var size by remember(shelf.used) { mutableIntStateOf(shelf.cache.size(project.id)) }
        FactRow(Modifier.clickable(enabled = size > 0, role = Role.Button) { shelf.cache.clear(project.id); size = 0 }.testTag("cache-empty"), R.drawable.gcai_glyph_trash, "Empty the cache", if (size == 0) "Nothing is in it" else MadeFile.size(size))
        ToolWords("Tool answers are kept only for tools that look things up, only in memory, and only for this project.")
    }
}
private fun things(count: Int) = if (count == 0) "Nothing yet" else if (count == 1) "1 thing" else "$count things"
private fun kept(minutes: Int) = when (minutes) { 0 -> "Never"; 60 -> "1 hour"; else -> "$minutes minutes" }
internal fun ConnectedChatActivity.memorySaid(project: Long): String { val rules = memory.rules(project); val count = memory.mine(project).size
    return if (!rules.remember) "Remembers nothing" else if (count == 0) "Remembers nothing yet" else "Remembers " + things(count) + if (rules.here) ", only here" else "" }

@Composable
internal fun ConnectedChatActivity.ProjectFactsPage(project: WorkspaceStore.Project, back: () -> Unit) {
    val p = palette
    val mine = memory.mine(project.id).asReversed()
    var edit by remember { mutableStateOf<ProjectMemory.Fact?>(null) }; var words by remember { mutableStateOf("") }; var all by remember { mutableStateOf(false) }
    OwnFrame(project, "What it remembers", "project-facts", back) {
        OwnTrouble()
        if (mine.isEmpty()) ToolWords("Nothing yet. When you say something lasting in a chat here, such as a preference or a decision, it is remembered and shown here.")
        mine.forEach { one ->
            FactRow(Modifier.clickable(role = Role.Button, onClickLabel = "Change or delete") { edit = one; words = one.words }.testTag("fact"), R.drawable.gcai_glyph_brain, one.words, whenSaid(one.at) + if (one.project == ProjectMemory.SHARED) ", known in other chats too" else "")
        }
        if (mine.isNotEmpty()) Quiet("Forget everything", "facts-clear", p.danger) { all = true }
        ToolWords("These lines go to the AI that answers in this project. They are encrypted on this phone, and are not yet part of a backup or your server.")
    }
    edit?.let { one -> AlertDialog(onDismissRequest = { edit = null }, containerColor = p.raised, title = { Text("What it remembers") },
        text = { androidx.compose.material3.OutlinedTextField(words, { if (it.length <= ProjectMemory.MAX_WORDS) words = it.replace('\n', ' ') }, modifier = Modifier.fillMaxWidth().testTag("fact-words"), shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) },
        confirmButton = { TextButton(enabled = words.isNotBlank(), onClick = { memory.write(ProjectMemory.Fact(one.id, one.project, words, one.at)); edit = null }, modifier = Modifier.testTag("fact-save")) { Text("Save") } },
        dismissButton = { TextButton(onClick = { memory.remove(one); edit = null }, modifier = Modifier.testTag("fact-delete")) { Text("Delete", color = p.danger) } }) }
    if (all) AlertDialog(onDismissRequest = { all = false }, containerColor = p.raised, title = { Text("Forget everything here?") }, text = { Text("${things(mine.size)} will be deleted. Your chats stay.") },
        confirmButton = { TextButton(onClick = { memory.clear(mine); all = false }, modifier = Modifier.testTag("facts-clear-yes")) { Text("Forget", color = p.danger) } }, dismissButton = { TextButton(onClick = { all = false }) { Text("Keep") } })
}

/** Prompts that are one tap away in every chat of the project. */
@Composable
internal fun ConnectedChatActivity.ProjectPromptsPage(project: WorkspaceStore.Project, back: () -> Unit) {
    val chosen = promptsOf(project.id)
    OwnFrame(project, "Prompts", "project-prompts", back) {
        ToolWords("The ones you turn on are one tap away in every new chat of this project.")
        prompts.forEach { one ->
            FactRow(Modifier.testTag("project-prompt"), R.drawable.gcai_glyph_prompts, one.title, one.words.replace('\n', ' ').let { if (it.length > 80) it.take(79).trim() + "\u2026" else it }) {
                Switch(one in chosen, { on -> choosePrompt(project.id, one, on) }, modifier = Modifier.testTag("project-prompt-on").semantics { contentDescription = "Use " + one.title + " in " + project.name }) }
        }
        Quiet("New prompt", "project-prompt-new", palette.action) { editPrompt(null) }
    }
}
internal fun promptsSaid(count: Int) = if (count == 0) "None chosen" else if (count == 1) "1 prompt, one tap away" else "$count prompts, one tap away"
