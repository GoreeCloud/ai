package com.goreecloud.ai.preview

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * One thing that was really done for a reply. A chat has no second page for this: the work stands under the name of who
 * answers, on a slim line, and folds into one line when it is over. Nothing in here is guessed or made up for looks.
 */
internal class Step(val icon: Int, val title: String, val detail: String, val state: State, val use: ToolUse? = null) {
    enum class State { DONE, NOW, TROUBLE,
        /** The line ended here. */
        LOST }

    companion object {
        /** What is known of a reply. [files] of the project went to the model with the message. */
        fun of(files: Int, used: List<ToolUse>): List<Step> =
            listOfNotNull(if (files == 0) null else Step(R.drawable.gcai_glyph_files, if (files == 1) "Read 1 project file" else "Read $files project files", "", State.DONE)) + used.map { one ->
                Step(icon(one.server), one.tool, one.server + ", " + one.outcome.said + if (one.problem && one.reached() && one.outcome != ToolUse.Outcome.FAILED) ", reported a problem" else "",
                    if (one.reached() && !one.problem && one.outcome != ToolUse.Outcome.FAILED) State.DONE else State.TROUBLE, one)
            }

        private fun icon(server: String) = ToolService.entries.firstOrNull { server.startsWith(it.label) }?.icon ?: R.drawable.gcai_glyph_tools

        /** "3 steps in 12.4 s", and without the time when nobody measured it. */
        fun counted(count: Int, time: String) = (if (count == 1) "1 step" else "$count steps") + if (time.isEmpty()) "" else " in $time"
    }
}

/** Who answers. The same for every reply, so that a chat reads as a conversation with one app, whichever model is behind it. */
@Composable
internal fun AnswerHead(name: String, status: String = "", icon: Int? = null) {
    val p = palette
    Row(Modifier.fillMaxWidth().heightIn(min = 28.dp).padding(bottom = 6.dp).testTag("answer-head"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(NODE), contentAlignment = Alignment.Center) { if (icon == null) Mark(22) else Glyph(icon, p.quiet, size = 21) }
        Text(name, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp).weight(1f, fill = false))
        if (status.isNotEmpty()) Text(status, style = rowDetail, color = p.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
    }
}

private val NODE = 26.dp

/**
 * The work for one reply. [key] is the reply itself: two chats may number theirs the same. While it [runs] every step is in view. Afterwards it is one line that opens, except for what went
 * wrong: that stays in view. Without any step there is nothing to show, and no empty line either.
 */
@Composable
internal fun Activity(key: Any, steps: List<Step>, runs: Boolean, time: String = "") {
    if (steps.isEmpty()) return
    var open by remember(key) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).animateContentSize().testTag("activity")) {
        if (runs) { Steps(steps); return@Column }
        val p = palette
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "Fold the steps" else "Show the steps") { open = !open }.semantics { stateDescription = if (open) "Open" else "Folded" }
            .testTag("tools-asked").heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Node(if (steps.any { it.state == Step.State.TROUBLE }) R.drawable.gcai_glyph_info else R.drawable.gcai_glyph_check, Step.State.DONE)
            Text(Step.counted(steps.size, time), style = rowDetail.copy(fontWeight = FontWeight.Medium), color = p.soft, modifier = Modifier.weight(1f, fill = false).padding(start = 12.dp, end = 8.dp))
            Glyph(R.drawable.gcai_glyph_expand, p.soft, Modifier.rotate(if (open) 180f else 0f), size = 14)
        }
        if (open) Steps(steps) else steps.filter { it.state == Step.State.TROUBLE }.let { if (it.isNotEmpty()) Steps(it) }
    }
}

@Composable
private fun Node(icon: Int, state: Step.State) {
    val p = palette
    val now = state == Step.State.NOW
    val context = LocalContext.current
    val moving = now && remember { motionAllowed(context) }
    val beat = if (moving) rememberInfiniteTransition(label = "step").animateFloat(0.35f, 1f, infiniteRepeatable(tween(850), RepeatMode.Reverse), label = "step").value else 1f
    if (state == Step.State.LOST) { Box(Modifier.size(NODE).background(p.canvas), contentAlignment = Alignment.Center) { Cut(NODE) }; return }
    Box(Modifier.size(NODE).background(p.canvas, CircleShape).then(if (now) Modifier.border(2.dp, p.quiet.copy(alpha = beat), CircleShape) else Modifier.background(p.tint, CircleShape)), contentAlignment = Alignment.Center) {
        Glyph(icon, if (state == Step.State.TROUBLE) p.danger else p.quiet, Modifier.alpha(if (now) 0.5f + beat / 2 else 1f), size = 15)
    }
}

/** The steps on their line. Each that was sent somewhere opens to show what was sent and what came back. */
@Composable
private fun Steps(steps: List<Step>) {
    val p = palette
    val line = p.quiet.copy(alpha = 0.35f)
    Column(Modifier.fillMaxWidth().testTag("tools-used")) {
        steps.forEachIndexed { index, one ->
            var open by remember(index, one.use?.at) { mutableStateOf(false) }
            val use = one.use
            Column(Modifier.fillMaxWidth().drawBehind {
                // From the middle of the one before to the middle of this one, and on when more follow.
                val x = NODE.toPx() / 2; val middle = 24.dp.toPx()
                val cut = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
                if (index > 0) drawLine(line, Offset(x, 0f), Offset(x, middle), 2.dp.toPx(), pathEffect = cut.takeIf { one.state == Step.State.LOST })
                if (index < steps.lastIndex) drawLine(line, Offset(x, middle), Offset(x, size.height), 2.dp.toPx(), pathEffect = cut.takeIf { steps[index + 1].state == Step.State.LOST })
            }) {
                Row(Modifier.fillMaxWidth().then(if (use == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = if (open) "Hide details" else "Show details") { open = !open })
                    .then(if (one.state == Step.State.NOW) Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite } else Modifier)
                    .testTag(if (one.state == Step.State.NOW) "step-now" else "tool-used").heightIn(min = 48.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 11.dp)) { Node(one.icon, one.state) }
                    Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)) {
                        Text(one.title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (one.state == Step.State.LOST) FontWeight.SemiBold else if (one.state == Step.State.NOW) FontWeight.Medium else FontWeight.Normal, color = p.text)
                        if (one.detail.isNotEmpty()) Text(one.detail, style = rowDetail, color = if (one.state == Step.State.TROUBLE) p.danger else p.soft)
                    }
                    if (use != null) Box(Modifier.padding(top = 17.dp)) { Glyph(R.drawable.gcai_glyph_chevron, p.soft, size = 14) }
                }
                if (open && use != null) SelectionContainer { Column(Modifier.fillMaxWidth().padding(start = NODE + 12.dp, bottom = 10.dp).testTag("tool-used-details")) {
                    Text(if (use.reached()) "Sent" else "Would have been sent", style = MaterialTheme.typography.labelMedium, color = p.soft)
                    Text(use.sent.ifEmpty { "Nothing" }, style = MaterialTheme.typography.bodyMedium, color = p.text)
                    if (use.got.isNotEmpty()) {
                        Text(if (use.reached()) "Came back" else "Why", style = MaterialTheme.typography.labelMedium, color = p.soft, modifier = Modifier.padding(top = 8.dp))
                        Text(use.got, style = MaterialTheme.typography.bodyMedium, color = p.text)
                    }
                } }
            }
        }
    }
}
