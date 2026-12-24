package com.goreecloud.ai.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.goreecloud.interactiveui.InteractiveUi
import com.goreecloud.interactiveui.Reply
import com.goreecloud.interactiveui.ReplyPart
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

    /** What a model must know to write one. Sent with a message only while the person has this on. */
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
        ReplyBody(message, streaming = phase != AnswerPhase.COMPLETE, raw = raw, modifier = modifier)
        return
    }
    val answer = if (phase == AnswerPhase.COMPLETE) remember(answers, answers.round, message) { answers.complete(message) } else {
        answers.written(message).also { LaunchedEffect(it, message, phase) { it.show(message, done = phase == AnswerPhase.STOPPED) } }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        answer.parts.forEachIndexed { index, part ->
            key(index) {
                when (part) {
                    is ReplyPart.Text -> if (part.text.isNotBlank()) ReplyBody(part.text,
                        streaming = phase != AnswerPhase.COMPLETE && index == answer.parts.lastIndex, raw = false)
                    // The frame shows where a tool begins and ends.
                    is ReplyPart.Interactive -> Box(Modifier.fillMaxWidth().clip(FRAME).background(palette.canvas)
                        .border(1.dp, palette.line, FRAME).padding(18.dp).testTag("connected-tool")) { InterfaceView(part.ui) }
                }
            }
        }
    }
}

internal enum class AnswerPhase { WRITING, STOPPED, COMPLETE }

private val FRAME = RoundedCornerShape(20.dp)
