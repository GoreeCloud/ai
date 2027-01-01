package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.clickable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Whether providers that keep data may be asked. It starts at Never. */
@Composable
internal fun ConnectedChatActivity.DataPage(back: () -> Unit) {
    val p = palette
    AccountFrame("Providers that collect data", back, "data-page") {
        Column(Modifier.selectableGroup().padding(top = 10.dp)) {
            DataRule.entries.forEach { one ->
                val on = dataRule == one
                Row(Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { chooseData(one) }.semantics { selected = on }.testTag("data-" + one.name.lowercase()).heightIn(min = 72.dp).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(24.dp).border(if (on) 7.dp else 2.dp, if (on) p.action else p.soft, CircleShape))
                    Column(Modifier.weight(1f).padding(start = 18.dp)) {
                        Text(one.label, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                        Text(one.does, fontSize = 15.sp, lineHeight = 21.sp, color = p.soft)
                    }
                }
            }
        }
        HorizontalDivider(color = p.line, modifier = Modifier.padding(top = 6.dp))
        FactRow(Modifier, R.drawable.gcai_glyph_lock, "Private chats never go to them", "Whatever you choose here")
        FactRow(Modifier, R.drawable.gcai_glyph_seen, "You see it while it is on", "A line above the message box says so, in every chat")
        FactRow(Modifier, R.drawable.gcai_glyph_power, "Off means off at once", "New messages stay with providers that keep nothing")
        failure?.let { ToolWords(it, problem = true) }
    }
}

/** What it means, in plain words. The large button is the safe one, and the other needs the check mark first. */
@Composable
internal fun ConnectedChatActivity.DataWarning(wanted: DataRule, back: () -> Unit) {
    val p = palette
    var sure by remember(wanted) { mutableStateOf(false) }
    AccountFrame("They may keep what you send", back, "data-warning", foot = {
        GuideButton("Keep it off", "data-off") { back() }
        Quiet("Turn it on", "data-on", p.danger, enabled = sure) { if (sure) chooseData(wanted, confirmed = true) }
    }) {
        FactRow(Modifier, R.drawable.gcai_glyph_archive, "They can store it", "Messages, pictures, files, and what your tools find")
        FactRow(Modifier, R.drawable.gcai_glyph_brain, "They can train on it", "It can become part of a model that other people use")
        FactRow(Modifier, R.drawable.gcai_glyph_undo, "Nobody can take it back", "Turning this off later protects only new messages")
        Row(Modifier.fillMaxWidth().toggleable(sure, role = Role.Checkbox) { sure = it }.testTag("data-sure").heightIn(min = 68.dp).padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(sure, null, Modifier.size(26.dp))
            Text("I understand. I will send nothing that has to stay private", fontSize = 18.sp, lineHeight = 25.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(start = 18.dp))
        }
    }
}

/** Above the message box in every chat while such providers may answer. */
@Composable
internal fun ConnectedChatActivity.DataLine() {
    if (!mayBeKept()) return
    val p = palette
    Row(Modifier.fillMaxWidth().background(p.canvas).then(pageSides).padding(start = 24.dp, end = 10.dp).testTag("data-line").semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
        Glyph(R.drawable.gcai_glyph_seen, p.danger, size = 20)
        Text(if (dataRule == DataRule.FREE) "A free model's provider may keep what you send" else "The provider may keep what you send", fontSize = 15.sp, lineHeight = 21.sp, color = p.text, modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp))
        TextButton(onClick = { openData() }, modifier = Modifier.testTag("data-change")) { Text("Change", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
    }
}
