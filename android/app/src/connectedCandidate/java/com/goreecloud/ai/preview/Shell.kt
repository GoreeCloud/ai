package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.flow.drop
import com.goreecloud.ui.material3.GoreeAiProvider

/** One color in three strengths, the same everywhere the levels appear. The words beside it carry the meaning. */
@Composable
internal fun levelColor(level: SmartRouter.Level) = palette.action.copy(alpha = when (level) {
    SmartRouter.Level.LOW -> 0.30f
    SmartRouter.Level.MIDDLE -> 0.60f
    SmartRouter.Level.STRONG -> 1f
})

/** The sidebar: a dark rail of places and a panel that shows what is in the chosen one, over the live page. */
@Composable
internal fun ConnectedChatActivity.WithMenu(enabled: Boolean, rest: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberDrawerState(DrawerValue.Closed)
    val moves = remember { motionAllowed(applicationContext) }
    val backdrop = rememberBackdrop()
    LaunchedEffect(menuOpen) {
        if (menuOpen) { rest(); collect() }
        val wanted = if (menuOpen) DrawerValue.Open else DrawerValue.Closed
        if (state.targetValue != wanted || state.currentValue != wanted) when {
            !moves -> state.snapTo(wanted)
            menuOpen -> state.open()
            else -> state.close()
        }
    }
    LaunchedEffect(state) { snapshotFlow { state.currentValue }.drop(1).collect { menuOpen = it == DrawerValue.Open } }
    ModalNavigationDrawer(drawerState = state, gesturesEnabled = enabled || menuOpen, scrimColor = Color(0x59061510), drawerContent = {
        BoxWithConstraints {
            val wide = minOf(362.dp, maxWidth - 36.dp)
            val away = with(LocalDensity.current) { -wide.toPx() + 1f }
            // Nothing is drawn, blurred or read aloud while the sidebar is away.
            val here by remember(away) { derivedStateOf { state.currentValue == DrawerValue.Open || state.targetValue == DrawerValue.Open || !state.currentOffset.isNaN() && state.currentOffset > away } }
            if (here) Sidebar(backdrop, wide) else Spacer(Modifier.width(wide).fillMaxHeight())
        }
    }) { Box(Modifier.fillMaxSize().behindGlass(backdrop)) { content() } }
}

internal enum class Panel(val label: String, val icon: Int) {
    CHATS("Chats", R.drawable.gcai_glyph_chats), PROJECTS("Projects", R.drawable.gcai_glyph_folders), ARTIFACTS("Artifacts", R.drawable.gcai_glyph_artifacts),
    FILES("Files", R.drawable.gcai_glyph_files), IMAGES("Images", R.drawable.gcai_glyph_image)
}

@Composable
private fun ConnectedChatActivity.Sidebar(backdrop: Backdrop, wide: Dp) {
    val g = palette.glass
    Row(Modifier.width(wide).fillMaxHeight().semantics { paneTitle = "Menu" }) {
        Column(Modifier.width(84.dp).fillMaxHeight().frosted(backdrop, RectangleShape, g.rail, Pine).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
            .padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                RailItem("Home", R.drawable.gcai_glyph_house, "home") { menuOpen = false; go(ConnectedChatActivity.Page.HOME) }
                Panel.entries.forEach { RailItem(it.label, it.icon, "panel-" + it.name.lowercase(), panel == it) { panel = it } }
                RailItem("Scheduled", R.drawable.gcai_glyph_clock, "scheduled") { menuOpen = false; go(ConnectedChatActivity.Page.SCHEDULED) }
                RailItem("Agents", R.drawable.gcai_glyph_agents, "agents") { menuOpen = false; go(ConnectedChatActivity.Page.AGENTS) }
                RailItem("Plugins", R.drawable.gcai_glyph_plugins, "plugins") { menuOpen = false; go(ConnectedChatActivity.Page.PLUGINS) }
                RailItem("Prompts", R.drawable.gcai_glyph_prompts, "prompts") { menuOpen = false; go(ConnectedChatActivity.Page.PROMPTS) }
            }
            RailItem("Settings", R.drawable.gcai_glyph_settings, "settings") { menuOpen = false; go(ConnectedChatActivity.Page.SETTINGS) }
        }
        val shape = RoundedCornerShape(topEnd = 30.dp, bottomEnd = 30.dp)
        Column(Modifier.weight(1f).fillMaxHeight().frosted(backdrop, shape, g.panel, g.panel.copy(alpha = 1f))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)).padding(top = 10.dp, bottom = 4.dp)) {
            if (panel == Panel.CHATS) AccountHead()
            Box(Modifier.weight(1f)) {
                when (panel) {
                    Panel.CHATS -> ChatsPanel()
                    Panel.PROJECTS -> ProjectsPanel()
                    Panel.ARTIFACTS -> ArtifactsPanel()
                    Panel.FILES -> FilesPanel()
                    Panel.IMAGES -> ImagesPanel()
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = g.soft.copy(alpha = 0.18f))
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { menuOpen = false; if (own() || mixed()) choosingMode = true else openPage(if (GoreeAiProvider.OpenRouter in ai?.state?.saved.orEmpty() && hasAi()) ConnectedChatActivity.Page.MODEL else ConnectedChatActivity.Page.AI) }.heightIn(min = 60.dp)
                .padding(horizontal = 20.dp).testTag("menu-router"), verticalAlignment = Alignment.CenterVertically) {
                Glyph(if (own()) R.drawable.gcai_glyph_server else R.drawable.gcai_glyph_router, palette.quiet, size = 22)
                Column(Modifier.padding(start = 14.dp)) {
                    Text(if (!hasAi()) "AI is off" else if (mixed()) "Picks who answers" else if (own()) "Your server is on" else if (!automatic) "Using one exact model" else (if (routerMode == RouterMode.PICK) "Smart Router" else routerMode.label) + " is on", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = palette.text)
                    if (automatic) Text(if (!hasAi()) "Connect your own" else if (own()) "Answers cost nothing" else spentLine(), fontSize = 14.sp, lineHeight = 19.sp, color = g.soft)
                }
            }
        }
    }
}

internal fun dollars(cost: Double): String = if (cost > 0 && cost < 0.005) "<$0.01" else String.format(Locale.US, "$%.2f", cost)
internal fun ConnectedChatActivity.spentLine() = dollars(spentToday()) + if (dayLimit > 0) " of " + dollars(dayLimit / 100.0) + " used today" else " used today"

@Composable
private fun RailItem(label: String, icon: Int, tag: String, on: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = if (tag.startsWith("panel")) Role.Tab else Role.Button, onClick = onClick).semantics { selected = on }.testTag("menu-$tag").padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(44.dp).then(if (on) Modifier.diamond(Lime, 0.1f) else Modifier), contentAlignment = Alignment.Center) { Glyph(icon, if (on) Pine else OnRail, size = 24) }
        Text(label, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) Color.White else OnRail, maxLines = 1)
    }
}

/** A small heading that opens the full list. */
@Composable
private fun PanelHead(text: String, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show all", onClick = onClick).heightIn(min = 48.dp).testTag(tag).padding(start = 20.dp, end = 18.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = palette.glass.soft, modifier = Modifier.weight(1f).semantics { heading() })
        Glyph(R.drawable.gcai_glyph_chevron, palette.glass.soft, size = 16)
    }
}

@Composable
private fun PanelTitle(text: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = titleLine(25), color = palette.text, modifier = Modifier.weight(1f).semantics { heading() })
        action()
    }
}

@Composable
private fun PanelSaid(text: String) = Text(text, fontSize = 15.sp, lineHeight = 22.sp, color = palette.glass.soft, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))

@Composable
private fun PanelLabel(text: String, modifier: Modifier = Modifier) = Text(text, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = palette.glass.soft,
    modifier = modifier.padding(horizontal = 20.dp, vertical = 5.dp).semantics { heading() })

/** One line in a panel. [lead] is a badge or an icon in the same width, so names line up. */
@Composable
private fun PanelRow(title: String, detail: String, tag: String, here: Boolean = false, end: Int? = null, lead: @Composable () -> Unit, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(20.dp)).background(if (here) palette.glass.here else Color.Transparent)
        .clickable(role = Role.Button, onClick = onClick).semantics { selected = here }.testTag(tag).heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) { lead() }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, fontSize = 14.sp, lineHeight = 19.sp, color = palette.glass.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (end != null) Glyph(end, palette.glass.soft, Modifier.padding(start = 8.dp), size = 16)
    }
}

@Composable
private fun ConnectedChatActivity.PanelChat(chat: ChatLibrary.Summary, pin: Boolean) {
    val project = projects?.firstOrNull { it.id == chat.project }
    PanelRow(chat.title, if (pin) "" else whenSaid(chat.updatedAt), "menu-chat", here = page == ConnectedChatActivity.Page.CHAT && chat.id == chatId,
        end = if (pin) R.drawable.gcai_glyph_pin else null, lead = {
            if (project != null) Emblem(project.glyph, project.color, 36.dp) else Glyph(R.drawable.gcai_glyph_chat, palette.glass.soft, size = 22) }) {
        menuOpen = false; openChat(chat, ConnectedChatActivity.Page.HOME) }
}

@Composable
private fun ConnectedChatActivity.ChatsPanel() = LazyColumn(Modifier.fillMaxSize().testTag("chats-panel")) {
    item(key = "new") {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            Button(onClick = { menuOpen = false; newChat() }, colors = quietButton(), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("menu-new-chat")) {
                Glyph(R.drawable.gcai_glyph_compose, palette.onAction, size = 20)
                Text("New Chat", fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp))
            }
            TextButton(onClick = { menuOpen = false; startPrivate() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("menu-private")) {
                Glyph(R.drawable.gcai_glyph_private, palette.text, size = 20)
                Text("Private Chat", fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, color = palette.text, modifier = Modifier.padding(start = 10.dp))
            }
        }
    }
    val pinned = chats.filter { it.pinned }
    item(key = "pinned") { PanelHead("Pinned", "menu-pinned") { menuOpen = false; go(ConnectedChatActivity.Page.PINNED) } }
    items(pinned.take(4), key = { "p" + it.id }) { PanelChat(it, pin = true) }
    item(key = "recent") { PanelHead("Recent Chats", "menu-recent") { menuOpen = false; go(ConnectedChatActivity.Page.RECENT) } }
    val latest = chats.filter { !it.pinned }.take(20)
    items(latest, key = { it.id }) { PanelChat(it, pin = false) }
    if (chats.isEmpty()) item(key = "none") { PanelSaid(if (saveChats) "Your chats will be listed here." else "Saving chats is off.") }
}

@Composable
private fun ConnectedChatActivity.ProjectsPanel() = Column {
    PanelTitle("Projects") { GlyphButton(R.drawable.gcai_glyph_plus, "New project", "menu-new-project", tint = palette.text, size = 24) { menuOpen = false; leaving { startEditor(null) } } }
    val (top, others) = remember(projects, pins, pinLimit) { sortedProjects() }
    val rooms = top + others
    LazyColumn(Modifier.fillMaxSize().testTag("projects-panel")) {
        items(rooms, key = { it.id }) { project ->
            if (top.isNotEmpty() && project === top.first()) PanelLabel("Pinned")
            if (top.isNotEmpty() && others.isNotEmpty() && project === others.first()) PanelLabel("Recent", Modifier.padding(top = 12.dp))
            val inside = chats.count { it.project == project.id }
            PanelRow(project.name, if (inside == 0) "No chats yet" else chatsLabel(inside), "menu-project", here = page == ConnectedChatActivity.Page.PROJECT && viewed == project.id,
                end = if (project in top) R.drawable.gcai_glyph_pin else null, lead = { Emblem(project.glyph, project.color, 44.dp, Modifier.requiredSize(44.dp)) }) { menuOpen = false; leaving { afterInstructions { openProject(project.id) } } }
        }
        if (rooms.isEmpty()) item { PanelSaid("Give a topic its own chats, files and instructions.") }
        else item(key = "all") { PanelHead("All projects", "menu-projects") { menuOpen = false; go(ConnectedChatActivity.Page.PROJECTS) } }
    }
}

/** Opens the chat something was made or given in, at that message. */
private fun ConnectedChatActivity.openKept(kept: Kept) { menuOpen = false; openAtMessage(kept) }

@Composable
private fun ConnectedChatActivity.ArtifactsPanel() = Column {
    PanelTitle("Artifacts")
    val made = collected?.made
    LazyColumn(Modifier.fillMaxSize().testTag("artifacts-panel")) {
        items(made.orEmpty()) { one ->
            val page = one.made?.kind == Made.Kind.PAGE
            PanelRow(one.made?.title.orEmpty(), (if (page) "Web page, " else "Interactive, ") + whenSaid(one.chat.updatedAt), "artifact-row",
                lead = { Glyph(if (page) R.drawable.gcai_glyph_browser else R.drawable.gcai_glyph_interactive, palette.quiet, size = 24) }) { openKept(one) }
        }
        if (made != null && made.isEmpty()) item { PanelSaid("Interactive answers and web pages from your saved chats are kept here. Try asking for a calculator or a quiz.") }
    }
}

@Composable
private fun ConnectedChatActivity.FilesPanel() = Column {
    PanelTitle("Files") { GlyphButton(R.drawable.gcai_glyph_plus, "New document", "menu-new-document", tint = palette.text, size = 24) { menuOpen = false; newDocument() } }
    val held = collected
    val written = docs.documents.orEmpty()
    LazyColumn(Modifier.fillMaxSize().testTag("files-panel")) {
        items(written, key = { "d" + it.id }) { one ->
            PanelRow(one.title, "Document, " + whenSaid(one.updatedAt), "document-row", here = page == ConnectedChatActivity.Page.DOCUMENT && docs.id == one.id, lead = { Glyph(R.drawable.gcai_glyph_kind_doc, palette.quiet, size = 24) }) { menuOpen = false; openDocument(one) }
        }
        if (docs.unreadable > 0) item { PanelSaid(if (docs.unreadable == 1) "One document could not be read." else "${docs.unreadable} documents could not be read.") }
        items(held?.files.orEmpty()) { one ->
            val file = one.given ?: return@items
            PanelRow(file.name, "In " + one.chat.title, "file-row", lead = { Glyph(kindIcon(file.kind), palette.quiet, size = 24) }) { openKept(one) }
        }
        items(held?.papers.orEmpty()) { (project, file) ->
            PanelRow(file.name, "In " + project.name, "file-row", lead = { Glyph(kindIcon(file.kind), palette.quiet, size = 24) }) {
                menuOpen = false; leaving { afterInstructions { openProject(project.id, ConnectedChatActivity.Tab.FILES) } } }
        }
        if (held != null && held.files.isEmpty() && held.papers.isEmpty() && written.isEmpty()) item { PanelSaid("Write a document with +. Files you add to a chat or a project are listed here too, encrypted on this phone.") }
    }
}

@Composable
private fun ConnectedChatActivity.ImagesPanel() = Column {
    PanelTitle("Images")
    val held = collected?.images
    if (held != null && held.isEmpty()) PanelSaid("Photos you send in a chat are kept here, encrypted on this phone.")
    LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize().testTag("images-panel"), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        gridItems(held.orEmpty()) { one ->
            val picture = one.given ?: return@gridItems
            Box(Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClickLabel = "Open picture") { viewing = one.chat.id to picture; viewingFrom = one }.testTag("image-cell")) {
                Picture(one.chat.id, picture, Modifier.fillMaxWidth().aspectRatio(1f), large = false) }
        }
    }
}

@Composable
internal fun ConnectedChatActivity.MenuButton(tint: Color = palette.text) =
    GlyphButton(R.drawable.gcai_glyph_menu, "Open menu", "connected-menu", tint = tint, size = 26) {
        if (page == ConnectedChatActivity.Page.PROJECTS || page == ConnectedChatActivity.Page.PROJECT) panel = Panel.PROJECTS
        menuOpen = true }

/** A page reached from the sidebar: the menu button, one large name, then a plain list. */
@Composable
internal fun ConnectedChatActivity.ListPage(title: String, tag: String, action: @Composable () -> Unit = {}, content: LazyListScope.() -> Unit) {
    Column(Modifier.fillMaxSize().then(pageSides).statusBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            MenuButton(); Spacer(Modifier.weight(1f)); action()
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().widthIn(max = 720.dp).testTag(tag), contentPadding = PaddingValues(bottom = 20.dp)) {
            item(key = "title") {
                Text(title, style = titleLine(34), color = palette.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 10.dp).semantics { heading() })
            }
            content()
        }
        StatusLines(Modifier.navigationBarsPadding().padding(horizontal = 24.dp))
    }
}

@Composable
internal fun NewButton(label: String, tag: String, onClick: () -> Unit) = TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) {
    Glyph(R.drawable.gcai_glyph_plus, palette.action, size = 18)
    Text(label, style = MaterialTheme.typography.titleMedium, color = palette.action, modifier = Modifier.padding(start = 6.dp))
}

@Composable
private fun Said(text: String) = Text(text, style = MaterialTheme.typography.bodyLarge, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))

/** How many answers came from each level, and what they cost. The words carry it; the bar only shows the shape. */
@Composable
internal fun WeekBar(counts: IntArray, cost: Double, onClick: (() -> Unit)?) {
    val levels = SmartRouter.Level.entries.filter { counts[it.ordinal] > 0 }
    Column(Modifier.fillMaxWidth().then(pageSides).then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Open Smart Router", onClick = onClick))
        .padding(horizontal = 24.dp, vertical = 8.dp).testTag("week-bar")) {
        Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            levels.forEach { Box(Modifier.weight(counts[it.ordinal].toFloat()).fillMaxHeight().background(levelColor(it), RoundedCornerShape(2.dp))) }
        }
        Text(levels.joinToString(", ") { "${counts[it.ordinal]} ${it.label.lowercase()}" } + ". " + money(cost), style = MaterialTheme.typography.bodyMedium, color = palette.soft, modifier = Modifier.padding(top = 8.dp))
    }
}

internal fun money(cost: Double) = when {
    cost <= 0 -> "No cost reported."
    cost < 0.01 -> "Under one cent."
    else -> String.format(Locale.US, "$%.2f reported.", cost)
}

// ---------------------------------------------------------------- Lists

@Composable
internal fun ConnectedChatActivity.PinnedPage(rest: () -> Unit) = ListPage("Pinned", "pinned-page") {
    val kept = chats.filter { it.pinned }
    val words = prompts.filter { it.pinned }
    if (kept.isEmpty() && words.isEmpty()) item { Said("Pin a chat from its menu, or a prompt in the Prompt Library, to keep it here.") }
    items(kept, key = { it.id }) { ChatRow(it, ConnectedChatActivity.Page.PINNED, showProject = true, rest) }
    if (words.isNotEmpty()) item(key = "prompts") { PageTitle("Prompts", Modifier.padding(top = 18.dp, bottom = 4.dp), 22) }
    items(words, key = { it.uid }) { PromptRow(it, edit = false) }
}

@Composable
internal fun ConnectedChatActivity.RecentPage(rest: () -> Unit) = ListPage("Recent Chats", "recent-page",
    { GlyphButton(R.drawable.gcai_glyph_search, "Search chats and projects", "connected-search", tint = palette.text, size = 24) { openPage(ConnectedChatActivity.Page.SEARCH) } }) {
    if (chats.isEmpty()) item { Said(if (saveChats) "Your chats will be listed here, encrypted on this phone." else "Saving chats is off. You can turn it on in Settings.") }
    unsavedChat()?.let { open -> item(key = "open") { OpenChatRow(open) } }
    items(chats, key = { it.id }) { ChatRow(it, ConnectedChatActivity.Page.RECENT, showProject = true, rest) }
}

@Composable
internal fun ConnectedChatActivity.ProjectsPage(rest: () -> Unit) {
    val (top, others) = remember(projects, pins, pinLimit) { sortedProjects() }
    val rooms = top + others
    ListPage("Projects", "projects-page", { NewButton("New", "home-new-project") { rest(); startEditor(null) } }) {
        if (rooms.isEmpty()) item { Said("Give a topic its own color, chats, files and instructions.") }
        items(rooms, key = { it.id }) { project ->
            if (top.isNotEmpty() && project === top.first()) PageTitle("Pinned", Modifier.padding(bottom = 4.dp), 22)
            if (top.isNotEmpty() && others.isNotEmpty() && project === others.first()) PageTitle("Recent", Modifier.padding(top = 14.dp, bottom = 4.dp), 22)
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { rest(); openProject(project.id) }.testTag("home-project").padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Emblem(project.glyph, project.color, 60.dp)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(project.name, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val inside = chats.count { it.project == project.id }
                    Text(if (inside == 0) "No chats yet" else chatsLabel(inside), style = MaterialTheme.typography.bodyMedium, color = palette.soft)
                }
                if (project in top) Glyph(R.drawable.gcai_glyph_pin, palette.soft, Modifier.padding(start = 8.dp), size = 18)
            }
        }
    }
}

/** Says plainly what is not here yet. No control on this page pretends otherwise. */
@Composable
internal fun ConnectedChatActivity.AgentsPage() = ListPage("Agents", "agents-page") {
    item {
        Text("Agents are not here yet.", style = titleLine(22), color = palette.text, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        Said("Each one will have a name, a job and its own rules, and will keep working while your phone is off. It will ask before it sends, buys or changes anything.")
        Said("That needs a program on your home server, which does not exist yet. Until then, a project with instructions is the closest thing.")
    }
}
