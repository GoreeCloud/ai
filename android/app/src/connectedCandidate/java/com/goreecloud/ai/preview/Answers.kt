package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.goreecloud.interactiveui.InteractiveUi
import com.goreecloud.interactiveui.Reply
import com.goreecloud.interactiveui.ReplyPart
import com.goreecloud.interactiveui.compose.InterfaceColors
import com.goreecloud.interactiveui.compose.InterfaceView

/**
 * Small tools inside replies, made with InteractiveUI. They run on this phone. No action outside
 * a tool is registered here, so a tool can never send, save or change anything.
 */
internal class Answers {
    private val core by lazy { InteractiveUi() }
    private val kept = LinkedHashMap<String, Answer>()
    private var writing: Answer? = null

    /** Changes when everything was closed, so that nothing on screen uses a closed tool. */
    var round by mutableIntStateOf(0)
        private set

    /** What a model must know to write one. Sent only when the person asked for one or has this on for every message. */
    fun guide(): String = core.guide()

    /** The reply being written. It only ever grows. */
    fun written(text: String): Answer {
        writing?.let { if (text.startsWith(it.source)) return it else it.close() }
        return Answer(core.readReply()).also { writing = it }
    }

    /** A complete reply. One that was just written keeps what the person already entered. */
    fun complete(text: String): Answer {
        kept.remove(text)?.let { kept[text] = it; return it }
        val answer = writing?.takeIf { text.startsWith(it.source) } ?: Answer(core.readReply())
        if (answer === writing) writing = null
        answer.show(text, done = true)
        kept[text] = answer
        if (kept.size > MOST) kept.remove(kept.keys.first())?.close()
        return answer
    }

    /** Another chat was opened, so nothing entered here may stay. */
    fun clear() {
        writing?.close(); writing = null
        kept.values.forEach { it.close() }; kept.clear()
        round++
    }

    companion object {
        /** More than fit on any screen, so one that is visible is never closed. */
        private const val MOST = 32
        private val TOOL = Regex("^ {0,3}(?:`{3,}|~{3,})[ \\t]*iui\\b", RegexOption.MULTILINE)
        fun hasTool(text: String) = TOOL.containsMatchIn(text)
    }
}

/** One reply, divided into its text and its tools. Used from the main thread. */
@Stable
internal class Answer(private val reply: Reply) {
    var source = ""
        private set
    private var done = false
    var parts by mutableStateOf<List<ReplyPart>>(emptyList())
        private set

    fun show(text: String, done: Boolean) {
        if (this.done || !text.startsWith(source)) return
        if (text.length > source.length) reply.push(text.substring(source.length))
        source = text
        if (done) { this.done = true; reply.end() }
        parts = reply.parts
    }

    fun close() = reply.close()
}

/** A reply with its tools ready to use, or as plain formatted text while [answers] is null. */
@Composable
internal fun AnswerBody(message: String, answers: Answers?, phase: AnswerPhase, raw: Boolean, modifier: Modifier = Modifier) {
    // While a reply is being written, its next line can still be the start of a tool.
    if (answers == null || raw || (phase == AnswerPhase.COMPLETE && !remember(message) { Answers.hasTool(message) })) {
        if (raw) ReplyBody(message, streaming = phase != AnswerPhase.COMPLETE, raw = true, modifier = modifier)
        else WordsAndFiles(message, streaming = phase != AnswerPhase.COMPLETE, writing = phase == AnswerPhase.WRITING, modifier = modifier)
        return
    }
    val answer = if (phase == AnswerPhase.COMPLETE) remember(answers, answers.round, message) { answers.complete(message) } else {
        answers.written(message).also { LaunchedEffect(it, message, phase) { it.show(message, done = phase == AnswerPhase.STOPPED) } }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        answer.parts.forEachIndexed { index, part ->
            key(index) {
                when (part) {
                    is ReplyPart.Text -> if (part.text.isNotBlank()) WordsAndFiles(part.text.trim('\n'),
                        streaming = phase != AnswerPhase.COMPLETE && index == answer.parts.lastIndex, writing = phase == AnswerPhase.WRITING && index == answer.parts.lastIndex)
                    // A quiet band across the page shows where a tool begins and ends.
                    is ReplyPart.Interactive -> Box(Modifier.edgeToEdge(24.dp).background(palette.glass.band).padding(horizontal = 24.dp, vertical = 22.dp).testTag("connected-tool")) {
                        InterfaceView(part.ui, colors = InterfaceColors(success = palette.action, warning = palette.number, danger = palette.danger)) }
                }
            }
        }
    }
}

/** Words as words, and every finished file as a row of its own. */
@Composable
private fun WordsAndFiles(text: String, streaming: Boolean, writing: Boolean, modifier: Modifier = Modifier) {
    val pieces = remember(text) { if (text.contains("```") || text.contains("~~~")) MadeFile.split(text) else emptyList() }
    if (pieces.none { it.file != null }) { ReplyBody(text, streaming = streaming, raw = false, modifier = modifier); return }
    val app = androidx.compose.ui.platform.LocalContext.current as? ConnectedChatActivity
    Column(modifier.fillMaxWidth()) {
        pieces.forEachIndexed { index, piece ->
            key(index) {
                val file = piece.file
                if (file == null) ReplyBody(piece.words.trim('\n'), streaming = streaming && index == pieces.lastIndex, raw = false, modifier = Modifier.padding(top = if (index > 0) 12.dp else 0.dp, bottom = 4.dp))
                else MadeFileRow(file, writing && index == pieces.lastIndex, last = pieces.getOrNull(index + 1)?.file == null, keep = app?.let { it::keepFile })
            }
        }
    }
}

internal enum class AnswerPhase { WRITING, STOPPED, COMPLETE }

/** Reaches past the page's side margins to both edges. */
internal fun Modifier.edgeToEdge(margin: Dp) = layout { measurable, constraints ->
    val extra = margin.roundToPx()
    val wide = constraints.maxWidth + extra * 2
    val placed = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, placed.height) { placed.place(-extra, 0) }
}
