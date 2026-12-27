package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

private fun part(time: Long): String {
    val zone = ZoneId.systemDefault()
    val ago = ChronoUnit.DAYS.between(Instant.ofEpochMilli(time).atZone(zone).toLocalDate(), LocalDate.now(zone))
    return if (ago <= 0) "Today" else if (ago < 7) "This week" else "Earlier"
}

/** All chats, or the archive. Several can be chosen at once, to move, archive or delete them together. */
@Composable
internal fun ConnectedChatActivity.ChatsPage(archive: Boolean, rest: () -> Unit) {
    val p = palette
    val shown = chats.filter { it.archived == archive }
    val chosen = picking
    // A chat that is gone meanwhile is not chosen any more.
    LaunchedEffect(shown) { picking = picking?.filterTo(HashSet()) { id -> shown.any { it.id == id } } }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        FieldBar {
            if (chosen != null) {
                GlyphButton(R.drawable.gcai_glyph_close, "Stop choosing", "picks-close", tint = p.onField, size = 24) { picking = null }
                Text(when (chosen.size) { 0 -> "Choose chats"; 1 -> "1 chat"; else -> "${chosen.size} chats" }, style = titleLine(26), color = p.onField, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 6.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite }.testTag("picks-count"))
                val all = shown.isNotEmpty() && chosen.size == shown.size
                TextButton({ picking = if (all) emptySet() else shown.mapTo(HashSet()) { it.id } }, Modifier.heightIn(min = 48.dp).testTag("picks-all")) { Text(if (all) "None" else "All", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = p.onField) }
            } else {
                if (archive) GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = p.onField, size = 24) { openPage(ConnectedChatActivity.Page.RECENT) } else MenuButton(p.onField)
                Text(if (archive) "Archive" else "Chats", style = titleLine(26), color = p.onField, modifier = Modifier.weight(1f).padding(start = 6.dp).semantics { heading() })
                GlyphButton(R.drawable.gcai_glyph_search, "Search chats and projects", "connected-search", tint = p.onField, size = 24) { openPage(ConnectedChatActivity.Page.SEARCH) }
                if (shown.isNotEmpty()) GlyphButton(R.drawable.gcai_glyph_checks, "Choose several", "picks-start", enabled = !diskBusy, tint = p.onField, size = 26) { undo = null; picking = emptySet() }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize().testTag(if (archive) "archive-page" else "recent-page"), contentPadding = PaddingValues(bottom = 96.dp)) {
                val put = if (archive) 0 else chats.count { it.archived }
                if (put > 0 && chosen == null) item(key = "archive") {
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { openPage(ConnectedChatActivity.Page.ARCHIVE) }.testTag("open-archive").then(pageSides).heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(R.drawable.gcai_glyph_archive, p.action, size = 25)
                        Column(Modifier.weight(1f).padding(horizontal = 18.dp)) {
                            Text("Archive", fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                            Text(chatsLabel(put) + ". They stay, and search finds them", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft)
                        }
                        Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18)
                    }
                    HorizontalDivider(color = p.line)
                }
                if (!archive && chosen == null) unsavedChat()?.let { open -> item(key = "open") { OpenChatRow(open) } }
                if (shown.isEmpty()) item(key = "none") {
                    Text(if (archive) "Nothing is archived." else if (put > 0) "All your chats are in the archive." else if (saveChats) "Your chats will be listed here, encrypted on this phone." else "Saving chats is off. You can turn it on in Settings.",
                        style = MaterialTheme.typography.bodyLarge, color = p.soft, modifier = pageSides.padding(horizontal = 24.dp, vertical = 16.dp))
                }
                shown.groupBy { part(it.updatedAt) }.forEach { (name, group) ->
                    item(key = "part-$name") { Text(name, style = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold), color = p.text, modifier = pageSides.padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 4.dp).semantics { heading() }) }
                    items(group, key = { it.id }) { chat ->
                        if (chosen == null) Box(pageSides) { ChatRow(chat, if (archive) ConnectedChatActivity.Page.ARCHIVE else ConnectedChatActivity.Page.RECENT, showProject = true, rest) }
                        else PickRow(chat, chat.id in chosen) { on -> picking = if (on) chosen + chat.id else chosen - chat.id }
                    }
                }
            }
            if (chosen == null) UndoLine(Modifier.align(Alignment.BottomCenter))
        }
        StatusLines(Modifier.padding(horizontal = 24.dp))
        if (chosen != null) Row(Modifier.fillMaxWidth().background(p.raised, RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)).then(pageSides).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
            val some = chosen.isNotEmpty() && !diskBusy
            Act("Move", R.drawable.gcai_glyph_folders, "picks-move", p.text, some && (!projects.isNullOrEmpty() || picked().any { it.project != 0L })) { movingPicked = true }
            Act(if (archive) "Take out" else "Archive", R.drawable.gcai_glyph_archive, "picks-archive", p.text, some) { archiveChats(picked(), !archive) }
            Act("Delete", R.drawable.gcai_glyph_trash, "picks-delete", p.danger, some) { deletingPicked = true }
        }
    }
}

@Composable
private fun RowScope.Act(label: String, icon: Int, tag: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    val ink = if (enabled) color else palette.soft.copy(alpha = 0.55f)
    Column(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag).heightIn(min = 60.dp).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Glyph(icon, ink, size = 25)
        Text(label, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = ink, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun ConnectedChatActivity.PickRow(chat: ChatLibrary.Summary, on: Boolean, change: (Boolean) -> Unit) {
    val p = palette
    val project = projects?.firstOrNull { it.id == chat.project }
    Row(Modifier.fillMaxWidth().background(if (on) p.tint else Color.Transparent).toggleable(on, enabled = !diskBusy, role = Role.Checkbox, onValueChange = change).testTag("pick-row").then(pageSides).heightIn(min = 66.dp).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).then(if (on) Modifier.background(p.action, CircleShape) else Modifier.border(2.dp, p.soft, CircleShape)), contentAlignment = Alignment.Center) { if (on) Glyph(R.drawable.gcai_glyph_check, p.onAction, size = 16) }
        Box(Modifier.padding(start = 14.dp).size(38.dp), contentAlignment = Alignment.Center) { if (project != null) Emblem(project.glyph, project.color, 38.dp) else Glyph(R.drawable.gcai_glyph_chat, p.soft, size = 24) }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(chat.title, style = rowTitle, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text((if (project == null) "" else project.name + ", ") + whenSaid(chat.updatedAt), style = rowDetail, color = p.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Says what happened, and takes it back. It goes away by itself, later for people who use a screen reader or need more time. */
@Composable
internal fun ConnectedChatActivity.UndoLine(modifier: Modifier = Modifier) {
    val now = undo ?: return
    val context = LocalContext.current
    LaunchedEffect(now) {
        val time = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java).let { if (android.os.Build.VERSION.SDK_INT >= 29) it.getRecommendedTimeoutMillis(8_000, android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS or android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT) else 12_000 }
        kotlinx.coroutines.delay(time.toLong())
        if (undo === now) undo = null
    }
    Row(modifier.then(pageSides).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp).fillMaxWidth().widthIn(max = 560.dp).background(Color(0xFF09281C), RoundedCornerShape(30.dp)).padding(start = 22.dp, end = 10.dp).heightIn(min = 60.dp).testTag("undo-line").semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(now.icon, Color(0xFFE1F5EA), size = 23)
        Text(now.said, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium, color = Color.White, modifier = Modifier.weight(1f).padding(horizontal = 14.dp, vertical = 10.dp))
        now.back?.let { back -> TextButton({ back() }, Modifier.heightIn(min = 48.dp).testTag("undo")) { Text("Undo", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFCDF56A)) } }
    }
}
