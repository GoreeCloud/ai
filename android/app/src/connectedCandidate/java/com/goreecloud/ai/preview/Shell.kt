package com.goreecloud.ai.preview

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle as DayStyle
import java.util.Locale
import kotlinx.coroutines.flow.drop

private val Night = Color(0xFF172033)
private val NightRow = Color(0xFF25304A)
private val NightSoft = Color(0xFFC3CCDD)
private val Aqua = Color(0xFF75E8DD)
private val Amber = Color(0xFFF2AE2E)

/** The colors of the three model levels, the same everywhere they appear. */
@Composable
internal fun levelColor(level: SmartRouter.Level) = when (level) {
    SmartRouter.Level.LOW -> if (palette.canvas == Color.White) Color(0xFF0B5C7A) else Color(0xFF5CC3E6)
    SmartRouter.Level.MIDDLE -> if (palette.canvas == Color.White) Color(0xFF4FB79B) else Color(0xFF7ADBC0)
    SmartRouter.Level.STRONG -> Amber
}

/** The sidebar. It slides over any page that shows the menu button. */
@Composable
internal fun ConnectedChatActivity.WithMenu(enabled: Boolean, rest: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberDrawerState(DrawerValue.Closed)
    val moves = remember { motionAllowed(applicationContext) }
    LaunchedEffect(menuOpen) {
        if (menuOpen) rest()
        val wanted = if (menuOpen) DrawerValue.Open else DrawerValue.Closed
        if (state.targetValue != wanted || state.currentValue != wanted) when {
            !moves -> state.snapTo(wanted)
            menuOpen -> state.open()
            else -> state.close()
        }
    }
    LaunchedEffect(state) { snapshotFlow { state.currentValue }.drop(1).collect { menuOpen = it == DrawerValue.Open } }
    ModalNavigationDrawer(drawerState = state, gesturesEnabled = enabled || menuOpen, scrimColor = Color(0x990A101D), drawerContent = { Sidebar() }) { content() }
}

@Composable
private fun ConnectedChatActivity.Sidebar() {
    Column(Modifier.width(318.dp).fillMaxHeight().clip(RoundedCornerShape(topEnd = 32.dp, bottomEnd = 32.dp)).background(Night)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
        .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 8.dp).semantics { paneTitle = "Menu" }) {
      Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Mark(38, onField = true)
            Text("GoreeCloud AI", style = titleLine(21).copy(fontWeight = FontWeight.SemiBold), color = Color.White, modifier = Modifier.padding(start = 12.dp))
        }
        MenuItem("Home", R.drawable.gcai_glyph_house, "home", on = page == ConnectedChatActivity.Page.HOME) { go(ConnectedChatActivity.Page.HOME) }
        MenuItem("Private Chat", R.drawable.gcai_glyph_private, "private", on = page == ConnectedChatActivity.Page.CHAT && privateChat) { startPrivate() }
        MenuItem("New Chat", R.drawable.gcai_glyph_compose, "new-chat") { newChat() }
        Spacer(Modifier.height(10.dp))
        val pinned = chats.count { it.pinned } + prompts.count { it.pinned }
        MenuItem("Pinned", R.drawable.gcai_glyph_pinned, "pinned", number(pinned), on = page == ConnectedChatActivity.Page.PINNED) { go(ConnectedChatActivity.Page.PINNED) }
        MenuItem("Projects", R.drawable.gcai_glyph_folders, "projects", number(projects.orEmpty().size), on = page == ConnectedChatActivity.Page.PROJECTS) { go(ConnectedChatActivity.Page.PROJECTS) }
        MenuItem("Agents", R.drawable.gcai_glyph_agents, "agents", "Not yet", on = page == ConnectedChatActivity.Page.AGENTS) { go(ConnectedChatActivity.Page.AGENTS) }
        MenuItem("Recent Chats", R.drawable.gcai_glyph_recent, "recent", number(chats.size), on = page == ConnectedChatActivity.Page.RECENT) { go(ConnectedChatActivity.Page.RECENT) }
        Spacer(Modifier.height(10.dp))
        MenuItem("Plugins", R.drawable.gcai_glyph_plugins, "plugins", on = page == ConnectedChatActivity.Page.PLUGINS) { go(ConnectedChatActivity.Page.PLUGINS) }
        MenuItem("Prompt Library", R.drawable.gcai_glyph_prompts, "prompts", on = page == ConnectedChatActivity.Page.PROMPTS) { go(ConnectedChatActivity.Page.PROMPTS) }
        MenuItem("Settings", R.drawable.gcai_glyph_settings, "settings", on = page == ConnectedChatActivity.Page.SETTINGS) { go(ConnectedChatActivity.Page.SETTINGS) }
      }
        Row(Modifier.fillMaxWidth().clip(CircleShape).clickable(role = Role.Button) { menuOpen = false; openPage(ConnectedChatActivity.Page.MODEL) }
            .heightIn(min = 52.dp).padding(horizontal = 18.dp).testTag("menu-router"), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.gcai_glyph_router, Aqua, size = 22)
            Text(if (automatic) "Smart Router is on" else "Using one exact model", style = MaterialTheme.typography.bodyMedium, color = NightSoft, modifier = Modifier.padding(start = 14.dp))
        }
    }
}

private fun number(count: Int) = if (count == 0) "" else count.toString()

@Composable
private fun ConnectedChatActivity.MenuItem(label: String, icon: Int, tag: String, note: String = "", on: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(if (on) NightRow else Color.Transparent)
        .clickable(role = Role.Button) { menuOpen = false; onClick() }.semantics { selected = on }.heightIn(min = 50.dp).padding(horizontal = 18.dp).testTag("menu-$tag"),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (on && icon == R.drawable.gcai_glyph_house) R.drawable.gcai_glyph_home_on else icon, if (on) Aqua else NightSoft, size = 24)
        Text(label, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium, color = if (on) Aqua else Color.White,
            modifier = Modifier.weight(1f).padding(start = 18.dp))
        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFA9B5CB))
    }
}

@Composable
internal fun ConnectedChatActivity.MenuButton(tint: Color = palette.text) =
    GlyphButton(R.drawable.gcai_glyph_menu, "Open menu", "connected-menu", tint = tint, size = 26) { menuOpen = true }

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

// ---------------------------------------------------------------- Home

private fun dayOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()

/** What today looks like, what needs attention, where to pick up, and how the models were used. */
@Composable
internal fun ConnectedChatActivity.HomePage(rest: () -> Unit) {
    val p = palette
    val today = remember(chats) { chats.filter { dayOf(it.updatedAt) == LocalDate.now() }.sortedBy { it.updatedAt } }
    val open = unsavedChat()
    val week = remember(routeLog) { System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000 }
    val counts = remember(routeLog) { SmartRouter.counts(routeLog, week) }
    Column(Modifier.fillMaxSize().imePadding()) {
        FieldBar {
            MenuButton(p.onField)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Mark(30, onField = true) }
            GlyphButton(R.drawable.gcai_glyph_search, "Search chats and projects", "connected-search", tint = p.onField, size = 24) { openPage(ConnectedChatActivity.Page.SEARCH) }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("connected-home"), contentPadding = PaddingValues(bottom = 14.dp)) {
            item(key = "today") {
                Column(Modifier.fillMaxWidth().background(p.field).then(pageSides).padding(bottom = 16.dp)) {
                    Text(LocalDate.now().dayOfWeek.getDisplayName(DayStyle.FULL, LocalConfiguration.current.locales[0]), style = titleLine(34), color = p.onField,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp).semantics { heading() }.testTag("home-day"))
                    Text(todayLine(today, open != null), style = MaterialTheme.typography.bodyLarge, color = p.onFieldSoft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp).testTag("home-line"))
                    DayLine(today, rest)
                }
            }
            val backup = backupLine()
            if (backup != null || overDayLimit()) item(key = "needs") {
                Section("Needs you")
                if (backup != null) Need(R.drawable.gcai_glyph_download, "Back up your chats", backup, "Back up", "home-back-up") { rest(); offerBackup() }
                if (overDayLimit()) Need(R.drawable.gcai_glyph_cost, "Daily limit reached", "The router now uses low-cost models only.", "Change", "home-limit") { rest(); openPage(ConnectedChatActivity.Page.MODEL) }
            }
            val again = chats.filter { open == null || it.id != chatId }.take(3)
            if (open != null || again.isNotEmpty()) item(key = "again") { Section("Pick up again") }
            if (open != null) item(key = "open") { OpenChatRow(open) }
            items(again, key = { it.id }) { Box(pageSides) { ChatRow(it, ConnectedChatActivity.Page.HOME, showProject = true, rest) } }
            if (chats.isEmpty() && open == null) item(key = "empty") { FirstSteps() }
            val starters = prompts.filter { it.pinned }
            if (starters.isNotEmpty()) item(key = "prompts") {
                Section("Start from a prompt")
                LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                    items(starters, key = { it.uid }) { prompt ->
                        Text(prompt.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1,
                            modifier = Modifier.clip(CircleShape).background(p.raised).clickable(role = Role.Button) { rest(); usePrompt(prompt) }
                                .padding(horizontal = 20.dp, vertical = 13.dp).testTag("home-prompt"))
                    }
                }
            }
            if (counts.sum() > 0) item(key = "week") {
                Section("This week")
                WeekBar(counts, SmartRouter.spent(routeLog, week)) { rest(); openPage(ConnectedChatActivity.Page.MODEL) }
            }
            if (unreadableChats > 0) item(key = "unreadable") {
                Notice("$unreadableChats saved chat file(s) cannot be read on this phone. They were left unchanged.", pageSides.padding(horizontal = 24.dp))
            }
        }
        StatusLines(pageSides.padding(horizontal = 24.dp))
        Composer("Ask anything", 0L, rest)
    }
}

@Composable
private fun ConnectedChatActivity.todayLine(today: List<ChatLibrary.Summary>, unsaved: Boolean): String {
    if (shown.phase == LocalTurnController.Phase.RUNNING) return "A reply is being written."
    val latest = today.lastOrNull()
    val before = chats.maxByOrNull { it.updatedAt }
    return when {
        latest != null -> (if (today.size == 1) "One chat today, at " else "${today.size} chats today. The last was at ") + whenSaid(latest.updatedAt) + "."
        unsaved -> "One chat is open and not saved."
        before != null -> whenSaid(before.updatedAt).let { "Nothing yet today. Your last chat was " + (if (it == "Yesterday") "yesterday" else "on $it") + "." }
        else -> "Ask anything below. Your day fills in as you go."
    }
}

/** Today from morning to midnight, with each chat at the time it was last used and a mark for now. */
@Composable
private fun ConnectedChatActivity.DayLine(today: List<ChatLibrary.Summary>, rest: () -> Unit) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    fun hour(time: Long) = Instant.ofEpochMilli(time).atZone(zone).toLocalTime().let { it.hour + it.minute / 60f }
    val now = remember(today, page) { LocalTime.now().let { it.hour + it.minute / 60f } }
    val latest = today.takeLast(6)
    val start = if (minOf(now, latest.minOfOrNull { hour(it.updatedAt) } ?: 24f) < 6f) 0f else 6f
    val clock = remember { DateFormat.is24HourFormat(context) }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp).height(88.dp)) {
        val wide = maxWidth
        fun at(hour: Float): Dp = wide * ((hour - start) / (24f - start))
        val half = 24.dp
        val spots = remember(latest, wide, start) {
            val x = latest.map { at(hour(it.updatedAt)).coerceIn(half, wide - half) }.toMutableList()
            for (i in x.size - 2 downTo 0) x[i] = minOf(x[i], x[i + 1] - 50.dp)
            for (i in x.indices) x[i] = maxOf(x[i], half + 50.dp * i)
            x
        }
        Box(Modifier.offset(y = 27.dp).fillMaxWidth().height(2.dp).background(Color(0xFF3A4763), CircleShape))
        Box(Modifier.offset(y = 26.dp).width(at(now)).height(4.dp).background(Aqua, CircleShape))
        // Behind the chats, so it never hides one.
        Box(Modifier.offset(x = at(now).coerceAtMost(wide - 4.dp)).width(4.dp).height(56.dp).background(Color.White, CircleShape))
        latest.forEachIndexed { i, chat ->
            val project = projects?.firstOrNull { it.id == chat.project }
            val said = chat.title + ", " + whenSaid(chat.updatedAt)
            Box(Modifier.offset(x = spots[i] - half, y = 4.dp).size(48.dp).clip(CircleShape).clickable(role = Role.Button) { rest(); openChat(chat, ConnectedChatActivity.Page.HOME) }
                .semantics { contentDescription = said }.testTag("home-today")) {
                if (project != null) Emblem(project.glyph, project.color, 48.dp, on = palette.field) else Emblem("chatcircledots", "#5F6B7E", 48.dp, on = palette.field)
            }
        }
        listOf(6f to (if (clock) "06:00" else "6 AM"), 12f to (if (clock) "12:00" else "Noon"), 18f to (if (clock) "18:00" else "6 PM")).forEach { (hour, label) ->
            Text(label, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFA9B5CB), textAlign = if (hour == start) TextAlign.Start else TextAlign.Center, maxLines = 1,
                modifier = Modifier.offset(x = if (hour == start) 0.dp else at(hour) - 32.dp, y = 64.dp).width(64.dp).clearAndSetSemantics { })
        }
    }
}

@Composable
private fun Section(text: String) = PageTitle(text, Modifier.then(pageSides).padding(top = 20.dp, bottom = 4.dp), 22)

@Composable
private fun Need(icon: Int, title: String, detail: String, action: String, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().then(pageSides).padding(start = 24.dp, end = 20.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { Glyph(icon, palette.soft, size = 26) }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = rowTitle, color = palette.text)
            Text(detail, style = rowDetail, color = palette.soft)
        }
        Button(onClick = onClick, colors = quietButton(), modifier = Modifier.heightIn(min = 48.dp).testTag(tag)) { Text(action) }
    }
}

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
    val rooms = remember(projects) { projects.orEmpty().sortedByDescending { lastOpened(it.id) } }
    ListPage("Projects", "projects-page", { NewButton("New", "home-new-project") { rest(); startEditor(null) } }) {
        if (rooms.isEmpty()) item { Said("Give a topic its own color, chats, files and instructions.") }
        items(rooms, key = { it.id }) { project ->
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { rest(); openProject(project.id) }.testTag("home-project").padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Emblem(project.glyph, project.color, 60.dp)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(project.name, fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, color = palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val inside = chats.count { it.project == project.id }
                    Text(if (inside == 0) "No chats yet" else chatsLabel(inside), style = MaterialTheme.typography.bodyMedium, color = palette.soft)
                }
            }
        }
    }
}

/** Says plainly what is not here yet. No control on this page pretends otherwise. */
@Composable
internal fun ConnectedChatActivity.AgentsPage() = ListPage("Agents", "agents-page") {
    item {
        Row(Modifier.padding(start = 20.dp, top = 6.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            Emblem("binoculars", "#F2AE2E", 60.dp); Emblem("plant", "#1E6B4A", 60.dp); Emblem("chartbar", "#0B5C7A", 60.dp); Emblem("envelopesimple", "#C23A6B", 60.dp)
        }
        Text("Agents are not here yet.", style = titleLine(22), color = palette.text, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
        Said("Each one will have a name, a job and its own rules, and will keep working while your phone is off. It will ask before it sends, buys or changes anything.")
        Said("That needs a program on your home server, which does not exist yet. Until then, a project with instructions is the closest thing.")
    }
}

@Composable
internal fun ConnectedChatActivity.PluginsPage() = ListPage("Plugins", "plugins-page") {
    item {
        Said("What this app can connect to.")
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { openWorkspace() }.testTag("connected-open-workspace").padding(horizontal = 24.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { Glyph(R.drawable.gcai_glyph_tools, palette.action, size = 28) }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text("Tool servers and drafts", style = rowTitle, color = palette.text)
                Text("Add an MCP server and see which tools it offers. Chats cannot use them yet.", style = rowDetail, color = palette.soft)
            }
            Glyph(R.drawable.gcai_glyph_chevron, palette.soft, size = 18)
        }
        Said("Plugins that can act, such as calendar and email, come after agents and their rules.")
    }
}
