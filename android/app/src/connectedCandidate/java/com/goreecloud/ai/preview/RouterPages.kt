package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private fun kindIcon(kind: SmartRouter.Kind) = when (kind) {
    SmartRouter.Kind.QUICK -> R.drawable.gcai_glyph_question
    SmartRouter.Kind.WRITING -> R.drawable.gcai_glyph_edit
    SmartRouter.Kind.LONG -> R.drawable.gcai_glyph_pages
    SmartRouter.Kind.THINKING -> R.drawable.gcai_glyph_brain
    SmartRouter.Kind.CODE -> R.drawable.gcai_glyph_code
    SmartRouter.Kind.BUILD -> R.drawable.gcai_glyph_browser
    SmartRouter.Kind.FILES -> R.drawable.gcai_glyph_kind_doc
}

/** One short reason for each thing that decided the level, in the order that mattered. */
internal fun reasons(choice: SmartRouter.Choice): List<Pair<Int, String>> {
    val kind = when (choice.kind) {
        SmartRouter.Kind.QUICK -> "This looked like a quick question."
        SmartRouter.Kind.WRITING -> "This is about writing."
        SmartRouter.Kind.LONG -> "There is a lot to read, which low-cost models do well."
        SmartRouter.Kind.THINKING -> "This needs several steps of thinking."
        SmartRouter.Kind.CODE -> "This is about code."
        SmartRouter.Kind.BUILD -> "You asked for something to be built, which small models often get wrong."
        SmartRouter.Kind.FILES -> "You asked for a finished file."
    }
    val out = mutableListOf(kindIcon(choice.kind) to if (SmartRouter.Why.FOLLOWS in choice.why) "It continues earlier work: " + choice.kind.label.lowercase() + "." else kind)
    choice.why.forEach {
        when (it) {
            SmartRouter.Why.FOLLOWS -> Unit
            SmartRouter.Why.STEPPED_UP -> out += R.drawable.gcai_glyph_brain to "Cheaper answers of this kind fell short before, so it went one level up."
            SmartRouter.Why.TRYING_CHEAPER -> out += R.drawable.gcai_glyph_brain to "Answers of this kind have gone well, so it is trying a cheaper level."
            SmartRouter.Why.ASKED_STRONGER -> out += R.drawable.gcai_glyph_liked to "You asked for a stronger model."
            SmartRouter.Why.CEILING -> out += R.drawable.gcai_glyph_lock to "That is the strongest level it may use right now."
            SmartRouter.Why.DAY_LIMIT -> out += R.drawable.gcai_glyph_cost to "Today's spending limit is reached, so it uses low-cost models."
            SmartRouter.Why.SWITCHED -> out += R.drawable.gcai_glyph_retry to "The first choice was not available, so it switched."
        }
    }
    if (choice.avoid.isNotEmpty()) out += R.drawable.gcai_glyph_disliked to
        (if (choice.avoid.size == 1) "It left out a model you turned down." else "It left out ${choice.avoid.size} models you turned down.")
    return out
}

/** The router's own page: whether it is on, how far it may go, and everything it has learned. */
@Composable
internal fun ConnectedChatActivity.RouterPart(running: Boolean) {
    val p = palette
    Text("Sorts each message on this phone, picks how strong a model it needs, and switches when one is not available. OpenRouter then chooses the exact model." +
        if (routerMode == RouterMode.FREE) " Free Router asks only models that cost nothing, so the level below does not apply to it." else "",
        style = MaterialTheme.typography.bodyLarge, color = p.text, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
    Choice("Strongest level it may use", SmartRouter.Level.entries.map { it to it.label }, strongest, !running, "router-level") { chooseStrongest(it) }
    Choice("Spending limit for a day", listOf(25 to "$0.25", 50 to "$0.50", 100 to "$1", 300 to "$3", 0 to "None"), dayLimit, !running, "router-limit") { chooseDayLimit(it) }
    Text((if (routerMode == RouterMode.PICK) "After the limit it asks free models first, then low-cost ones. " else if (routerMode == RouterMode.FREE) "Free messages do not count. " else "After the limit it uses low-cost models only. ") + (if (spentToday() > 0) "Today so far: " + money(spentToday()) else "Nothing spent today."),
        style = MaterialTheme.typography.bodyMedium, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp).testTag("router-today"))
    val week = remember(routeLog) { System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000 }
    val counts = SmartRouter.counts(routeLog, week)
    if (counts.sum() > 0) { Head("This week"); WeekBar(counts, SmartRouter.spent(routeLog, week), null) }
    Head("What it has learned")
    val learned = remember(routeLog) { SmartRouter.kinds().map { SmartRouter.learned(it, routeLog) } }
    learned.forEach { one ->
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 9.dp).semantics(mergeDescendants = true) { }.testTag("router-learned"), verticalAlignment = Alignment.CenterVertically) {
            Glyph(kindIcon(one.kind), p.soft, size = 24)
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(one.kind.label, style = rowTitle, color = p.text)
                Text(when {
                    one.total == 0 -> "Nothing yet, so it starts here"
                    one.steppedUp -> "Moved up: kept ${one.kept} of ${one.total} answers"
                    one.tryingCheaper -> "Trying cheaper: kept ${one.kept} of ${one.total} answers"
                    else -> "You kept ${one.kept} of ${one.total} answers"
                }, style = rowDetail, color = p.soft)
            }
            Box(Modifier.size(10.dp).background(levelColor(one.level), CircleShape))
            Text(one.level.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(start = 8.dp))
        }
    }
    Text("It learns from your ratings, from replies you ask for again, and from cost. It keeps no words from your chats, stays on this phone, and learns nothing from private chats.",
        style = MaterialTheme.typography.bodyMedium, color = p.soft, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    if (routeLog.isNotEmpty()) TextButton(enabled = !running, onClick = { forgetLearned() }, modifier = Modifier.padding(horizontal = 12.dp).testTag("router-forget")) { Text("Forget everything it learned") }
    Head("Where it can send work")
    Place(R.drawable.gcai_glyph_cloud, "OpenRouter", "Connected. " + (when (dataRule) { DataRule.NEVER -> "Only providers listed as keeping no data"; DataRule.FREE -> "Free models may keep data. Paid ones only from providers listed as keeping none"; else -> "Also providers that may keep data" }) + ", at no more than $" + OpenRouterRequest.MAX_INPUT_PRICE + " per million tokens read and $" +
        OpenRouterRequest.MAX_OUTPUT_PRICE + " written. At that limit, the longest reply with the most to read costs about 30 cents.")
    Place(R.drawable.gcai_glyph_server, "Your own GoreeCloud AI server", if (mixed()) "Asked first when it is good enough for the question." else "Choose it in Settings, under AI. Then every question goes there and none to OpenRouter.")
    Text("To use one exact model and review every message before it is sent, tap Change.", style = MaterialTheme.typography.bodyMedium, color = p.soft,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
}

@Composable
private fun Head(text: String) = PageTitle(text, Modifier.padding(top = 20.dp, bottom = 4.dp), 22)

@Composable
private fun Place(icon: Int, title: String, detail: String) = Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 9.dp)) {
    Glyph(icon, palette.soft, Modifier.padding(top = 2.dp), size = 24)
    Column(Modifier.weight(1f).padding(start = 14.dp)) {
        Text(title, style = rowTitle, color = palette.text)
        Text(detail, style = rowDetail, color = palette.soft)
    }
}

/** One of a few answers, side by side. The chosen one is filled. */
@Composable
internal fun <T> Choice(title: String, options: List<Pair<T, String>>, chosen: T, enabled: Boolean, tag: String, onChoose: (T) -> Unit) {
    val p = palette
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp)) {
        Text(title, style = rowTitle, color = p.text)
        Row(Modifier.fillMaxWidth().padding(top = 8.dp).background(p.raised, CircleShape).padding(4.dp).selectableGroup()) {
            options.forEach { (value, label) ->
                val on = value == chosen
                Box(Modifier.weight(1f).clip(CircleShape).background(if (on) p.action else Color.Transparent).clickable(enabled = enabled, role = Role.RadioButton) { onChoose(value) }
                    .semantics { selected = on }.heightIn(min = 48.dp).testTag("$tag-$label"), contentAlignment = Alignment.Center) {
                    Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = if (on) p.onAction else p.text, maxLines = 1)
                }
            }
        }
    }
}

/** Why this model, and a place to say whether it was right. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun ConnectedChatActivity.WhySheet() {
    val id = why ?: return
    val given = routed[id]
    val exchange = history.exchanges().firstOrNull { it.id == id }
    if (given == null || exchange == null) { LaunchedEffect(id) { why = null }; return }
    val p = palette
    val run = exchange.run
    val latest = exchange === history.exchanges().last()
    ModalBottomSheet(onDismissRequest = { why = null }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = p.canvas,
        shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), modifier = Modifier.semantics { testTagsAsResourceId = true }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 26.dp).testTag("why-sheet")) {
            Text(if (given.place != null) "Who answered, and why" else "Why this model", style = titleLine(24), color = p.text, modifier = Modifier.semantics { heading() })
            Row(Modifier.padding(top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                val home = given.place?.home == true
                if (home) Glyph(R.drawable.gcai_glyph_server, p.action, size = 30) else Box(Modifier.width(12.dp).height(44.dp).background(levelColor(given.choice.level), CircleShape))
                Column(Modifier.padding(start = 14.dp)) {
                    Text(if (home) "Your server" else if (given.mode == RouterMode.FREE) "Free model" else given.choice.level.label + " model", style = MaterialTheme.typography.titleMedium, color = p.text, modifier = Modifier.testTag("why-level"))
                    Text(listOfNotNull((if (home) run?.shortModel() else run?.model)?.ifEmpty { null } ?: "Model not reported", run?.time()?.ifEmpty { null }, run?.price()?.ifEmpty { null }).joinToString(", "),
                        style = rowDetail, color = p.soft)
                }
            }
            val answered = given.mode.icon to when (given.mode) {
                RouterMode.CODE -> "Code Router took it, because it chooses by how well models solve coding tasks."
                RouterMode.FREE -> "Free Router took it, so it cost nothing."
                else -> "Smart Router took it."
            }
            val placed = given.place?.let { listOf((if (it.home) R.drawable.gcai_glyph_server else R.drawable.gcai_glyph_cloud) to it.reason.said) }.orEmpty()
            (placed + if (given.place?.home == true) reasons(given.choice).take(1) else listOf(answered) + if (given.mode == RouterMode.FREE) emptyList() else reasons(given.choice)).forEach { (icon, text) ->
                Row(Modifier.padding(vertical = 6.dp)) {
                    Glyph(icon, p.model, Modifier.padding(top = 2.dp), size = 22)
                    Text(text, style = MaterialTheme.typography.bodyLarge, color = p.text, modifier = Modifier.padding(start = 12.dp))
                }
            }
            val outcome = given.entry?.outcome
            if (given.entry == null) Text(if (given.mode == RouterMode.FREE && !privateChat) "Nothing is learned from free models." else "This is a private chat, so nothing here is learned.", style = MaterialTheme.typography.bodyMedium, color = p.soft, modifier = Modifier.padding(top = 10.dp))
            else Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Rate("Good answer", R.drawable.gcai_glyph_liked, outcome == SmartRouter.Outcome.LIKED, "why-good") { rate(id, SmartRouter.Outcome.LIKED) }
                Rate("Not good", R.drawable.gcai_glyph_disliked, outcome == SmartRouter.Outcome.DISLIKED, "why-bad") { rate(id, SmartRouter.Outcome.DISLIKED) }
            }
            if (outcome == SmartRouter.Outcome.LIKED || outcome == SmartRouter.Outcome.DISLIKED) Text(
                if (given.place?.home == true) "Noted. That counts the next time it chooses who answers." else "Noted. " + given.choice.kind.label + " now start at the " + SmartRouter.learned(given.choice.kind, routeLog).level.label.lowercase() + " level.",
                style = MaterialTheme.typography.bodyMedium, color = p.soft, modifier = Modifier.padding(top = 10.dp).testTag("why-noted").semantics { liveRegion = LiveRegionMode.Polite })
            if (latest && automatic) TextButton(enabled = idle(), onClick = { why = null; if (given.place?.home == true) sendAway() else askAgain(stronger = true) }, contentPadding = PaddingValues(horizontal = 0.dp),
                modifier = Modifier.padding(top = 6.dp).testTag("why-stronger")) { Text(if (given.place?.home == true) "Ask OpenRouter instead" else if (given.choice.level == SmartRouter.Level.STRONG) "Ask a different strong model" else "Ask a stronger model") }
            TextButton(onClick = { why = null; openPage(ConnectedChatActivity.Page.MODEL) }, contentPadding = PaddingValues(horizontal = 0.dp)) { Text("Router settings") }
        }
    }
}

@Composable
private fun Rate(label: String, icon: Int, on: Boolean, tag: String, onClick: () -> Unit) {
    val p = palette
    Row(Modifier.clip(CircleShape).background(if (on) p.action else p.raised).clickable(role = Role.Button, onClick = onClick).semantics { selected = on }
        .heightIn(min = 48.dp).padding(horizontal = 18.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, if (on) p.onAction else p.text, size = 20)
        Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = if (on) p.onAction else p.text, modifier = Modifier.padding(start = 10.dp))
    }
}
