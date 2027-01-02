package com.goreecloud.ai.preview

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun SectionHead(text: String) = Text(text, style = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold), color = palette.text,
    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp).semantics { heading() })

/** What an account may do without asking, in a few words. */
internal fun riskSaid(one: ToolShelf.Shelved): String {
    val level = one.level
    return when {
        level != null -> level.label + if (one.differ == 0) "" else ", with exceptions"
        one.differ == 0 -> "Asks every time"
        else -> "Asks, except for " + if (one.differ == 1) "1 tool" else "${one.differ} tools"
    }
}

/** One choice for every tool of an account, and the way to each single tool. */
@Composable
internal fun ConnectedChatActivity.RiskChoice(one: ToolShelf.Shelved) {
    var warning by remember(one.place.id) { mutableStateOf(false) }
    SectionHead("What may it do without asking?")
    if (one.server.tools.isEmpty()) { ToolWords("You can choose once it has said what it offers."); return }
    ToolWords("One choice for every tool of this " + if (one.service == null) "server." else "account.")
    Column(Modifier.selectableGroup()) {
        Pick("Ask every time", "It asks before each tool. It starts like this", one.level == null, "risk-ask") { shelf.level(one, null) }
        ToolRisk.entries.forEach { risk -> Pick(risk.label, risk.about, one.level == risk, "risk-" + risk.name.lowercase()) { if (risk == ToolRisk.CRITICAL && one.level != risk) warning = true else shelf.level(one, risk) } }
    }
    HorizontalDivider(Modifier.padding(top = 8.dp), color = palette.line)
    FactRow(Modifier.clickable(role = Role.Button) { openTools(one.place.id) }.testTag("each-tool"), R.drawable.gcai_glyph_search, "Each tool",
        if (one.differ == 0) "See and change single tools" else if (one.differ == 1) "1 is set otherwise" else "${one.differ} are set otherwise") { Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18) }
    if (warning) CriticalSheet(one, { warning = false }) { warning = false; shelf.level(one, ToolRisk.CRITICAL) }
}

/** The highest choice takes one more step, because afterwards nothing stands between a mistake and what it breaks. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun CriticalSheet(one: ToolShelf.Shelved, close: () -> Unit, yes: () -> Unit) {
    val p = palette
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.canvas, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp),
        modifier = Modifier.semantics { testTagsAsResourceId = true }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 26.dp).testTag("risk-warning")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Glyph(R.drawable.gcai_glyph_warning, p.danger, size = 28)
                Text("Nothing asks you first", style = titleLine(25), color = p.text, modifier = Modifier.padding(start = 14.dp).semantics { heading() })
            }
            val style = TextStyle(fontSize = 17.sp, lineHeight = 25.sp)
            Text("With critical risk, ${one.place.label} can delete things, change what others see, and run everything else it offers, without asking you. A web page or a file that the AI reads could try to make it do that.", style = style, color = p.text, modifier = Modifier.padding(top = 14.dp))
            Text("Every use still shows in the chat. Tools set to Never stay off. You can go back at any time.", style = style, color = p.soft, modifier = Modifier.padding(top = 12.dp))
            Button(yes, Modifier.fillMaxWidth().padding(top = 22.dp).heightIn(min = 56.dp).testTag("risk-yes"), colors = ButtonDefaults.buttonColors(containerColor = p.danger, contentColor = p.canvas)) { Text("Allow everything", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold) }
            Quiet("Keep asking", "risk-no", onClick = close)
        }
    }
}

/** Every tool, by how much harm it could do. */
@Composable
internal fun ConnectedChatActivity.EachToolPage(one: ToolShelf.Shelved, back: () -> Unit) {
    val p = palette
    val server = one.server
    var choosing by remember { mutableStateOf<McpTool.Saved?>(null) }
    var starting by remember { mutableStateOf(false) }
    AccountFrame(null, back, "tools-page", top = {
        Text(if (one.service == null) one.place.label else if (one.account == one.service.label) one.account else one.service.label + ", " + one.account, fontSize = 15.sp, lineHeight = 20.sp, color = p.onFieldSoft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
        Text("Each tool", style = titleLine(30), color = p.onField, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 2.dp).semantics { heading() })
    }) {
        ToolRisk.entries.forEach { risk ->
            val tools = server.tools.filter { one.risks.getValue(it.tool.name) == risk }
            if (tools.isNotEmpty()) SectionHead(risk.label)
            tools.forEachIndexed { i, saved ->
                PermissionRow(saved.tool.title, if (saved.changed) "Changed by the service since you decided" else saved.tool.description, saved.permission, "tool-row") { choosing = saved }
                if (i < tools.lastIndex) HorizontalDivider(color = p.line)
            }
        }
        if (server.left > 0) ToolWords(if (server.left == 1) "One tool was left out because this app cannot use its description safely." else "${server.left} tools were left out because this app cannot use their descriptions safely.")
        ToolWords("A tool that says too little about itself counts as high risk. If a service changes a tool, it asks again. A new choice for all tools replaces your single changes, except Never.")
        SectionHead("Tools it adds later")
        PermissionRow("New tools start as", "Whatever you chose for all tools", server.start, "tool-start") { starting = true }
        shelf.problem?.let { ToolWords(it, problem = true) }
    }
    choosing?.let { saved -> PermissionSheet(saved.tool.title, saved.tool.description.ifEmpty { one.place.label }, saved.permission, McpTool.Permission.entries, { choosing = null }) { choosing = null; shelf.allow(one.place.id, saved.tool, it) } }
    if (starting) PermissionSheet("New tools", "When " + one.place.label + " adds a tool, it starts like this.", server.start, listOf(McpTool.Permission.ASK, McpTool.Permission.NEVER), { starting = false }) { starting = false; shelf.start(one.place.id, it) }
}

/** A switch for chats without a project, and one for each project. */
@Composable
internal fun ConnectedChatActivity.PlaceSwitches(name: String, isOn: (Long) -> Boolean, turn: (Long, Boolean) -> Unit) {
    val p = palette
    SectionHead("Where may it be used?")
    @Composable fun line(title: String, tag: String, place: Long, picture: @Composable () -> Unit) {
        val now = isOn(place)
        Row(Modifier.fillMaxWidth().toggleable(now, role = Role.Switch) { turn(place, it) }.testTag(tag).semantics { contentDescription = "Use $name in $title" }.heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { picture() }
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
            Switch(now, null)
        }
        HorizontalDivider(color = p.line)
    }
    line("Chats without a project", "where-chats", ToolPlaces.CHATS) { Glyph(R.drawable.gcai_glyph_chat, p.action, size = 26) }
    projects.orEmpty().forEach { project -> key(project.id) { line(project.name, "where-project", project.id) { Emblem(project.glyph, project.color, 40.dp) } } }
    ToolWords("New projects start with everything off.")
}

/** One account or server: where it is on, what it may do, and how it is connected. */
@Composable
internal fun ConnectedChatActivity.ServerPage(one: ToolShelf.Shelved, back: () -> Unit) {
    val p = palette
    val server = one.server
    val service = one.service
    val busy = one.place.id in shelf.checking
    var removing by remember { mutableStateOf(false) }
    var keying by remember { mutableStateOf(false) }
    LaunchedEffect(one.place.id) { shelf.freshen(10 * 60_000L) }
    AccountFrame(null, back, "server-page", top = {
        if (service != null && one.account != service.label) Text(service.label, fontSize = 15.sp, lineHeight = 20.sp, color = p.onFieldSoft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
        Text(one.account, style = titleLine(30), color = p.onField, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 2.dp).semantics { heading() })
    }) {
        if (busy) ToolWords("Checking what it offers", tag = "server-checking", top = 16.dp) else server.problem?.let { ToolWords(it + if (server.tools.isEmpty()) "" else " What you see is from the last time it answered.", problem = true, tag = "server-problem", top = 16.dp) }
        if (server.checkedAt > 0 && server.tools.isEmpty() && server.problem == null && !busy) ToolWords("It answered, but offers no tools.", top = 16.dp)
        PlaceSwitches(one.place.label, { shelf.on(one, it) }) { place, on -> shelf.use(one.place.id, place, on) }
        // A service with several accounts has one page for this choice, with all its accounts on it.
        if (service == null || service == ToolService.MESH) RiskChoice(one) else {
            SectionHead("What may it do without asking?")
            FactRow(Modifier.clickable(role = Role.Button) { pickedAccount = one.place.id; openService(service) }.testTag("account-risk"), R.drawable.gcai_glyph_shield, riskSaid(one), one.level?.about ?: "It asks before each tool") { Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18) }
        }
        SectionHead(if (service == null) "This server" else "This account")
        @Composable fun act(text: String, tag: String, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) = Text(text, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = if (danger) p.danger else if (enabled) p.text else p.soft,
            modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag).heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 16.dp))
        act("Check for changes", "server-check", enabled = !busy) { shelf.check(one.place.id) }
        if (one.signedIn) act("Sign in again", "server-sign-in", enabled = !busy) { signInAgain(one) } else act(if (one.hasKey) "Change access key" else "Add an access key", "server-key", enabled = !busy) { keying = true }
        act(if (service == null) "Remove this server" else "Remove this account", "server-remove", danger = true) { removing = true }
        Text(one.place.endpoint, style = rowDetail, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        shelf.problem?.let { ToolWords(it, problem = true) }
    }
    if (removing) AlertDialog(onDismissRequest = { removing = false }, title = { Text("Remove " + one.place.label + "?") },
        text = { Text((if (one.signedIn) "It is signed out, and" else "Its access key and") + " your choices for its tools are deleted from this phone. Chats keep the record of what was used.") },
        confirmButton = { TextButton(onClick = { removing = false; shelf.remove(one) { if (page == ConnectedChatActivity.Page.SERVER) { if (service != null && accountsOf(service).any { it.place.id != one.place.id }) openService(service) else openPage(ConnectedChatActivity.Page.PLUGINS) } } }, modifier = Modifier.testTag("server-remove-yes")) { Text("Remove", color = p.danger) } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Keep") } })
    if (keying) KeyDialog(one) { keying = false }
}

/** Everything that is connected, for this one project. Each is off until the person turns it on here. */
@Composable
internal fun ConnectedChatActivity.ProjectToolsPage(project: WorkspaceStore.Project, back: () -> Unit) {
    val p = palette
    val all = shelf.servers.orEmpty().filter { it.project == McpDefinitionStore.PERSONAL || it.project == project.id }
    OwnFrame(project, "Tools", "project-tools", back) {
        ToolWords(if (all.isEmpty()) "Nothing is connected yet. Connect a service once, and it shows up in every project." else "Everything from Plugins is here. Each account is off until you turn it on for this project.", top = 16.dp)
        listOf("GoreeCloud" to all.filter { it.service?.own == true }, "Other services" to all.filter { it.service?.own != true }).forEach { (title, group) ->
            if (group.isNotEmpty()) SectionHead(title)
            group.forEach { one -> key(one.place.id) {
                val name = one.service?.label ?: one.place.label
                val trouble = if (one.place.id in shelf.checking) null else one.server.problem
                val detail = listOfNotNull(one.account.takeIf { it != name }, when (trouble) { null -> riskSaid(one); ToolShelf.AGAIN, ToolShelf.MOVED -> "Needs a new sign-in"; else -> trouble.trimEnd('.') }).joinToString(". ")
                val on = shelf.on(one, project.id)
                FactRow(Modifier.toggleable(on, role = Role.Switch) { shelf.use(one.place.id, project.id, it) }.testTag("project-tool").semantics { contentDescription = "Use " + one.place.label + " in " + project.name }, one.service?.icon ?: R.drawable.gcai_glyph_server, name, detail) { Switch(on, null) }
            } }
        }
        FactRow(Modifier.padding(top = if (all.isEmpty()) 8.dp else 0.dp).clickable(role = Role.Button) { openPage(ConnectedChatActivity.Page.PLUGINS) }.testTag("project-tools-more"), R.drawable.gcai_glyph_plus, "Connect something new", "Opens Plugins") { Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18) }
        ToolWords("What is off here is never told to the model.")
        shelf.problem?.let { ToolWords(it, problem = true) }
    }
}
