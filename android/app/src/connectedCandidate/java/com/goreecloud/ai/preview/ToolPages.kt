package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal val McpTool.Permission.label get() = when (this) {
    McpTool.Permission.ASK -> "Ask every time"
    McpTool.Permission.ALWAYS -> "Always allow"
    McpTool.Permission.NEVER -> "Never allow"
}

/** How a server's tools are set, in words. */
private fun tally(server: McpToolStore.Server): String {
    if (server.tools.isEmpty()) return if (server.checkedAt == 0L) "Not checked yet" else "It offers no tools"
    val counts = server.tools.groupingBy { it.permission }.eachCount()
    return listOfNotNull(counts[McpTool.Permission.ALWAYS]?.let { "$it always" }, counts[McpTool.Permission.ASK]?.let { "$it ask" }, counts[McpTool.Permission.NEVER]?.let { "$it never" })
        .joinToString(", ", prefix = if (server.tools.size == 1) "1 tool: " else "${server.tools.size} tools: ")
}

@Composable
private fun Head(text: String) = Text(text, style = titleLine(21), color = palette.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 4.dp).semantics { heading() })
@Composable
private fun Words(text: String, problem: Boolean = false, tag: String = "tool-words") = Text(text, style = MaterialTheme.typography.bodyLarge, color = if (problem) palette.danger else palette.soft,
    modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp).testTag(tag))

@Composable
internal fun ConnectedChatActivity.PluginsPage() {
    LaunchedEffect(Unit) { shelf.freshen(10 * 60_000L) }
    ListPage("Plugins", "plugins-page", { NewButton("Add", "server-new") { openPage(ConnectedChatActivity.Page.ADD_SERVER) } }) {
        val servers = shelf.servers.orEmpty()
        item { Head("MCP tool servers") }
        if (servers.isEmpty()) item { Words("A tool server lets chats look things up or do things for you. Add one, and you decide what each of its tools may do.") }
        items(servers, key = { it.place.id }) { ServerRow(it) }
        item {
            shelf.problem?.let { Words(it, problem = true) }
            if (servers.isNotEmpty()) Words("The model sees the names and descriptions of tools that are not set to Never allow. That adds a little to the cost of each message. Private chats use no tools.")
            Head("Other")
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { openWorkspace() }.testTag("connected-open-workspace").padding(horizontal = 24.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Drafts and project connections", style = rowTitle, color = palette.text)
                    Text("Saved drafts, and tool servers that belong to one project.", style = rowDetail, color = palette.soft)
                }
                Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
            }
        }
    }
}

@Composable
private fun ConnectedChatActivity.ServerRow(one: ToolShelf.Shelved) {
    val p = palette
    val busy = one.place.id in shelf.checking
    val wrong = one.server.problem != null && one.server.on && !busy
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Choose what it may do") { openServer(one.place.id) }.testTag("server-row").padding(start = 22.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(50.dp).diamond(p.raised), contentAlignment = Alignment.Center) { Glyph(R.drawable.gcai_glyph_server, p.quiet, size = 24) }
        Column(Modifier.weight(1f).padding(horizontal = 13.dp)) {
            Text(one.place.label, style = rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (busy) "Checking" else if (!one.server.on) "Off" else one.server.problem ?: tally(one.server), style = rowDetail, color = if (wrong) p.danger else p.soft, modifier = Modifier.testTag("server-state"))
            one.projectName?.let { Text("Only in $it", style = rowDetail, color = p.soft) }
        }
        Switch(checked = one.server.on, onCheckedChange = { shelf.turn(one.place.id, it) }, modifier = Modifier.testTag("server-on").semantics { contentDescription = "Use " + one.place.label + " in chats" })
    }
}

@Composable
private fun PermissionRow(title: String, detail: String, value: McpTool.Permission, tag: String, onClick: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Change", onClick = onClick).testTag(tag).heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = rowTitle, color = p.text)
            if (detail.isNotEmpty()) Text(detail, style = rowDetail, color = p.soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(value.label, style = rowDetail.copy(fontWeight = FontWeight.SemiBold), color = when (value) { McpTool.Permission.ALWAYS -> p.quiet; McpTool.Permission.ASK -> p.text; else -> p.soft },
            modifier = Modifier.padding(start = 14.dp, end = 6.dp).testTag("$tag-value"))
        Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 14)
    }
}

/** One server, with a choice for every tool. */
@Composable
internal fun ConnectedChatActivity.ServerPage(one: ToolShelf.Shelved, modifier: Modifier) {
    var choosing by remember { mutableStateOf<McpTool.Saved?>(null) }
    var starting by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var keying by remember { mutableStateOf(false) }
    val busy = one.place.id in shelf.checking
    val server = one.server
    LaunchedEffect(one.place.id) { shelf.freshen(10 * 60_000L) }
    Column(modifier.verticalScroll(rememberScrollState()).testTag("server-page")) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (server.on) "On in " + (one.projectName ?: "all chats") else "Off", style = MaterialTheme.typography.bodyLarge, color = palette.soft, modifier = Modifier.weight(1f))
            Switch(checked = server.on, onCheckedChange = { shelf.turn(one.place.id, it) }, modifier = Modifier.testTag("server-page-on").semantics { contentDescription = "Use in chats" })
        }
        if (busy) Words("Checking what it offers", tag = "server-checking") else server.problem?.let { Words(it + if (server.tools.isEmpty()) "" else " What you see is from the last time it answered.", problem = true, tag = "server-problem") }
        val (reads, acts) = server.tools.partition { it.tool.saysReads }
        listOf("Can change or send things" to acts, "Says it only reads" to reads).forEach { (title, tools) ->
            if (tools.isNotEmpty()) Head(title)
            tools.forEach { saved ->
                PermissionRow(saved.tool.title, if (saved.changed) "Changed by the server since you decided" else saved.tool.description, saved.permission, "tool-row") { choosing = saved } }
        }
        if (server.checkedAt > 0 && server.tools.isEmpty() && server.problem == null && !busy) Words("It answered, but offers no tools.")
        if (server.left > 0) Words(if (server.left == 1) "One tool was left out because this app cannot use its description safely." else "${server.left} tools were left out because this app cannot use their descriptions safely.")
        Head("This server")
        PermissionRow("New tools start as", "For tools it adds later", server.start, "tool-start") { starting = true }
        Words("If the server changes a tool, that tool goes back to asking.")
        shelf.problem?.let { Words(it, problem = true) }
        Text(one.place.endpoint, style = rowDetail, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
        TextButton(enabled = !busy, onClick = { shelf.check(one.place.id) }, modifier = Modifier.padding(horizontal = 12.dp).testTag("server-check")) { Text("Check for changes") }
        TextButton(enabled = !busy, onClick = { keying = true }, modifier = Modifier.padding(horizontal = 12.dp).testTag("server-key")) { Text(if (one.hasKey) "Change access key" else "Add an access key") }
        TextButton(onClick = { removing = true }, modifier = Modifier.padding(horizontal = 12.dp).testTag("server-remove")) { Text("Remove this server", color = palette.danger) }
        Spacer(Modifier.height(16.dp))
    }
    choosing?.let { saved -> PermissionSheet(saved.tool.title, saved.tool.description.ifEmpty { one.place.label }, saved.permission, McpTool.Permission.entries, { choosing = null }) {
        choosing = null; shelf.allow(one.place.id, saved.tool, it) } }
    if (starting) PermissionSheet("New tools", "When " + one.place.label + " adds a tool, it starts like this.", server.start, listOf(McpTool.Permission.ASK, McpTool.Permission.NEVER), { starting = false }) {
        starting = false; shelf.start(one.place.id, it) }
    if (removing) AlertDialog(onDismissRequest = { removing = false }, title = { Text("Remove " + one.place.label + "?") },
        text = { Text("Its access key and your choices for its tools are deleted from this phone. Chats keep the record of what was used.") },
        confirmButton = { TextButton(onClick = { removing = false; shelf.remove(one) { if (page == ConnectedChatActivity.Page.SERVER) openPage(ConnectedChatActivity.Page.PLUGINS) } }, modifier = Modifier.testTag("server-remove-yes")) { Text("Remove", color = palette.danger) } },
        dismissButton = { TextButton(onClick = { removing = false }) { Text("Keep") } })
    if (keying) KeyDialog(one) { keying = false }
}

private fun TextFieldState.take(): CharArray? { val held = text; return if (held.isEmpty()) null else CharArray(held.length) { held[it] } }

@Composable
private fun ConnectedChatActivity.KeyDialog(one: ToolShelf.Shelved, close: () -> Unit) {
    val key = remember { TextFieldState() }
    DisposableEffect(Unit) { onDispose { key.clearText() } }
    AlertDialog(onDismissRequest = close, title = { Text("Access key") }, text = {
        Column {
            Text("Only for " + one.place.label + ". It is encrypted on this phone and sent only to this server.")
            OutlinedSecureTextField(state = key, label = { Text("Access key") }, inputTransformation = InputTransformation.maxLengthReject(McpInventoryAuthorization.MAX_TOKEN),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("server-key-field"))
        }
    }, confirmButton = { TextButton(enabled = key.text.isNotEmpty(), onClick = { shelf.replaceKey(one, key.take()) { }; close() }) { Text("Save") } },
        dismissButton = { if (one.hasKey) TextButton(onClick = { shelf.replaceKey(one, null) { }; close() }) { Text("Remove key") } else TextButton(onClick = close) { Text("Cancel") } })
}

/** The lasting choices. Allowing once is offered where it means something: when a tool asks. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun PermissionSheet(title: String, detail: String, now: McpTool.Permission, choices: List<McpTool.Permission>, close: () -> Unit, choose: (McpTool.Permission) -> Unit) {
    val p = palette
    var picked by remember { mutableStateOf(now) }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.canvas,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), modifier = Modifier.semantics { testTagsAsResourceId = true }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 26.dp).testTag("permission-sheet")) {
            Text(title, style = titleLine(25), color = p.text, modifier = Modifier.padding(horizontal = 24.dp).semantics { heading() })
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = p.soft, maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp).padding(top = 3.dp, bottom = 10.dp))
            choices.forEach { one ->
                Row(Modifier.fillMaxWidth().selectable(selected = picked == one, role = Role.RadioButton) { picked = one }.testTag("permission-" + one.name.lowercase()).padding(horizontal = 24.dp, vertical = 10.dp)) {
                    RadioButton(selected = picked == one, onClick = null, modifier = Modifier.padding(top = 2.dp))
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(one.label, style = rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text)
                        Text(when (one) {
                            McpTool.Permission.ASK -> "Shows exactly what will be sent, then waits. You can allow it once."
                            McpTool.Permission.ALWAYS -> "Runs without asking. Each use still shows in the chat."
                            McpTool.Permission.NEVER -> "Cannot run. The model is not told about it."
                        }, style = MaterialTheme.typography.bodyMedium, color = p.soft)
                    }
                }
            }
            Button(onClick = { choose(picked) }, colors = quietButton(), modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 12.dp).heightIn(min = 54.dp).testTag("permission-done")) { Text("Done") }
        }
    }
}

@Composable
internal fun ConnectedChatActivity.AddServerPage(modifier: Modifier) {
    var name by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    val key = remember { TextFieldState() }
    var sent by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { shelf.problem = null; onDispose { key.clearText() } }
    LaunchedEffect(shelf.problem) { if (shelf.problem != null) sent = false }
    val shape = RoundedCornerShape(16.dp)
    Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Add only servers you trust. A server sees what is sent to its tools, and it writes the descriptions you will see.", style = MaterialTheme.typography.bodyLarge, color = palette.soft)
        OutlinedTextField(name, { if (it.length <= 64) name = it.replace("\n", "") }, label = { Text("Name") }, singleLine = true, shape = shape, modifier = Modifier.fillMaxWidth().testTag("server-name"))
        OutlinedTextField(address, { if (it.length <= 512) address = it.replace("\n", "") }, label = { Text("Address") }, placeholder = { Text("https://example.com/mcp") }, singleLine = true, shape = shape,
            modifier = Modifier.fillMaxWidth().testTag("server-address"))
        OutlinedSecureTextField(state = key, label = { Text("Access key, if it needs one") }, shape = shape, inputTransformation = InputTransformation.maxLengthReject(McpInventoryAuthorization.MAX_TOKEN),
            supportingText = { Text("Encrypted on this phone, never backed up, and sent only to this address. Signing in through a web page is not supported yet.") }, modifier = Modifier.fillMaxWidth().testTag("server-new-key"))
        shelf.problem?.let { Notice(it, Modifier.testTag("server-new-problem")) }
        Button(enabled = !sent && name.isNotBlank() && address.isNotBlank(), onClick = {
            sent = true; shelf.problem = null
            shelf.add(name, address, key.take()) { if (page == ConnectedChatActivity.Page.ADD_SERVER) openServer(it) }
        }, colors = quietButton(), modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("server-add")) { Text(if (sent) "Adding" else "Add and check") }
        Text("Its tools start by asking every time.", style = MaterialTheme.typography.bodyMedium, color = palette.soft)
        Spacer(Modifier.height(12.dp))
    }
}

/** The question itself: what, where, exactly which details, and four plain answers. */
@Composable
internal fun ConnectedChatActivity.AskBand(question: ToolShelf.Question) {
    val p = palette
    val item = question.item
    var exact by remember(question) { mutableStateOf(false) }
    val view = remember(question) { BringIntoViewRequester() }
    LaunchedEffect(question) { withFrameNanos { }; view.bringIntoView() }
    Column(Modifier.edgeToEdge(24.dp).background(p.glass.band).padding(horizontal = 24.dp, vertical = 20.dp).bringIntoViewRequester(view).testTag("tool-ask").semantics { liveRegion = LiveRegionMode.Assertive }) {
        Text("Let " + item.serverLabel + " do this?", style = titleLine(21), color = p.text, modifier = Modifier.semantics { heading() })
        Text(item.tool.title, style = rowTitle.copy(fontWeight = FontWeight.SemiBold), color = p.text, modifier = Modifier.padding(top = 8.dp).testTag("tool-ask-title"))
        if (question.changed) Text("The server changed this tool since you last decided.", style = MaterialTheme.typography.bodyMedium, color = p.text, modifier = Modifier.padding(top = 4.dp))
        val lines = remember(question) { ToolShelf.lines(question.arguments) }
        SelectionContainer {
            Column(Modifier.padding(top = 8.dp, bottom = 4.dp).testTag("tool-ask-details"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (lines.isEmpty()) Text("Nothing else is sent.", style = MaterialTheme.typography.bodyMedium, color = p.soft)
                else if (exact) Text(Json.write(question.arguments), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace), color = p.text)
                else lines.forEach { (name, value) -> Column {
                    Text(name, style = MaterialTheme.typography.labelMedium, color = p.soft)
                    Text(value, style = MaterialTheme.typography.bodyLarge, color = p.text)
                } }
            }
        }
        if (lines.isNotEmpty()) Text(if (exact) "Show as a list" else "Show exact data", style = MaterialTheme.typography.labelLarge, color = p.quiet,
            modifier = Modifier.clickable(role = Role.Button) { exact = !exact }.padding(vertical = 14.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AskButton("Allow once", "tool-once", true) { shelf.reply(question, ToolShelf.Answer.ONCE) }
            AskButton("Always allow", "tool-always", false) { shelf.reply(question, ToolShelf.Answer.ALWAYS) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AskButton("Not now", "tool-not-now", false) { shelf.reply(question, ToolShelf.Answer.NOT_NOW) }
            AskButton("Never allow", "tool-never", false) { shelf.reply(question, ToolShelf.Answer.NEVER) }
        }
        Text("Always and Never are kept for this tool until you change them in Plugins.", style = MaterialTheme.typography.bodyMedium, color = p.soft, modifier = Modifier.padding(top = 12.dp))
    }
}

@Composable
private fun RowScope.AskButton(label: String, tag: String, first: Boolean, onClick: () -> Unit) {
    val p = palette
    Button(onClick = onClick, colors = if (first) quietButton() else ButtonDefaults.buttonColors(containerColor = p.text.copy(alpha = 0.09f), contentColor = p.text), contentPadding = PaddingValues(horizontal = 12.dp),
        modifier = Modifier.weight(1f).heightIn(min = 52.dp).testTag(tag)) { Text(label, style = rowTitle.copy(fontWeight = FontWeight.SemiBold), maxLines = 1) }
}

/** What tools did for one reply. Each line opens to show what was sent and what came back. */
@Composable
internal fun UsedTools(used: List<ToolUse>, modifier: Modifier = Modifier) {
    if (used.isEmpty()) return
    val p = palette
    Column(modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("tools-used")) {
        used.forEachIndexed { index, one ->
            var open by remember(index, one.at) { mutableStateOf(false) }
            val went = one.reached() && !one.problem
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Hide details" else "Show details") { open = !open }.testTag("tool-used").heightIn(min = 48.dp).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Glyph(if (went) R.drawable.gcai_glyph_check else if (one.reached()) R.drawable.gcai_glyph_info else R.drawable.gcai_glyph_close, if (one.outcome == ToolUse.Outcome.FAILED) p.danger else p.soft, size = 18)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(one.tool, style = MaterialTheme.typography.bodyLarge, color = p.text)
                    Text(one.server + ", " + one.outcome.said + if (one.problem && one.reached() && one.outcome != ToolUse.Outcome.FAILED) ", reported a problem" else "", style = rowDetail, color = p.soft)
                }
                Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 14)
            }
            if (open) SelectionContainer { Column(Modifier.fillMaxWidth().padding(start = 30.dp, bottom = 10.dp).testTag("tool-used-details")) {
                Text(if (one.reached()) "Sent" else "Would have been sent", style = MaterialTheme.typography.labelMedium, color = p.soft)
                Text(one.sent.ifEmpty { "Nothing" }, style = MaterialTheme.typography.bodyMedium, color = p.text)
                if (one.got.isNotEmpty()) {
                    Text(if (one.reached()) "Came back" else "Why", style = MaterialTheme.typography.labelMedium, color = p.soft, modifier = Modifier.padding(top = 8.dp))
                    Text(one.got, style = MaterialTheme.typography.bodyMedium, color = p.text)
                }
            } }
        }
    }
}
