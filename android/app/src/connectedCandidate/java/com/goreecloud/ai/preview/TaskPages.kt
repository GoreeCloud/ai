package com.goreecloud.ai.preview

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DayStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

/** What is being written on the task page. [old] is null for a new one. */
internal class TaskEdit(val old: TaskStore.Task?, title: String = old?.title ?: "", words: String = old?.words ?: "", first: Schedule = old?.schedule ?: Schedule(Schedule.Repeat.DAILY, 0, 0, null, LocalTime.of(9, 0))) {
    var title by mutableStateOf(title)
    var words by mutableStateOf(words)
    var repeat by mutableStateOf(first.repeat)
    var days by mutableIntStateOf(if (first.repeat == Schedule.Repeat.WEEKLY) first.days else 1 shl LocalDate.now().dayOfWeek.value - 1)
    var day by mutableIntStateOf(if (first.repeat == Schedule.Repeat.MONTHLY) first.day else 1)
    var date by mutableStateOf<LocalDate>(first.date ?: LocalDate.now().plusDays(1))
    var time by mutableStateOf<LocalTime>(first.time)
    var project by mutableLongStateOf(old?.project ?: 0L)
    var fresh by mutableStateOf(old?.fresh ?: false)
    var tell by mutableStateOf(old?.tell ?: true)
    /** Tool accounts it may use, and which it could use when this was opened. */
    var tools by mutableStateOf<Set<Long>>(emptySet())
    private var before: Set<Long> = emptySet()
    fun may(chosen: Set<Long>) { before = chosen; tools = chosen }
    /** Null when no day is chosen. */
    fun schedule(): Schedule? = try { Schedule(repeat, if (repeat == Schedule.Repeat.WEEKLY) days else 0, if (repeat == Schedule.Repeat.MONTHLY) day else 0, if (repeat == Schedule.Repeat.ONCE) date else null, time) } catch (_: IllegalArgumentException) { null }
    fun changed() = old == null || title.trim() != old.title || words != old.words || schedule() != old.schedule || project != old.project || fresh != old.fresh || tell != old.tell || tools != before
    /** What still has to be filled in, or null. */
    fun missing(): String? = when {
        words.isBlank() -> "Write what should be asked."
        schedule() == null -> "Choose at least one day."
        schedule()?.after(Instant.now(), Tasks.zone()) == null -> "Choose a time that is still to come."
        else -> null
    }
}

/** The tool accounts that this task may use. Only what is always allowed, because nobody can say yes while the person is away. */
@Composable
private fun ConnectedChatActivity.MayUse(edit: TaskEdit) {
    LaunchedEffect(Unit) { if (shelf.servers == null) shelf.load() }
    val all = shelf.servers.orEmpty().filter { it.server.on && shelf.uses(it, edit.project) }
    if (all.isEmpty()) return
    PageTitle("May use", Modifier.padding(top = 18.dp, bottom = 2.dp), 22)
    all.forEach { one ->
        val always = one.server.tools.count { it.permission == McpTool.Permission.ALWAYS && !it.changed }
        val name = one.service?.let { it.label + if (it.own || one.account == it.label) "" else ", " + one.account } ?: one.place.label
        FactRow(Modifier.testTag("task-tool"), one.service?.icon ?: R.drawable.gcai_glyph_server, name, if (always == 0) "No tool is always allowed yet" else if (always == 1) "1 tool that you always allow" else "$always tools that you always allow") {
            Switch(one.place.id in edit.tools, { on -> edit.tools = if (on) edit.tools + one.place.id else edit.tools - one.place.id }, enabled = always > 0 || one.place.id in edit.tools, modifier = Modifier.testTag("task-tool-on").semantics { contentDescription = "May use $name" }) }
    }
    Text("Nobody can say yes while you are away. So a task uses only tools that you always allow." + if (own()) " Your own server answers without tools." else "", style = rowDetail, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp))
}

private val EXAMPLES = listOf(
    Triple("Dinner ideas for the week", "Plan five simple dinners for a family of four. End with one shopping list, sorted by store section.", Schedule(Schedule.Repeat.WEEKLY, 64, 0, null, LocalTime.of(9, 0))),
    Triple("Science fact for the kids", "Tell one surprising science fact that a ten-year-old would enjoy, and one question to talk about at dinner.", Schedule(Schedule.Repeat.DAILY, 0, 0, null, LocalTime.of(16, 0))),
    Triple("Home care this month", "List the home and garden jobs that make sense this month. Start with the ones that prevent damage.", Schedule(Schedule.Repeat.MONTHLY, 0, 1, null, LocalTime.of(9, 0))))

@Composable
private fun wholeDay() = DateFormat.is24HourFormat(LocalContext.current)

/** "today", a weekday this week, then a date. */
private fun dayName(on: LocalDate): String {
    val ahead = ChronoUnit.DAYS.between(LocalDate.now(), on)
    return when {
        ahead == 0L -> "today"
        ahead == 1L -> "tomorrow"
        ahead == -1L -> "yesterday"
        ahead in -6..6 -> on.dayOfWeek.getDisplayName(DayStyle.FULL, Locale.US)
        else -> on.format(DateTimeFormatter.ofPattern(if (on.year == LocalDate.now().year) "MMMM d" else "MMMM d, yyyy", Locale.US))
    }
}
private fun date(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(Tasks.zone()).toLocalDate()

@Composable
private fun clock(at: Long): String = DateFormat.getTimeFormat(LocalContext.current).format(java.util.Date(at))

private fun cents(cost: Double) = when {
    cost <= 0 -> ""
    cost < 0.01 -> ", less than 1 cent"
    cost < 0.995 -> ", about " + Math.round(cost * 100).let { if (it == 1L) "1 cent" else "$it cents" }
    else -> String.format(Locale.US, ", $%.2f", cost)
}

@Composable
internal fun ConnectedChatActivity.ScheduledPage(rest: () -> Unit) {
    val changes = Tasks.changes.intValue
    LaunchedEffect(changes) { refreshTasks() }
    val all = tasks
    ListPage("Scheduled", "tasks-page", { NewButton("New task", "tasks-new") { rest(); editTask(TaskEdit(null)) } }) {
        item(key = "about") {
            Text("Questions that are asked for you at a set time.", style = MaterialTheme.typography.bodyLarge, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
            if (ai != null && !hasAi()) Notice("AI is off, so tasks are skipped. Connect your own in Settings, under AI.", Modifier.padding(horizontal = 24.dp))
            if (!saveChats) Notice("Saving chats is off, so answers have nowhere to go. Tasks are skipped until you turn it on in Settings.", Modifier.padding(horizontal = 24.dp))
        }
        items(all.orEmpty(), key = { it.uid }) { TaskLine(it) { rest(); editTask(TaskEdit(it)) } }
        if (all != null && all.isEmpty()) {
            item(key = "examples") { PageTitle("Start with one of these", Modifier.padding(top = 10.dp, bottom = 2.dp), 20) }
            items(EXAMPLES) { (title, words, schedule) ->
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { rest(); editTask(TaskEdit(null, title, words, schedule)) }.testTag("task-example").padding(horizontal = 24.dp, vertical = 10.dp)) {
                    Text(title, style = rowTitle.copy(fontWeight = FontWeight.SemiBold), color = palette.text)
                    Text(schedule.said(wholeDay(), LocalDate.now().year), style = rowDetail, color = palette.soft)
                }
            }
        }
        item(key = "rules") {
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 14.dp), color = palette.line)
            Text((if (mixed()) "Tasks run on this phone. Your server answers when it is good enough, OpenRouter when it is not." else if (own()) "Tasks run on this phone and are answered by your server. They cost nothing." else "Tasks run on this phone through OpenRouter" + if (dayLimit > 0) " and count toward your daily limit of " + dollars(dayLimit / 100.0) + ". Once it is reached, tasks are skipped for that day." else ". You have no daily limit set.") +
                " They cannot use tools. Android may start one a few minutes late, or up to an hour late while the phone sleeps.", style = MaterialTheme.typography.bodyMedium, color = palette.soft, modifier = Modifier.padding(horizontal = 24.dp))
        }
    }
}

@Composable
private fun ConnectedChatActivity.TaskLine(task: TaskStore.Task, open: () -> Unit) {
    val p = palette
    Row(Modifier.fillMaxWidth().testTag("task-row"), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(role = Role.Button, onClick = open).testTag("task-open").padding(start = 24.dp, end = 12.dp, top = 11.dp, bottom = 11.dp)) {
            Text(task.title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
            Text(task.schedule.said(wholeDay(), LocalDate.now().year), fontSize = 15.sp, lineHeight = 21.sp, color = p.text)
            val (said, problem) = standing(task)
            Text(said, style = rowDetail, color = if (problem) p.danger else p.soft, modifier = Modifier.testTag("task-standing"))
        }
        Switch(checked = task.on, onCheckedChange = { turnTask(task, it) }, modifier = Modifier.padding(end = 20.dp).testTag("task-switch").semantics { contentDescription = task.title })
    }
}

/** One line about where a task stands, and whether that is a problem. */
@Composable
private fun standing(task: TaskStore.Task): Pair<String, Boolean> {
    val last = task.results.firstOrNull()
    val next = if (task.on) task.schedule.after(Instant.now(), Tasks.zone()) else null
    return when {
        Tasks.running.value == task.uid -> "Working on it now" to false
        task.asked -> "Waiting for a connection" to false
        last != null && last.state != TaskStore.State.ANSWERED && last.state != TaskStore.State.STOPPED && (task.on || task.schedule.repeat == Schedule.Repeat.ONCE) -> last.state.said to true
        !task.on && task.schedule.repeat == Schedule.Repeat.ONCE && last != null -> "Done, " + dayName(date(last.at)) to false
        !task.on -> "Off" to false
        last != null && last.state == TaskStore.State.ANSWERED -> "Last answer " + dayName(date(last.at)) + ", " + clock(last.at) to false
        next != null -> "Next time " + dayName(next.atZone(Tasks.zone()).toLocalDate()) to false
        else -> "Off" to false
    }
}

/** One label with its value at the end. Tapping opens the choices. */
@Composable
private fun PickRow(label: String, value: String, tag: String, menu: (@Composable ColumnScope.(close: () -> Unit) -> Unit)? = null, onClick: () -> Unit = {}) {
    val p = palette
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { if (menu != null) open = true else onClick() }.testTag(tag).heightIn(min = 54.dp).padding(horizontal = 24.dp, vertical = 6.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = rowTitle, color = p.text, modifier = Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(value, fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp))
                Glyph(R.drawable.gcai_glyph_chevron, p.soft, Modifier.padding(start = 6.dp), size = 14)
            }
            if (menu != null) DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = p.raised, shape = RoundedCornerShape(20.dp)) { menu { open = false } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun ConnectedChatActivity.TaskPage(edit: TaskEdit, back: () -> Unit, rest: () -> Unit) {
    val p = palette
    val changes = Tasks.changes.intValue
    LaunchedEffect(changes) { refreshTasks() }
    val now = edit.old?.let { old -> tasks?.firstOrNull { it.uid == old.uid } ?: old }
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var timing by remember { mutableStateOf(false) }
    var dating by remember { mutableStateOf(false) }
    val working = now != null && Tasks.running.value == now.uid
    val waiting = now?.asked == true
    Column(Modifier.fillMaxSize().then(pageSides).statusBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = p.text, size = 24) { rest(); back() }
            Spacer(Modifier.weight(1f))
            if (now != null) Box {
                GlyphButton(R.drawable.gcai_glyph_more, "Task options", "task-options", tint = p.text, size = 24) { rest(); menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = p.raised, shape = RoundedCornerShape(20.dp)) {
                    DropdownMenuItem(text = { Text("Delete task", color = p.danger) }, onClick = { menu = false; deleting = true }, modifier = Modifier.testTag("task-delete"))
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().widthIn(max = 720.dp).verticalScroll(rememberScrollState()).testTag("task-page")) {
            Plain(edit.title, "Name", "task-title", titleLine(32), true) { if (it.length <= TaskStore.MAX_TITLE) edit.title = it.replace("\n", "") }
            Plain(edit.words, "What should be asked? Say who it is for and how long the answer should be.", "task-words", TextStyle(fontSize = 17.sp, lineHeight = 27.sp), false) { if (it.length <= TaskStore.MAX_WORDS / 4) edit.words = it }
            Spacer(Modifier.height(8.dp))
            PickRow("Repeats", edit.repeat.label, "task-repeat", { close -> Schedule.Repeat.entries.forEach { one ->
                DropdownMenuItem(text = { Text(one.label) }, onClick = { rest(); edit.repeat = one; close() }, modifier = Modifier.testTag("task-repeat-" + one.name.lowercase())) } })
            when (edit.repeat) {
                Schedule.Repeat.WEEKLY -> Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 2.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    DayOfWeek.entries.forEach { one ->
                        val bit = 1 shl one.value - 1
                        val on = edit.days and bit != 0
                        Box(Modifier.weight(1f).height(48.dp).clip(CircleShape).background(if (on) p.action else p.raised).clickable(role = Role.Checkbox) { rest(); edit.days = edit.days xor bit }
                            .semantics { toggleableState = if (on) androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off; contentDescription = one.getDisplayName(DayStyle.FULL, Locale.US) }
                            .testTag("task-day-" + one.value), contentAlignment = Alignment.Center) {
                            Text(one.getDisplayName(DayStyle.NARROW, Locale.US), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (on) p.onAction else p.text, modifier = Modifier.clearAndSetSemantics { })
                        }
                    }
                }
                Schedule.Repeat.MONTHLY -> PickRow("Day", if (edit.day == 31) "Last day" else Schedule.ordinal(edit.day), "task-day", { close -> (1..31).forEach { one ->
                    DropdownMenuItem(text = { Text(if (one == 31) "Last day" else Schedule.ordinal(one)) }, onClick = { edit.day = one; close() }) } })
                Schedule.Repeat.ONCE -> PickRow("Day", dayName(edit.date).replaceFirstChar { it.uppercase() }, "task-date") { rest(); dating = true }
                else -> {}
            }
            val clock = (edit.schedule() ?: Schedule(Schedule.Repeat.DAILY, 0, 0, null, edit.time)).clock(wholeDay())
            PickRow("Time", "About $clock", "task-time") { rest(); timing = true }
            if (!projects.isNullOrEmpty() || edit.project != 0L) PickRow("Project", projects?.firstOrNull { it.id == edit.project }?.name ?: "None", "task-project", { close ->
                DropdownMenuItem(text = { Text("None") }, onClick = { edit.project = 0; close() })
                projects.orEmpty().forEach { one -> DropdownMenuItem(text = { Text(one.name) }, onClick = { edit.project = one.id; close() }) } })
            PickRow("Answers go to", if (edit.fresh) "A new chat each time" else "One chat", "task-place", { close ->
                DropdownMenuItem(text = { Text("One chat") }, onClick = { edit.fresh = false; close() })
                DropdownMenuItem(text = { Text("A new chat each time") }, onClick = { edit.fresh = true; close() }, modifier = Modifier.testTag("task-place-new")) })
            Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 24.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Tell me when it is ready", style = rowTitle, color = p.text, modifier = Modifier.weight(1f))
                Switch(checked = edit.tell, onCheckedChange = { edit.tell = it }, modifier = Modifier.testTag("task-tell").semantics { contentDescription = "Tell me when it is ready" })
            }
            if (edit.tell && tasksAreSilent()) Text("Notifications are off for this app, so it cannot tell you.", style = rowDetail, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp))
            MayUse(edit)
            // The time being worked on is listed as stopped until it is through.
            val results = now?.results.orEmpty().let { if (working && it.firstOrNull()?.state == TaskStore.State.STOPPED) it.drop(1) else it }
            if (results.isNotEmpty()) {
                PageTitle("Answers", Modifier.padding(top = 18.dp, bottom = 2.dp), 22)
                results.forEach { ResultLine(it, rest) }
            }
            Spacer(Modifier.height(20.dp))
        }
        Column(Modifier.fillMaxWidth().widthIn(max = 720.dp).navigationBarsPadding().padding(horizontal = 24.dp).padding(top = 8.dp, bottom = 12.dp)) {
            StatusLines()
            val missing = edit.missing()
            if (edit.changed() && missing != null && (edit.words.isNotBlank() || edit.title.isNotBlank())) Text(missing, style = rowDetail, color = p.soft, modifier = Modifier.padding(bottom = 8.dp).testTag("task-missing"))
            if (working || waiting) Text(if (working) "Working on it now" else "Waiting for a connection", style = rowDetail, color = p.soft, modifier = Modifier.padding(bottom = 8.dp).testTag("task-busy").semantics { liveRegion = LiveRegionMode.Polite })
            Button(enabled = if (edit.changed()) missing == null && !diskBusy else true, colors = quietButton(), modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp).testTag("task-done"), onClick = {
                rest()
                when {
                    edit.changed() -> saveTask(edit)
                    working || waiting -> now?.let { stopTask(it) }
                    else -> now?.let { runTask(it) }
                }
            }) { Text(if (now == null) "Schedule it" else if (edit.changed()) "Save changes" else if (working || waiting) "Stop" else "Run it now", fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
    if (timing) {
        val state = rememberTimePickerState(edit.time.hour, edit.time.minute, wholeDay())
        AlertDialog(onDismissRequest = { timing = false }, title = { Text("About what time?") }, text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) { TimeInput(state) } },
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            confirmButton = { TextButton(onClick = { edit.time = LocalTime.of(state.hour, state.minute); timing = false }) { Text("Set time") } }, dismissButton = { TextButton(onClick = { timing = false }) { Text("Cancel") } })
    }
    if (dating) {
        val state = rememberDatePickerState(edit.date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(onDismissRequest = { dating = false }, confirmButton = { TextButton(onClick = { state.selectedDateMillis?.let { edit.date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }; dating = false }) { Text("Set day") } },
            dismissButton = { TextButton(onClick = { dating = false }) { Text("Cancel") } }) { DatePicker(state) }
    }
    if (deleting && now != null) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this task?") }, text = { Text("It is not asked again. Chats with its answers stay.") },
        confirmButton = { TextButton(onClick = { deleting = false; deleteTask(now) }) { Text("Delete", color = p.danger) } }, dismissButton = { TextButton(onClick = { deleting = false }) { Text("Keep") } })
}

/** Words written straight on the page, without a box around them. */
@Composable
private fun Plain(value: String, hint: String, tag: String, style: TextStyle, oneLine: Boolean, onChange: (String) -> Unit) {
    val p = palette
    val look = style.copy(color = p.text)
    BasicTextField(value, onChange, textStyle = look, cursorBrush = SolidColor(p.action), minLines = if (oneLine) 1 else 3, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp).testTag(tag).semantics { contentDescription = hint }, decorationBox = { field ->
            Box { if (value.isEmpty()) Text(hint, style = look, color = p.soft.copy(alpha = 0.7f)); field() } })
}

@Composable
private fun ConnectedChatActivity.ResultLine(one: TaskStore.Result, rest: () -> Unit) {
    val p = palette
    val chat = if (one.chat.isEmpty()) null else chats.firstOrNull { it.id == one.chat }
    val answered = one.state == TaskStore.State.ANSWERED
    Row(Modifier.fillMaxWidth().then(if (chat == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Open the chat") { rest(); leaving { openChat(chat, ConnectedChatActivity.Page.SCHEDULED) } })
        .testTag("task-result").padding(horizontal = 24.dp, vertical = 9.dp).semantics(mergeDescendants = true) { }, verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (answered) R.drawable.gcai_glyph_check else R.drawable.gcai_glyph_info, p.soft, size = 20)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(date(one.at).format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)), fontSize = 16.sp, lineHeight = 22.sp, color = p.text)
            Text(clock(one.at) + cents(one.cost) + (if (answered && chat == null) ", chat deleted" else ""), style = rowDetail, color = p.soft)
            if (!answered) Text(if (one.why != null) explain(one.why, own = own()) else one.state.said + ".", style = rowDetail, color = p.soft)
        }
        if (chat != null) Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 14)
    }
}
