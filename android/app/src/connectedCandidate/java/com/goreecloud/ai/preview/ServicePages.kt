package com.goreecloud.ai.preview

import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.security.MessageDigest

private val ToolService.icon get() = when (this) {
    ToolService.MESH -> R.drawable.gcai_glyph_mesh
    ToolService.COMMANDER -> R.drawable.gcai_glyph_monitor
    ToolService.WORK -> R.drawable.gcai_glyph_checks
    ToolService.DESKTOP -> R.drawable.gcai_glyph_terminal
    ToolService.GMAIL -> R.drawable.gcai_glyph_mail
    ToolService.GITHUB -> R.drawable.gcai_glyph_branch
    ToolService.CLOUDFLARE -> R.drawable.gcai_glyph_cloud
}
private val head = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold)

internal fun ConnectedChatActivity.accountsOf(service: ToolService) = shelf.servers.orEmpty().filter { it.service == service }

/** Where an account may be used, as a short sentence. */
internal fun ConnectedChatActivity.usedIn(one: ToolShelf.Shelved): String {
    if (one.projectName != null) return "Only in the project " + one.projectName
    if (shelf.where.everywhere(one.place.id)) return "In every chat"
    val names = shelf.where.projectsOf(one.place.id).mapNotNull { id -> projects?.firstOrNull { it.id == id }?.name }
    return when (names.size) { 0 -> "In no project yet"; 1 -> "Only in the project " + names[0]; else -> "Only in " + names.size + " projects" }
}

/** One line of a list. The colors come from what it stands on. */
@Composable
private fun Line(icon: Int, title: String, detail: String, tag: String, ink: Color, soft: Color, glyph: Color, onClick: (() -> Unit)?, problem: Boolean = false, end: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)).testTag(tag).then(pageSides).heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, glyph, size = 25)
        Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
            Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = ink)
            if (detail.isNotEmpty()) Text(detail, fontSize = 15.sp, lineHeight = 21.sp, color = if (problem) palette.danger else soft)
        }
        end()
    }
}

/** GoreeCloud's own tools stand on the green field. Everybody else's are below it. */
@Composable
internal fun ConnectedChatActivity.PluginsPage() {
    val p = palette
    LaunchedEffect(Unit) { shelf.freshen(10 * 60_000L) }
    val servers = shelf.servers.orEmpty()
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        FieldBar {
            MenuButton(p.onField)
            Text("Plugins", style = titleLine(26), color = p.onField, modifier = Modifier.weight(1f).padding(start = 6.dp).semantics { heading() })
            GlyphButton(R.drawable.gcai_glyph_plus, "Add another server", "server-new", tint = p.onField, size = 24) { openPage(ConnectedChatActivity.Page.ADD_SERVER) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("plugins-page"), contentPadding = PaddingValues(bottom = 20.dp)) {
            item(key = "own") {
                Column(Modifier.fillMaxWidth().background(p.field).padding(bottom = 10.dp)) {
                    Text("GoreeCloud", style = head, color = p.onField, modifier = pageSides.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 2.dp).semantics { heading() })
                    val mesh = servers.firstOrNull { it.service == ToolService.MESH }
                    val place = shelf.mesh()
                    ToolService.entries.filter { it.own }.forEachIndexed { i, one ->
                        if (i > 0) HorizontalDivider(color = p.onField.copy(alpha = 0.18f))
                        val open = one == ToolService.MESH && (mesh != null || place != null)
                        Line(one.icon, one.label, when {
                            one == ToolService.MESH && mesh == null && place == null -> "Needs an account on your GoreeCloud server"
                            one == ToolService.MESH && mesh != null && !mesh.server.on -> "Off"
                            one == ToolService.MESH && mesh?.server?.problem != null -> mesh.server.problem
                            one == ToolService.COMMANDER && mesh != null -> "Works through GoreeCloud Mesh"
                            else -> one.about
                        }, "service-" + one.name.lowercase(), p.onField, p.onFieldSoft, p.onField, if (!open) null else ({ if (mesh == null) startConnect(one) else openServer(mesh.place.id) })) {
                            if (open && mesh == null) Text("Connect", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.onField) else if (open) Glyph(R.drawable.gcai_glyph_chevron, p.onFieldSoft, size = 18)
                        }
                    }
                }
            }
            item(key = "others") { Text("Other services", style = head, color = p.text, modifier = pageSides.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp).semantics { heading() }) }
            items(ToolService.entries.filter { !it.own }, key = { it.name }) { one ->
                val mine = servers.filter { it.service == one }
                val wrong = mine.firstOrNull { it.server.on && it.server.problem != null }
                Line(one.icon, one.label, when { mine.isEmpty() -> ""; wrong != null -> (if (mine.size > 1) wrong.account + ": " else "") + wrong.server.problem; mine.size == 1 -> "1 account"; else -> "${mine.size} accounts" },
                    "service-" + one.name.lowercase(), p.text, p.soft, p.action, { if (mine.isEmpty()) startConnect(one) else openService(one) }, wrong != null) {
                    if (mine.isEmpty()) Text("Connect", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.quiet) else Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18)
                }
                HorizontalDivider(color = p.line)
            }
            items(servers.filter { it.service == null }, key = { it.place.id }) { ServerRow(it) }
            item(key = "about") {
                shelf.problem?.let { ToolWords(it, problem = true) }
                ToolWords("Your chats use what you allow. Every project can choose for itself. The model sees the names and descriptions of tools that are not set to Never allow, which adds a little to the cost of each message. Private chats use no tools.")
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { openWorkspace() }.testTag("connected-open-workspace").then(pageSides).heightIn(min = 60.dp).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Drafts and project connections", style = rowTitle, color = p.text, modifier = Modifier.weight(1f))
                    Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18)
                }
            }
        }
        StatusLines(Modifier.navigationBarsPadding().padding(horizontal = 24.dp))
    }
}

/** The accounts of one service, and what the one that was picked may do. */
@Composable
internal fun ConnectedChatActivity.ServicePage(service: ToolService, back: () -> Unit) {
    val p = palette
    val mine = accountsOf(service)
    LaunchedEffect(service, mine.isEmpty(), shelf.servers == null) { if (mine.isEmpty() && shelf.servers != null) openPage(ConnectedChatActivity.Page.PLUGINS) }
    LaunchedEffect(service) { shelf.freshen(10 * 60_000L) }
    var picked by remember(service) { mutableLongStateOf(0L) }
    val shown = mine.firstOrNull { it.place.id == picked } ?: mine.firstOrNull()
    var choosing by remember { mutableStateOf<McpTool.Saved?>(null) }
    AccountFrame(service.label, back, "service-page") {
        Text("Accounts", style = head, color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp).semantics { heading() })
        mine.forEach { one ->
            val busy = one.place.id in shelf.checking
            val wrong = one.server.on && !busy && one.server.problem != null
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open") { openServer(one.place.id) }.testTag("service-account").heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Face(one.account.take(1).uppercase(), faceColor(one.account), 42.dp)
                Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
                    Text(one.account, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                    Text(if (busy) "Checking" else if (!one.server.on) "Off" else if (wrong) one.server.problem!! else usedIn(one), fontSize = 15.sp, lineHeight = 21.sp, color = if (wrong) p.danger else p.soft, modifier = Modifier.testTag("service-account-state"))
                }
                Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18)
            }
            HorizontalDivider(color = p.line)
        }
        FactRow(Modifier.clickable(role = Role.Button) { startConnect(service) }.testTag("service-add"), R.drawable.gcai_glyph_plus, "Add an account", "")
        if (shown != null && shown.server.tools.isNotEmpty()) {
            if (mine.size > 1) Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 14.dp)) {
                mine.filter { it.server.tools.isNotEmpty() }.forEach { one ->
                    TextButton({ picked = one.place.id }, Modifier.heightIn(min = 48.dp).semantics { selected = one === shown }.testTag("service-pick")) { Text(one.account, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = if (one === shown) p.quiet else p.soft) }
                }
            }
            Text(shown.account + " may", style = head, color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = if (mine.size > 1) 4.dp else 22.dp, bottom = 4.dp).semantics { heading() })
            shown.server.tools.sortedBy { !it.tool.saysReads }.forEach { saved ->
                PermissionRow(saved.tool.title, if (saved.changed) "Changed by the service since you decided" else saved.tool.description, saved.permission, "tool-row") { choosing = saved }
                HorizontalDivider(color = p.line)
            }
        }
        shelf.problem?.let { ToolWords(it, problem = true) }
    }
    choosing?.let { saved -> PermissionSheet(saved.tool.title, saved.tool.description.ifEmpty { service.label }, saved.permission, McpTool.Permission.entries, { choosing = null }) { choosing = null; shown?.let { one -> shelf.allow(one.place.id, saved.tool, it) } } }
}

private val FACES = intArrayOf(0x3F4FA8, 0xB5541C, 0x0E5C40, 0x7A3E8E, 0x1F6F8B, 0x8A5A00)
private fun faceColor(name: String) = FACES[(name.lowercase().hashCode() and Int.MAX_VALUE) % FACES.size]

/** For every chat, or only for some projects. [onlyIn] is null for every chat. */
@Composable
private fun ConnectedChatActivity.WhereChoice(onlyIn: Set<Long>?, change: (Set<Long>?) -> Unit) {
    val p = palette
    Text("Where may it be used?", style = head, color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp).semantics { heading() })
    Column(Modifier.selectableGroup()) {
        Pick("In every chat", "Also in projects, unless one chooses otherwise", onlyIn == null, "where-everywhere") { change(null) }
        Pick("Only in projects I choose", "Other chats never see it", onlyIn != null, "where-projects") { if (onlyIn == null) change(emptySet()) }
    }
    if (onlyIn != null) {
        val all = projects.orEmpty()
        if (all.isEmpty()) ToolWords("You have no projects yet. You can choose one later.")
        all.forEach { project ->
            val on = project.id in onlyIn
            Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { change(if (it) onlyIn + project.id else onlyIn - project.id) }.testTag("where-project").heightIn(min = 60.dp).padding(start = 68.dp, end = 24.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Emblem(project.glyph, project.color, 36.dp)
                Text(project.name, style = rowTitle, color = p.text, modifier = Modifier.weight(1f).padding(horizontal = 14.dp))
                Checkbox(on, null)
            }
        }
    }
    HorizontalDivider(color = p.line)
}

@Composable
internal fun ConnectedChatActivity.WhereUsed(one: ToolShelf.Shelved) =
    WhereChoice(if (shelf.where.everywhere(one.place.id)) null else shelf.where.projectsOf(one.place.id)) { shelf.use(one.place.id, it) }

internal fun ConnectedChatActivity.signInAgain(one: ToolShelf.Shelved) {
    openedService = one.service ?: return
    shelf.problem = null
    ToolSigning.cancel()
    signIn(ToolWish(account, one.service, one.account, null, one.place.endpoint, one.place.id), another = false)
    openPage(ConnectedChatActivity.Page.CONNECT)
}

private const val GOOGLE_APP = "gcai_google_app"
private fun ConnectedChatActivity.googleApp() = applicationContext.getSharedPreferences(GOOGLE_APP, 0).getString("id", null)
private fun ConnectedChatActivity.signIn(wish: ToolWish, another: Boolean) = ToolSigning.begin(applicationContext, wish, when (wish.service?.way) { ToolService.Way.NAMED -> googleApp(); ToolService.Way.OWN -> ToolService.MESH_APP; else -> null }, another) { browse(it) }

/** A new account of a service, in one page. The same page follows the sign-in while the browser is in front. */
@Composable
internal fun ConnectedChatActivity.ConnectPage(service: ToolService, back: () -> Unit) {
    val p = palette
    val context = LocalContext.current
    val mine = accountsOf(service)
    var name by remember(service) { mutableStateOf(if (mine.isEmpty()) "Personal" else "") }
    var onlyIn by remember(service) { mutableStateOf<Set<Long>?>(null) }
    var app by remember(service) { mutableStateOf(googleApp().orEmpty()) }
    val key = remember(service) { TextFieldState() }
    var sent by remember(service) { mutableStateOf(false) }
    var odd by remember(service) { mutableStateOf<String?>(null) }
    DisposableEffect(service) { onDispose { key.clearText() } }
    val now = ToolSigning.now
    val works = sent || now == ToolSigning.Now.ASKING || now == ToolSigning.Now.TAKING
    val waits = now == ToolSigning.Now.BROWSER
    val named = service.way == ToolService.Way.NAMED
    val keyed = service.way == ToolService.Way.KEY
    val mesh = service == ToolService.MESH
    val ready = (mesh || name.isNotBlank()) && (!named || app.isNotBlank()) && (!keyed || key.text.isNotEmpty())
    val trouble = odd ?: shelf.problem ?: if (now != ToolSigning.Now.TROUBLE) null else if (ToolSigning.noBrowser) "This phone has no browser that could open the sign-in." else when (ToolSigning.why) {
        SignIn.Why.STOPPED -> "You did not sign in. Nothing was connected."
        SignIn.Why.LATER -> service.signer() + " is not answering. Try again in a moment."
        SignIn.Why.AGAIN -> "That took too long. Start the sign-in again."
        SignIn.Why.NOT_ALLOWED -> service.signer() + " did not let this app in." + if (named) " Check the client ID." else ""
        SignIn.Why.NONE -> if (mesh) "Your server has no entrance to Mesh." else service.signer() + " does not know this app yet."
        else -> "The answer did not fit, so the app stopped. Nothing was connected."
    }
    AccountFrame("Connect " + service.label, back, "connect-page", foot = {
        if (trouble != null) Notice(trouble, Modifier.padding(bottom = 8.dp).testTag("connect-problem"))
        if (waits) Text("Finish in the browser, at " + ToolSigning.host + ".", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("connect-waits").semantics { liveRegion = LiveRegionMode.Polite })
        Button({
            odd = null; shelf.problem = null
            if (waits) { ToolSigning.openAgain { browse(it) }; return@Button }
            try { service.kept(name) } catch (why: IllegalArgumentException) { odd = why.message; return@Button }
            if (mesh && mine.isNotEmpty()) { odd = "Mesh is already connected."; return@Button }
            if (!mesh && mine.any { it.account.equals(name.trim(), true) }) { odd = "You already have an account with that name."; return@Button }
            if (keyed) { sent = true; shelf.connect(service, name, onlyIn, key.take(), null, { sent = false; if (page == ConnectedChatActivity.Page.CONNECT) openService(service) }, { sent = false }) }
            else {
                if (named) applicationContext.getSharedPreferences(GOOGLE_APP, 0).edit().putString("id", app.trim()).apply()
                signIn(ToolWish(account, service, name.trim(), onlyIn, (if (mesh) shelf.mesh() else service.endpoint) ?: return@Button), another = mine.isNotEmpty())
            }
        }, Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("connect-go"), enabled = (ready || waits) && !works, colors = quietButton()) {
            Text(when { works -> "One moment"; waits -> "Open the browser again"; keyed -> "Connect"; else -> "Sign in with " + service.signer() }, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold)
        }
        if (waits) Quiet("Cancel", "connect-cancel") { ToolSigning.cancel() }
    }) {
        if (!mesh) Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp)) {
            Text("Call this account", fontSize = 15.sp, lineHeight = 20.sp, color = p.soft)
            Entry(name, "Personal, Family, Work", "connect-name") { if (it.length <= ToolService.MAX_ACCOUNT) name = it.replace("\n", "") }
        }
        WhereChoice(onlyIn) { onlyIn = it }
        if (named) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 14.dp)) {
                Text("Client ID from Google", fontSize = 15.sp, lineHeight = 20.sp, color = p.soft)
                Entry(app, "…googleusercontent.com", "connect-app") { if (it.length <= 200) app = it.trim() }
                Text("Google has to know an app before it may touch mail. You do this once: make a client of the type Android with these two values, allow its custom address there, and turn on the Gmail service.", fontSize = 15.sp, lineHeight = 22.sp, color = p.soft, modifier = Modifier.padding(top = 12.dp))
                SelectionContainer { Text(context.packageName + "\n" + remember { fingerprint(context.packageManager, context.packageName) }, fontSize = 14.sp, lineHeight = 21.sp, color = p.text, modifier = Modifier.padding(top = 8.dp)) }
                TextButton({ if (!browse("https://console.cloud.google.com/auth/clients")) odd = "This phone has no browser." }, Modifier.testTag("connect-help")) { Text("Open Google", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.quiet) }
            }
            HorizontalDivider(color = p.line)
        }
        if (keyed) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 14.dp)) {
                OutlinedSecureTextField(state = key, label = { Text("Access token from " + service.signer()) }, inputTransformation = InputTransformation.maxLengthReject(McpInventoryAuthorization.MAX_TOKEN), modifier = Modifier.fillMaxWidth().testTag("connect-key"))
                Text("Make one that can do only what you want to use here. It is encrypted on this phone, never backed up, and sent only to " + service.signer() + ".", fontSize = 15.sp, lineHeight = 22.sp, color = p.soft, modifier = Modifier.padding(top = 10.dp))
                TextButton({ if (!browse("https://github.com/settings/personal-access-tokens/new")) odd = "This phone has no browser." }, Modifier.testTag("connect-help")) { Text("Make one at " + service.signer(), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.quiet) }
            }
            HorizontalDivider(color = p.line)
        } else Fact(R.drawable.gcai_glyph_globe, "You sign in in your browser", service.signer() + " asks for your password. This app never sees it")
        if (mesh) {
            Fact(R.drawable.gcai_glyph_shield, "It only looks things up", "This entrance cannot change anything")
            Fact(R.drawable.gcai_glyph_sparkle, "What it finds goes to the AI that answers", "It asks you before each look, until you allow it")
        } else Fact(R.drawable.gcai_glyph_shield, "It asks before it changes anything", "You can change that for each tool later")
    }
}

@Composable
private fun Entry(value: String, hint: String, tag: String, change: (String) -> Unit) {
    val p = palette
    val style = TextStyle(fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.Medium, color = p.text)
    BasicTextField(value, change, textStyle = style, singleLine = true, cursorBrush = SolidColor(p.action), modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = hint }, decorationBox = { field ->
        Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) { if (value.isEmpty()) Text(hint, style = style.copy(fontWeight = FontWeight.Normal), color = p.soft); field() }
    })
    HorizontalDivider(thickness = 2.dp, color = p.line)
}

/** What Google asks for beside the name, so that nobody else can use it. It is public. */
private fun fingerprint(packages: PackageManager, name: String): String = try {
    // Android 8 knows only the older way to ask. The answer is shown and decides nothing.
    val signer = (if (android.os.Build.VERSION.SDK_INT >= 28) packages.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        else @Suppress("DEPRECATION") packages.getPackageInfo(name, PackageManager.GET_SIGNATURES).signatures)!!.first()
    MessageDigest.getInstance("SHA-1").digest(signer.toByteArray()).joinToString(":") { "%02X".format(it) }
} catch (_: Exception) { "" }

/** A project uses the same tools as every chat, or only those that are on here. */
@Composable
internal fun ConnectedChatActivity.ProjectToolsPage(project: WorkspaceStore.Project, back: () -> Unit) {
    val p = palette
    val all = shelf.servers.orEmpty().filter { it.project == McpDefinitionStore.PERSONAL || it.project == project.id }
    val chooses = shelf.where.chooses(project.id)
    AccountFrame(null, back, "project-tools", top = {
        Text(project.name, fontSize = 15.sp, lineHeight = 20.sp, color = p.onFieldSoft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp))
        Text("Tools", style = titleLine(30), color = p.onField, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 2.dp).semantics { heading() })
    }) {
        Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 6.dp).fillMaxWidth().clip(CircleShape).background(p.raised).padding(4.dp).selectableGroup()) {
            listOf("Same as in chats" to false, "Only these" to true).forEach { (label, own) ->
                val on = chooses == own
                Box(Modifier.weight(1f).clip(CircleShape).background(if (on) p.action else Color.Transparent).clickable(role = Role.RadioButton) {
                    if (own && !chooses) shelf.choose(project.id, all.filter { shelf.uses(it, project.id) }.map { it.place.id }.toSet()) else if (!own && chooses) shelf.choose(project.id, null)
                }.semantics { selected = on }.testTag(if (own) "project-tools-only" else "project-tools-same").heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Text(label, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) p.onAction else p.text, textAlign = TextAlign.Center)
                }
            }
        }
        if (all.isEmpty()) ToolWords("Nothing is connected yet. Tools are added in Plugins.")
        listOf("GoreeCloud" to all.filter { it.service?.own == true }, "Other services" to all.filter { it.service?.own != true }).forEach { (title, group) ->
            if (group.isNotEmpty()) Text(title, style = head, color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp).semantics { heading() })
            group.forEach { one ->
                val used = shelf.uses(one, project.id)
                FactRow(Modifier.testTag("project-tool"), one.service?.icon ?: R.drawable.gcai_glyph_server, one.service?.label ?: one.place.label, if (!one.server.on) "Off in Plugins" else if (one.service != null) "Account: " + one.account else "") {
                    Switch(used, { on -> shelf.choose(project.id, all.filter { if (it === one) on else shelf.uses(it, project.id) }.map { it.place.id }.toSet()) }, enabled = chooses,
                        modifier = Modifier.testTag("project-tool-on").semantics { contentDescription = "Use " + one.place.label + " in " + project.name })
                }
            }
        }
        ToolWords(if (chooses) "A tool that is off here is never told to the model." else "This project uses what every chat uses, and accounts that you gave to it.")
    }
}
