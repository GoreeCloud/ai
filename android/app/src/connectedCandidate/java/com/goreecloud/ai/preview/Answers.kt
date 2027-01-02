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
import com.goreecloud.interactiveui.InteractiveUiException
import com.goreecloud.interactiveui.Interface
import com.goreecloud.interactiveui.Reply
import com.goreecloud.interactiveui.ReplyPart
import com.goreecloud.interactiveui.Status
import com.goreecloud.interactiveui.compose.InterfaceColors
import com.goreecloud.interactiveui.compose.InterfaceView

/**
 * Small tools inside replies, made with InteractiveUI. They run on this phone. No action outside
 * a tool is registered here, so a tool can never send, save or change anything. The app keeps what
 * was entered with a saved chat; it never goes to a model.
 */
internal class Answers {
    private val core by lazy { InteractiveUi() }
    private val kept = LinkedHashMap<String, Answer>()
    private var writing: Answer? = null
    /** What was entered in replies that are not open now: on an earlier visit, or before one made room. */
    private val earlier = LinkedHashMap<String, List<String>>()
    private var saved: Map<String, List<String>> = emptyMap()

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
        if (earlier.isNotEmpty() && answer.hasTools()) earlier.remove(ToolInput.key(text))?.let(answer::restore)
        kept[text] = answer
        if (kept.size > MOST) kept.keys.first().let { oldest ->
            kept.remove(oldest)?.let { gone -> gone.entered()?.let { earlier[ToolInput.key(oldest)] = it }; gone.close() }
        }
        return answer
    }

    /** Another chat was opened, so nothing entered here may stay. */
    fun clear() = open(emptyMap())

    /** A saved chat was opened, with what was entered in it before. */
    fun open(entered: Map<String, List<String>>) {
        writing?.close(); writing = null
        kept.values.forEach { it.close() }; kept.clear()
        earlier.clear(); earlier.putAll(entered)
        saved = entered
        round++
    }

    /** The same chat is drawn anew. */
    fun again() { val now = entered(); val before = saved; open(now); saved = before }

    private fun entered(): Map<String, List<String>> {
        val all = LinkedHashMap(earlier)
        for ((text, answer) in kept) answer.entered()?.let { all[ToolInput.key(text)] = it }
        return all
    }

    /** What was entered in this chat, if it is not what was saved last. */
    fun unsaved(): Map<String, List<String>>? = entered().takeIf { it != saved }?.also { saved = it }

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

    private val tools: List<Interface> get() = parts.filterIsInstance<ReplyPart.Interactive>().map { it.ui }
    fun hasTools() = parts.any { it is ReplyPart.Interactive }
    /** How its tools were before anybody touched them. */
    private var untouched = emptyList<String>()

    private fun read(tool: Interface) = try { if (tool.status == Status.Ready) tool.saveInput() else "" } catch (_: InteractiveUiException) { "" }

    /** One text for each tool, or null when everything is as it was at first. */
    fun entered(): List<String>? = if (!done) null else tools.map(::read).takeIf { it != untouched }

    /** InteractiveUI checks every value again. What does not fit is left out, and that tool starts fresh. */
    fun restore(entered: List<String>) {
        val here = tools
        if (here.size == entered.size) here.zip(entered).forEach { (tool, text) ->
            if (text.isNotEmpty()) try { tool.restoreInput(text) } catch (_: InteractiveUiException) { }
        }
    }

    fun show(text: String, done: Boolean) {
        if (this.done || !text.startsWith(source)) return
        if (text.length > source.length) reply.push(text.substring(source.length))
        source = text
        if (done) { this.done = true; reply.end() }
        parts = reply.parts
        if (done) untouched = tools.map(::read)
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
    val app = androidx.activity.compose.LocalActivity.current as? ConnectedChatActivity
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
