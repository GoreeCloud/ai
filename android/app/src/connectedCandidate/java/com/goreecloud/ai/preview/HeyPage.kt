package com.goreecloud.ai.preview

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/** Opens the first of Android's own pages that this phone has. */
private fun ConnectedChatActivity.android(vararg pages: String) {
    for (page in pages) try { startActivity(Intent(page)); return } catch (_: ActivityNotFoundException) { } catch (_: SecurityException) { }
    failure = "Android's settings could not be opened. Open them yourself and search for: digital assistant."
}

internal fun ConnectedChatActivity.chooseAssistant() = android(Settings.ACTION_VOICE_INPUT_SETTINGS, "android.settings.MANAGE_DEFAULT_APPS_SETTINGS", Settings.ACTION_SETTINGS)

@Composable
internal fun ConnectedChatActivity.HeyPage(modifier: Modifier) {
    val p = palette
    var turned by remember { mutableIntStateOf(0) }
    val on = remember(turned, Hey.state) { Hey.on(this) }
    val whenTo = remember(turned) { Hey.whenTo(this) }
    val locked = remember(turned) { Hey.locked(this) }
    val assistant = remember(turned, Hey.state, seen) { HeyAssistant.active(this) }
    var choosing by remember { mutableStateOf(false) }
    val line: @Composable () -> Unit = { HorizontalDivider(color = p.line) }
    val more: @Composable () -> Unit = { Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 18) }
    fun turn(yes: Boolean) { if (yes) withMicrophone { Hey.turn(this, true); turned++ } else { Hey.turn(this, false); turned++ } }
    Column(modifier.verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { turn(it) }.testTag("hey-on").padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Said("Answer when I call", "Say “Hey GoreeCloud”, also when the phone lies on the table", Modifier.weight(1f).padding(end = 18.dp))
            Switch(checked = on, onCheckedChange = null)
        }
        // Only what the person has to do, or why nothing is heard. While it simply listens there is nothing to say.
        if (on && Hey.state.needsPerson()) Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 18.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("hey-needs")) {
            Text(when (Hey.state) {
                HeyRules.Now.ASSISTANT -> "One step is left. Android lets only the phone's assistant wait for a call while other apps are open. Choose AI there as the default digital assistant app."
                HeyRules.Now.MICROPHONE -> "The microphone is off for this app."
                HeyRules.Now.BROKEN -> "This phone cannot recognize the call. Holding the power button still works."
                else -> "Android stopped it. Turn it off and on again."
            }, fontSize = 16.sp, lineHeight = 23.sp, color = p.text)
            if (Hey.state == HeyRules.Now.ASSISTANT) Button(onClick = { chooseAssistant() }, modifier = Modifier.padding(top = 12.dp).heightIn(min = 48.dp).testTag("hey-assistant")) { Text("Choose the assistant", fontWeight = FontWeight.SemiBold) }
            if (Hey.state == HeyRules.Now.MICROPHONE) Button(onClick = { turn(true) }, modifier = Modifier.padding(top = 12.dp).heightIn(min = 48.dp).testTag("hey-allow")) { Text("Allow the microphone", fontWeight = FontWeight.SemiBold) }
        }
        line()
        Text("When to listen", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 4.dp).semantics { heading() })
        Column(Modifier.selectableGroup().padding(bottom = 8.dp)) { HeyRules.When.entries.forEach { one ->
            Row(Modifier.fillMaxWidth().selectable(one == whenTo, role = Role.RadioButton) { Hey.choose(this@HeyPage, one); turned++ }.testTag("hey-when-" + one.name.lowercase()).heightIn(min = 56.dp).padding(horizontal = 24.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(end = 18.dp).size(24.dp).border(if (one == whenTo) 8.dp else 2.dp, if (one == whenTo) p.action else p.soft, CircleShape))
                Said(one.said, when (one) { HeyRules.When.CHARGING -> "Uses the charger, not the battery"; HeyRules.When.ALWAYS -> "Uses clearly more battery"; HeyRules.When.OPEN -> "" }, Modifier.weight(1f))
            }
        } }
        line()
        Setting("On the locked screen", if (locked == HeyRules.Locked.GENERAL) "General questions only. Your chats need the phone to be unlocked" else "Nothing until you unlock the phone", R.drawable.gcai_glyph_locked,
            Modifier.clickable(role = Role.Button) { choosing = true }.testTag("hey-locked"), more)
        line()
        Setting("Hold the power button", if (assistant) "Opens GoreeCloud AI without calling it" else "Opens another assistant. Tap to choose GoreeCloud AI", R.drawable.gcai_glyph_power, Modifier.clickable(role = Role.Button) { chooseAssistant() }.testTag("hey-power"), more)
        line()
        Setting("Voice", LocalConfiguration.current.locales[0].getDisplayLanguage(Locale.ENGLISH) + ", the phone's own voice", R.drawable.gcai_glyph_speaker, Modifier.clickable(role = Role.Button) { android("com.android.settings.TTS_SETTINGS", Settings.ACTION_SETTINGS) }.testTag("hey-voice"), more)
        line()
        Text("The call is recognized on this phone. Nothing before it is kept or sent. Android shows a green dot while the microphone is on.",
            fontSize = 15.sp, lineHeight = 22.sp, color = p.soft, modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 24.dp))
        failure?.let { Text(it, fontSize = 15.sp, lineHeight = 22.sp, color = p.danger, modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 18.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
    }
    if (choosing) Sheet("hey-locked-sheet", { choosing = false }) {
        SheetTitle("On the locked screen")
        Column(Modifier.selectableGroup()) { HeyRules.Locked.entries.forEach { one -> Pick(one.said, if (one == HeyRules.Locked.GENERAL) "Anybody near the phone can ask. It knows nothing about you and stops at your daily limit" else "Calls are ignored. The power button asks you to unlock first",
            one == locked, "hey-locked-" + one.name.lowercase()) { Hey.choose(this@HeyPage, one); turned++; choosing = false } } }
    }
}

@Composable
private fun Said(title: String, detail: String, modifier: Modifier) = Column(modifier) {
    Text(title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = palette.text)
    if (detail.isNotEmpty()) Text(detail, fontSize = 15.sp, lineHeight = 21.sp, color = palette.soft)
}
