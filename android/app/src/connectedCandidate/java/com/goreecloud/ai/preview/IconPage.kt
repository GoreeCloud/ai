package com.goreecloud.ai.preview

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlinx.coroutines.launch

/** The icon that stands for each category, in the order of the list. */
private val MARKS = mapOf("AI and agents" to "robot", "Homelab" to "harddrives", "Tech" to "laptop", "Work" to "briefcase", "Money" to "piggybank",
    "Shopping" to "shoppingcartsimple", "Style" to "tshirt", "Home" to "house", "Tools" to "hammer", "Garden" to "plant", "Family" to "mfamilyrestroom",
    "People" to "users", "Faith" to "church", "Holidays" to "gift", "Food" to "hamburger", "Drinks" to "coffee", "Animals" to "dog", "Nature" to "tree",
    "Weather" to "cloudrain", "Space" to "rocket", "Travel" to "airplanetilt", "Vehicles" to "car", "Places" to "city", "Health" to "heartbeat",
    "Sports" to "basketball", "Games" to "gamecontroller", "Music and film" to "musicnotes", "Art and craft" to "palette", "Learn" to "book",
    "Science" to "flask", "Safety" to "shieldcheck", "Signs" to "star",
    "Computers" to "tdeviceimac", "Phones" to "devicemobilespeaker", "Notes" to "noteblank", "Git and code" to "gitfork", "Biology" to "tdna", "Anatomy" to "hlungs")

private class Band(val title: String, val icons: List<ProjectIcon>, val count: Boolean = true)

/** All icons in one list. The row of categories jumps to a place in it and follows along while scrolling. */
@Composable
internal fun ConnectedChatActivity.IconPage(edit: ProjectEdit, close: () -> Unit) {
    val p = palette
    val context = LocalContext.current
    BackHandler(onBack = close)
    var query by rememberSaveable { mutableStateOf("") }
    val wanted = query.trim()
    val categories = remember { ProjectIcons.all(context).groupBy { it.category } }
    val fits = remember { projectIconFits(context, edit.name) }
    val bands = remember(wanted) {
        if (wanted.isNotEmpty()) ProjectIcons.finder(context).find(wanted).map { (title, found) -> Band(title, found.map { ProjectIcons.find(context, it.name) }) }
        else listOfNotNull(fits.takeIf { it.isNotEmpty() }?.let { Band("Fits “${edit.name.trim()}”", it, false) }) + categories.map { Band(it.key, it.value) }
    }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(wanted) { if (list.firstVisibleItemIndex > 0) list.scrollToItem(0) }
    Column(Modifier.fillMaxSize().background(p.canvas).imePadding().testTag("icon-page")) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().then(pageSides).padding(start = 12.dp, end = 20.dp).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphButton(R.drawable.gcai_glyph_back, "Back", "icon-page-back", tint = p.text, size = 24, onClick = close)
            Text("Choose an icon", style = titleLine(24), color = p.text, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
        }
        LineField(query, String.format(Locale.US, "Search %,d icons", ProjectIcons.all(context).size),
            pageSides.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp).fillMaxWidth().testTag("project-icon-search"), clear = true) { query = it }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val across = ((maxWidth - 32.dp) / 60.dp).toInt().coerceIn(5, 14)
            val rows = remember(bands, across) { bands.map { band -> band to band.icons.chunked(across) } }
            val starts = remember(rows) { rows.runningFold(0) { at, (_, lines) -> at + 1 + lines.size } }
            Column {
                if (wanted.isEmpty()) {
                    val here by remember(starts) { derivedStateOf {
                        val band = starts.indexOfLast { it <= list.firstVisibleItemIndex }.coerceIn(0, bands.lastIndex)
                        bands[band].title.takeIf { it in categories } ?: categories.keys.first()
                    } }
                    Categories(categories.keys.toList(), here) { title -> scope.launch { list.scrollToItem(starts[bands.indexOfFirst { it.title == title }]) } }
                }
                LazyColumn(Modifier.fillMaxSize().testTag("icon-list"), state = list,
                    contentPadding = PaddingValues(bottom = 24.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())) {
                    rows.forEach { (band, lines) ->
                        item(key = band.title, contentType = "title") {
                            Row(pageSides.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(band.title, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f).semantics { heading() })
                                if (band.count) Text("${band.icons.size}", fontSize = 15.sp, lineHeight = 20.sp, color = p.soft)
                            }
                        }
                        items(lines, key = { band.title + it.first().name }, contentType = { "icons" }) { line ->
                            IconLine(line, across, edit.glyph) { edit.glyph = it; close() }
                        }
                    }
                    if (bands.isEmpty()) item(key = "none") {
                        Text("No icon fits that. Try one simple word, such as “car” or “budget”.", style = MaterialTheme.typography.bodyLarge, color = p.soft,
                            modifier = pageSides.padding(24.dp).testTag("icon-none"))
                    }
                }
            }
        }
    }
}

internal fun projectIconFits(context: android.content.Context, name: String) = ProjectIcons.finder(context).fits(name, 6).map { ProjectIcons.find(context, it.name) }

@Composable
internal fun IconLine(line: List<ProjectIcon>, across: Int, now: String, choose: (String) -> Unit) {
    val p = palette
    Row(pageSides.fillMaxWidth().padding(horizontal = 16.dp)) {
        line.forEach { icon ->
            val chosen = icon.name == now
            Box(Modifier.weight(1f).heightIn(min = 54.dp).clip(CircleShape).clickable(role = Role.RadioButton) { choose(icon.name) }
                .semantics { selected = chosen; contentDescription = icon.label }.testTag("project-icon-" + icon.name), contentAlignment = Alignment.Center) {
                if (chosen) Box(Modifier.size(50.dp).background(p.field, CircleShape))
                IconShape(icon, if (chosen) p.onField else p.text, 29.dp)
            }
        }
        repeat(across - line.size) { Spacer(Modifier.weight(1f)) }
    }
}

@Composable
private fun Categories(names: List<String>, here: String, open: (String) -> Unit) {
    val p = palette
    val context = LocalContext.current
    val strip = rememberLazyListState()
    LaunchedEffect(here) {
        val at = names.indexOf(here)
        if (strip.layoutInfo.visibleItemsInfo.none { it.index == at && it.offset >= 0 && it.offset + it.size <= strip.layoutInfo.viewportEndOffset }) strip.animateScrollToItem((at - 1).coerceAtLeast(0))
    }
    LazyRow(pageSides.fillMaxWidth().testTag("icon-categories"), state = strip, contentPadding = PaddingValues(horizontal = 8.dp)) {
        items(names, key = { it }) { name ->
            val chosen = name == here
            Column(Modifier.widthIn(min = 74.dp).width(IntrinsicSize.Max).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Tab) { open(name) }.semantics { selected = chosen }.padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                IconShape(ProjectIcons.find(context, MARKS.getValue(name)), if (chosen) p.action else p.soft, 25.dp, Modifier.padding(top = 9.dp))
                Text(name, style = TextStyle(fontSize = 13.sp, lineHeight = 17.sp), fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium, color = if (chosen) p.action else p.soft,
                    maxLines = 1, modifier = Modifier.padding(top = 5.dp, bottom = 9.dp))
                Box(Modifier.size(40.dp, 3.dp).background(if (chosen) p.action else Color.Transparent, RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)))
            }
        }
    }
    HorizontalDivider(color = p.line)
}
