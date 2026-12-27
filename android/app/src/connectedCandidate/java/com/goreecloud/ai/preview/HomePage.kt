package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** Where you left off, what you can make, what comes next, and your projects and chats. */
@Composable
internal fun ConnectedChatActivity.HomePage(rest: () -> Unit) {
    val p = palette
    val open = unsavedChat()
    val latest = if (open == null) chats.filter { !it.archived }.maxByOrNull { it.updatedAt } else null
    val project = projects?.firstOrNull { it.id == (latest?.project ?: chatProject) && (latest != null || open != null) }
    val list = rememberLazyListState()
    val first = open == null && latest == null
    val mark = project?.glyph ?: if (first) "sparkle" else "chatcircledots"
    val bar = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this) + 56.dp.toPx() }
    val rooms = remember(projects, pins, pinLimit) { sortedProjects().let { it.first + it.second } }
    LaunchedEffect(chats, projects) { collect() }
    // A task that was answered meanwhile brings its chat along.
    LaunchedEffect(Tasks.changes.intValue) { refreshTasks(); refreshChats() }
    Docked(dock = { Column { Arrived(); Composer("Ask anything", 0L, it, rest) } }) { room ->
        Column(Modifier.fillMaxSize()) {
            FieldBar(Modifier.behindName(mark, 200.dp, 40.dp, 10.dp, { list.firstVisibleItemIndex > 0 }) { list.firstVisibleItemScrollOffset.toFloat() }) {
                MenuButton(p.onField)
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Mark(30, onField = true) }
                GlyphButton(R.drawable.gcai_glyph_search, "Search chats and projects", "connected-search", tint = p.onField, size = 24) { openPage(ConnectedChatActivity.Page.SEARCH) }
                AccountButton()
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("connected-home"), state = list, contentPadding = PaddingValues(bottom = room.calculateBottomPadding() + 14.dp)) {
                item(key = "hero") {
                    Box(Modifier.fillMaxWidth().background(p.field).behindName(mark, 200.dp, 40.dp, 10.dp) { bar }.then(pageSides)) {
                        when {
                            open != null -> Hero(project?.name ?: "Open now", open, if (shown.phase == LocalTurnController.Phase.RUNNING) "A reply is being written." else history.exchanges().lastOrNull()?.let { Made.gist(it.reply) }.orEmpty()) {
                                rest(); page = ConnectedChatActivity.Page.CHAT }
                            latest != null -> Hero("Continue, " + (project?.name?.plus(", ") ?: "") + whenSaid(latest.updatedAt).let { if (it == "Yesterday") "yesterday" else it }, latest.title, collected?.words?.get(latest.id).orEmpty()) {
                                rest(); openChat(latest, ConnectedChatActivity.Page.HOME) }
                            else -> Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 22.dp)) {
                                Text("What would you like to do?", style = titleLine(26), color = p.onField, modifier = Modifier.semantics { heading() }.testTag("home-hero"))
                                Text("Ask below, or start with one of these.", style = heroWords, color = p.onFieldSoft, modifier = Modifier.padding(top = 5.dp))
                            }
                        }
                    }
                }
                if (chats.isNotEmpty() && hasAi()) item(key = "use") { Use(rest) }
                item(key = "make") { Make(rest) }
                item(key = "next") { Next(rest) }
                if (rooms.isNotEmpty()) item(key = "projects") {
                    Section("Projects")
                    LazyRow(contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.padding(top = 2.dp).testTag("home-projects")) {
                        items(rooms, key = { it.id }) { one ->
                            Column(Modifier.width(88.dp).clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button) { rest(); openProject(one.id) }.testTag("home-room").padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Emblem(one.glyph, one.color, 60.dp)
                                Text(one.name, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 4.dp))
                            }
                        }
                    }
                }
                val again = chats.filter { !it.archived && it.id != latest?.id && (open == null || it.id != chatId) }.sortedByDescending { it.updatedAt }.take(4)
                if (again.isNotEmpty()) item(key = "again") { Section("Recent") }
                items(again, key = { it.id }) { Box(pageSides) { ChatRow(it, ConnectedChatActivity.Page.HOME, showProject = true, rest, words = collected?.words?.get(it.id).orEmpty(), icon = chatIcon(it)) } }
                val made = collected?.made.orEmpty().take(10)
                if (made.isNotEmpty()) item(key = "made") {
                    Section("Made for you")
                    LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(top = 4.dp)) {
                        items(made) { one -> MadeThing(one) { rest(); openAtMessage(one) } }
                    }
                }
                if (first) item(key = "empty") { FirstDay(rest) }
                if (unreadableChats > 0) item(key = "unreadable") {
                    Notice("$unreadableChats saved chat file(s) cannot be read on this phone. They were left unchanged.", pageSides.padding(horizontal = 24.dp))
                }
            }
        }
    }
}

private val heroWords = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)

/** The conversation you were last in. All of it can be tapped, and the bright arrow says so. */
@Composable
private fun Hero(where: String, title: String, words: String, onContinue: () -> Unit) {
    val p = palette
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Continue", onClick = onContinue).testTag("home-continue").padding(start = 24.dp, end = 20.dp, top = 6.dp, bottom = 22.dp)) {
        Text(where, style = heroWords, color = p.onFieldSoft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("home-line"))
        Text(HomePlan.headline(title), style = titleLine(26), color = p.onField, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp, end = 16.dp).semantics { heading() }.testTag("home-hero"))
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(words, style = heroWords, color = p.onFieldSoft, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 16.dp).testTag("home-words"))
            // The one bright spot on the page: where to go on.
            Box(Modifier.size(52.dp).background(p.fieldAccent, CircleShape), contentAlignment = Alignment.Center) { Glyph(R.drawable.gcai_glyph_forward, p.field, size = 24) }
        }
    }
}

/** What today cost and how much was answered, on one line. Tapping it opens the limit. */
@Composable
private fun ConnectedChatActivity.Use(rest: () -> Unit) {
    val p = palette
    val week = remember(routeLog) { (System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000).let { SmartRouter.counts(routeLog, it).sum() + SmartRouter.atHome(routeLog, it) } }
    val limit = dayLimit / 100.0
    Column(Modifier.then(pageSides).testTag("home-facts")) {
        FlowRow(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (own() || mixed()) "Who answers" else "Change the limit") { rest(); if (own() || mixed()) choosingMode = true else openPage(ConnectedChatActivity.Page.MODEL) }
            .testTag("home-spent").heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (own()) Glyph(R.drawable.gcai_glyph_server, p.quiet, Modifier.padding(end = 10.dp), size = 20)
                else if (limit > 0) Box(Modifier.padding(end = 10.dp).size(40.dp, 6.dp).background(p.glass.track, CircleShape)) {
                    val share = (spentToday() / limit).toFloat().coerceIn(0f, 1f)
                    if (share > 0) Box(Modifier.fillMaxHeight().fillMaxWidth(share.coerceAtLeast(0.15f)).background(if (share >= 1f) p.danger else p.quiet, CircleShape))
                }
                Text(buildAnnotatedString {
                    if (own()) append("Your server, no cost") else {
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = p.text)) { append(dollars(spentToday())) }
                        append(if (limit > 0) " of " + dollars(limit) + " today" else " spent today")
                    }
                }, style = rowDetail, color = p.soft)
            }
            if (week > 0) Text("%,d".format(week) + if (week == 1) " answer this week" else " answers this week", style = rowDetail, color = p.soft, modifier = Modifier.testTag("home-answers"))
        }
        HorizontalDivider(color = p.line)
    }
}

/** What this app can make. Each one only prepares it. Nothing is sent. */
@Composable
private fun ConnectedChatActivity.Make(rest: () -> Unit) {
    Section("Make something")
    Row(Modifier.fillMaxWidth().then(pageSides).padding(horizontal = 10.dp).padding(top = 2.dp).testTag("home-make")) {
        MakeItem(R.drawable.gcai_glyph_browser, "Website", "make-website") { rest(); newChat { prompt = "Build a website for "; focusComposer = true } }
        // A person's own server writes words only.
        if (canDraw()) MakeItem(R.drawable.gcai_glyph_paint, "Picture", "make-picture") { rest(); newChat { wantImage = true; prompt = "Draw "; focusComposer = true } }
        MakeItem(R.drawable.gcai_glyph_pages, "Document", "make-document") { rest(); newDocument() }
        MakeItem(R.drawable.gcai_glyph_wave, "Talk", "make-talk") { rest(); if (hasAi()) startTalk(0L) else openPage(ConnectedChatActivity.Page.AI) }
        MakeItem(R.drawable.gcai_glyph_clock, "Task", "make-task") { rest(); editTask(TaskEdit(null)) }
    }
}

@Composable
private fun RowScope.MakeItem(icon: Int, label: String, tag: String, onClick: () -> Unit) {
    val p = palette
    Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = onClick).testTag(tag).padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(62.dp).diamond(p.raised, 0.12f), contentAlignment = Alignment.Center) { Glyph(icon, p.quiet, size = 27) }
        Text(label, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
    }
}

/** Answers to read, what went wrong, what comes next, and what is worth doing. Without any of them, this part is not there. */
@Composable
private fun ConnectedChatActivity.Next(rest: () -> Unit) {
    val plan = remember(tasks, chats, openedChats) { HomePlan.next(tasks.orEmpty(), readTimes(), chats.mapTo(HashSet()) { it.id }, System.currentTimeMillis(), Tasks.zone()) }
    val days = daysSinceBackup()
    val server = Accounts.list(this).find(account).home == AccountList.Home.SERVER
    // The server has everything, so a copy of one's own is a choice and no longer a duty.
    val back = !server && chats.isNotEmpty() && (days == null || days >= 30)
    val told = if (server) Keeping.of(applicationContext) else null
    // A short break is nothing to talk about.
    val stuck = told?.trouble?.takeIf { it != AccountSync.Result.LATER && it != AccountSync.Result.SIGN_IN || told.waits > 0 || System.currentTimeMillis() - told.savedAt > 600_000 }
    val limit = overDayLimit() && !own()
    if (plan.isEmpty() && !back && !limit && stuck == null) return
    Section("Next")
    Column(pageSides.testTag("home-next")) {
        if (stuck != null) NextLine(R.drawable.gcai_glyph_server, if (stuck == AccountSync.Result.LATER) "No connection to your server" else keptLine(told!!).first,
            if (stuck == AccountSync.Result.ASK_FIRST) "Say whether that was meant" else if (told!!.waits == 0) "Everything here is saved there" else (if (told.waits == 1) "1 change waits" else "${told.waits} changes wait") + " on this phone and ${if (told.waits == 1) "is" else "are"} saved as soon as it is possible",
            "home-server", problem = stuck != AccountSync.Result.LATER) { rest(); if (stuck == AccountSync.Result.ASK_FIRST) askingGone = true else openPage(ConnectedChatActivity.Page.ACCOUNT) }
        if (limit) NextLine(R.drawable.gcai_glyph_cost, "Daily limit reached", "The router now uses low-cost models only", "home-limit", action = "Change") { rest(); openPage(ConnectedChatActivity.Page.MODEL) }
        plan.forEach { one ->
            when (one.kind) {
                HomePlan.Kind.READY -> NextLine(R.drawable.gcai_glyph_checkbox, one.task.title, "Ready to read", "home-ready", side = whenSaid(one.at)) {
                    rest(); chats.firstOrNull { it.id == one.task.results.first().chat }?.let { openChat(it, ConnectedChatActivity.Page.HOME) } }
                HomePlan.Kind.PROBLEM -> NextLine(R.drawable.gcai_glyph_info, one.task.title, one.task.results.first().state.said, "home-problem", problem = true, side = whenSaid(one.at)) { rest(); editTask(TaskEdit(one.task)) }
                else -> NextLine(R.drawable.gcai_glyph_clock, one.task.title, "Runs by itself", "home-coming", side = soon(one.at)) { rest(); editTask(TaskEdit(one.task)) }
            }
        }
        if (back) NextLine(R.drawable.gcai_glyph_download, "Back up your chats", if (days == null) "Nothing is backed up yet" else "The last backup is $days days old", "home-back-up", action = "Back up") { rest(); offerBackup() }
    }
}

@Composable
private fun NextLine(icon: Int, title: String, detail: String, tag: String, side: String = "", action: String = "", problem: Boolean = false, onClick: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).testTag(tag).heightIn(min = 58.dp).padding(horizontal = 24.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, if (problem) p.danger else p.quiet, size = 24)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(title, style = rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = rowDetail, color = if (problem) p.danger else p.soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (action.isNotEmpty()) Box(Modifier.heightIn(min = 40.dp).background(p.action, CircleShape).padding(horizontal = 16.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
            Text(action, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = p.onAction, maxLines = 1) }
        else if (side.isNotEmpty()) Text(side, style = rowDetail, color = p.soft, maxLines = 1, modifier = Modifier.align(Alignment.Top).padding(top = 3.dp))
    }
}

/** A time today, otherwise the day. */
@Composable
private fun soon(at: Long): String {
    val day = java.time.Instant.ofEpochMilli(at).atZone(Tasks.zone()).toLocalDate()
    return when (java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.now(Tasks.zone()), day)) {
        0L -> android.text.format.DateFormat.getTimeFormat(androidx.compose.ui.platform.LocalContext.current).format(java.util.Date(at))
        1L -> "Tomorrow"
        else -> day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.US)
    }
}

/** What a chat was mostly about: a page or a tool, a picture, or words. */
private fun ConnectedChatActivity.chatIcon(chat: ChatLibrary.Summary): Int {
    val made = collected?.made?.firstOrNull { it.chat.id == chat.id }?.made
    return when {
        made?.kind == Made.Kind.PAGE -> R.drawable.gcai_glyph_browser
        made != null -> R.drawable.gcai_glyph_interactive
        collected?.words?.get(chat.id) == ImageCall.SAID -> R.drawable.gcai_glyph_paint
        else -> R.drawable.gcai_glyph_chat
    }
}

/** Before the first chat: three prompts to begin with, and the way back for someone who has a backup. */
@Composable
private fun ConnectedChatActivity.FirstDay(rest: () -> Unit) {
    val starters = (prompts.filter { it.pinned } + prompts.filter { !it.pinned }).take(3)
    if (starters.isNotEmpty()) Section("Try a prompt")
    Column(pageSides) {
        starters.forEach { one -> NextLine(R.drawable.gcai_glyph_prompts, one.title, one.words.replace('\n', ' '), "home-prompt") { rest(); usePrompt(one) } }
        if (!saveChats) Notice("Saving chats is off. You can turn it on in Settings.", Modifier.padding(horizontal = 24.dp))
        NextLine(R.drawable.gcai_glyph_upload, "Restore from a backup", "Bring back your chats and projects", "connected-restore-hint") { rest(); openPage(ConnectedChatActivity.Page.SETTINGS) }
    }
}

@Composable
private fun MadeThing(one: Kept, onClick: () -> Unit) {
    val p = palette
    val page = one.made?.kind == Made.Kind.PAGE
    Column(Modifier.width(128.dp).clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button, onClick = onClick).testTag("home-made")) {
        Box(Modifier.fillMaxWidth().height(88.dp).background(p.raised, RoundedCornerShape(18.dp)), contentAlignment = Alignment.Center) {
            Glyph(if (page) R.drawable.gcai_glyph_browser else R.drawable.gcai_glyph_interactive, p.quiet, size = 36) }
        Text(one.made?.title.orEmpty(), fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 7.dp, bottom = 4.dp, start = 2.dp, end = 2.dp))
    }
}

@Composable
private fun Section(text: String) = PageTitle(text, Modifier.then(pageSides).padding(top = 18.dp, bottom = 4.dp), 20)

/** One picture, as large as the screen allows. Pinch to look closer. */
@Composable
internal fun ConnectedChatActivity.Viewer() {
    val (chat, picture) = viewing ?: return
    val from = viewingFrom
    fun close() { viewing = null; viewingFrom = null }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var scale by remember(picture.id) { mutableFloatStateOf(1f) }
        var moved by remember(picture.id) { mutableStateOf(Offset.Zero) }
        Box(Modifier.fillMaxSize().background(Color.Black).semantics { testTagsAsResourceId = true }.testTag("picture-viewer")) {
            if (picture.isVideo) VideoScreen(chat, picture, Modifier.fillMaxSize())
            else Picture(chat, picture, Modifier.fillMaxSize().pointerInput(picture.id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    val reach = Offset(size.width * (scale - 1) / 2, size.height * (scale - 1) / 2)
                    moved = (moved + pan * scale).let { Offset(it.x.coerceIn(-reach.x, reach.x), it.y.coerceIn(-reach.y, reach.y)) }
                }
            }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = moved.x; translationY = moved.y }, large = true, fit = true)
            Row(Modifier.fillMaxWidth().background(Color(0x99000000)).safeDrawingPadding().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphButton(R.drawable.gcai_glyph_close, if (picture.isVideo) "Close video" else "Close picture", "viewer-close", tint = Color.White, size = 24, onClick = ::close)
                Text(picture.name, style = rowTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                GlyphButton(R.drawable.gcai_glyph_download, if (picture.isVideo) "Save video" else "Save picture", "viewer-save", tint = Color.White, size = 24) { exportPicture(chat, picture) }
                if (!picture.isVideo && (from == null || from.chat.id == chatId)) GlyphButton(R.drawable.gcai_glyph_paint, "Change this picture", "viewer-change", tint = Color.White, size = 24) { changePicture(picture) }
                if (from != null) TextButton(onClick = { close(); menuOpen = false; openAtMessage(from) }, modifier = Modifier.testTag("viewer-open-chat")) { Text("Open chat", color = Color.White) }
            }
        }
    }
}
