package com.goreecloud.ai.preview

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/**
 * One problem report on this phone, kept until the person deletes it. Leaving the app or closing it loses nothing.
 * It is stored in the app's own space, which other apps and backups of the phone cannot read.
 */
internal class ReportDraft(private val app: Context) {
    private val kept = app.getSharedPreferences("gcai.connected.report", Context.MODE_PRIVATE)
    var happened by mutableStateOf(kept.getString("happened", "").orEmpty()); private set
    var before by mutableStateOf(kept.getString("before", "").orEmpty()); private set
    var expected by mutableStateOf(kept.getString("expected", "").orEmpty()); private set
    var details by mutableStateOf(kept.getBoolean("details", false)); private set
    val file = File(File(app.filesDir, "report"), "picture.jpg")
    var picture by mutableStateOf(file.isFile); private set
    /** Counts up with every new picture, so the screen shows the new one. */
    var pictures by mutableIntStateOf(0); private set

    fun writeHappened(words: String) { happened = words.take(ProblemReport.MAX_ANSWER); kept.edit().putString("happened", happened).apply() }
    fun writeBefore(words: String) { before = words.take(ProblemReport.MAX_ANSWER); kept.edit().putString("before", before).apply() }
    fun writeExpected(words: String) { expected = words.take(ProblemReport.MAX_ANSWER); kept.edit().putString("expected", expected).apply() }
    fun addDetails(on: Boolean) { details = on; kept.edit().putBoolean("details", on).apply() }

    fun empty() = happened.isBlank() && before.isBlank() && expected.isBlank() && !picture

    /** Called away from the screen's thread. The picture was made smaller and holds no place or date. */
    fun keepPicture(jpeg: ByteArray) { file.parentFile!!.mkdirs(); file.writeBytes(jpeg) }
    fun pictureKept() { picture = file.isFile; pictures++ }
    fun removePicture() { file.delete(); picture = false }

    fun delete() {
        happened = ""; before = ""; expected = ""; details = false
        // What went wrong last is not part of the report itself and stays for the next one.
        kept.edit().remove("happened").remove("before").remove("expected").remove("details").apply()
        removePicture()
    }

    fun technical(): String = listOfNotNull(
        "GoreeCloud AI " + version() + ", build " + BuildConfig.VERSION_CODE,
        "Android " + Build.VERSION.RELEASE + ", " + device(),
        kept.getString("failed", null)?.let { "Last error: $it" }).joinToString("\n")

    fun written() = ProblemReport(happened, before, expected, if (details) technical() else null)

    companion object {
        fun version() = BuildConfig.VERSION_NAME.removeSuffix("-connected-candidate")
        private fun device(): String {
            val maker = Build.MANUFACTURER.orEmpty().takeUnless { it.equals("unknown", ignoreCase = true) }.orEmpty().replaceFirstChar { it.uppercase() }
            val model = Build.MODEL.orEmpty()
            return if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim()
        }
        /** Keeps the kind of the last failure, one of a fixed set of descriptions. No words of the chat and no address. */
        fun failed(app: Context, failure: LocalTurnController.Failure) =
            app.getSharedPreferences("gcai.connected.report", Context.MODE_PRIVATE).edit().putString("failed", ProblemReport.said(failure)).apply()
    }
}

/** A page with one question and a button that stays in reach. Very large text and low screens scroll as a whole. */
@Composable
private fun ReportFrame(title: String, back: () -> Unit, body: @Composable ColumnScope.() -> Unit, foot: @Composable ColumnScope.() -> Unit) {
    val p = palette
    val large = LocalDensity.current.fontScale > 1.25f
    BoxWithConstraints(Modifier.fillMaxSize().then(pageSides).statusBarsPadding().imePadding()) {
        val together = large || maxHeight < 420.dp
        val moves = rememberScrollState()
        Column(Modifier.fillMaxSize().then(if (together) Modifier.verticalScroll(moves) else Modifier), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 12.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphButton(R.drawable.gcai_glyph_back, "Back", "connected-back", tint = p.text, size = 24, onClick = back)
                Text(title, style = titleLine(24), color = p.text, modifier = Modifier.padding(start = 4.dp).semantics { heading() })
            }
            Column((if (together) Modifier else Modifier.weight(1f).verticalScroll(moves)).testTag("report-page").fillMaxWidth().wrapContentWidth().widthIn(max = 640.dp).fillMaxWidth().padding(bottom = 12.dp), content = body)
            if (!together && moves.canScrollForward) HorizontalDivider(color = p.line)
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 14.dp), content = foot)
        }
    }
}

@Composable
private fun Question(text: String, words: String, tag: String, change: (String) -> Unit) {
    val p = palette
    var on by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 16.dp)) {
        Text(text, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text)
        BasicTextField(words, change, Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 12.dp).heightIn(min = 50.dp).onFocusChanged { on = it.isFocused }.testTag(tag).semantics { contentDescription = text },
            textStyle = TextStyle(fontSize = 17.sp, lineHeight = 25.sp, color = p.text), cursorBrush = SolidColor(p.action), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        HorizontalDivider(thickness = 2.dp, color = if (on) p.action else p.glass.track)
    }
}

/** Three questions, a picture and technical details, each as the person likes. */
@Composable
internal fun ConnectedChatActivity.ReportPage(back: () -> Unit) {
    val p = palette
    val one = report
    var asking by remember { mutableStateOf(false) }
    ReportFrame("What went wrong?", back, body = {
        Question("What happened?", one.happened, "report-happened", one::writeHappened)
        Question("What did you do before?", one.before, "report-before", one::writeBefore)
        Question("What did you expect?", one.expected, "report-expected", one::writeExpected)
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { chooseReportPicture() }.testTag("report-picture").heightIn(min = 68.dp).padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.gcai_glyph_image, p.action, size = 26)
            Text(if (one.picture) "Change the picture" else "Add a picture", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.weight(1f).padding(horizontal = 16.dp))
            if (one.picture) GlyphButton(R.drawable.gcai_glyph_trash, "Remove the picture", "report-picture-remove") { one.removePicture() }
            else Text("None", fontSize = 15.sp, lineHeight = 20.sp, color = p.soft, modifier = Modifier.padding(end = 12.dp))
        }
        reportProblem?.let { Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = p.danger, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) }
        HorizontalDivider(color = p.line)
        Row(Modifier.fillMaxWidth().toggleable(one.details, role = Role.Switch, onValueChange = one::addDetails).testTag("report-details").padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 18.dp)) {
                Text("Add technical details", fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                Text("App and Android version, phone model, and the kind of the last error. Never chats, keys or addresses.", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.padding(top = 3.dp))
            }
            Switch(checked = one.details, onCheckedChange = null)
        }
        if (!one.empty()) TextButton({ asking = true }, Modifier.padding(start = 12.dp).heightIn(min = 48.dp).testTag("report-delete")) { Text("Delete this report", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.danger) }
    }, foot = {
        GuideButton("Read it first", "report-read", enabled = one.happened.isNotBlank()) { openPage(ConnectedChatActivity.Page.REPORT_READ) }
    })
    if (asking) AlertDialog(onDismissRequest = { asking = false }, title = { Text("Delete this report?") }, text = { Text("Your words and the picture are removed from this phone. What you already sent stays where you sent it.") },
        confirmButton = { TextButton({ asking = false; one.delete(); reportProblem = null }, Modifier.testTag("report-delete-yes")) { Text("Delete") } },
        dismissButton = { TextButton({ asking = false }) { Text("Cancel") } })
}

@Composable
private fun Part(name: String, words: String) {
    if (words.isEmpty()) return
    Text(name, fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = palette.soft, modifier = Modifier.semantics { heading() })
    Text(words, fontSize = 17.sp, lineHeight = 25.sp, color = palette.text, modifier = Modifier.padding(top = 1.dp, bottom = 15.dp))
}

/** Everything that would leave the phone, and nothing else. */
@Composable
internal fun ConnectedChatActivity.ReportReadPage(back: () -> Unit) {
    val p = palette
    val one = report
    val written = remember(one.happened, one.before, one.expected, one.details) { one.written() }
    ReportFrame("This is the whole report", back, body = {
        // First, so that nobody misses it when the report is long.
        if (written.covered) Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 6.dp).testTag("report-covered"), verticalAlignment = Alignment.CenterVertically) {
            Glyph(R.drawable.gcai_glyph_shield, p.action, size = 20)
            Text("Something that looks like a key or an address was left out.", fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.padding(start = 12.dp))
        }
        SelectionContainer {
            Column(Modifier.fillMaxWidth().padding(top = 10.dp).background(p.raised).testTag("report-text").padding(start = 24.dp, end = 24.dp, top = 22.dp, bottom = 7.dp)) {
                Part("What happened", written.happened); Part("Before that", written.before); Part("Expected", written.expected); Part("Technical details", written.details)
                if (one.picture) {
                    val image by produceState<ImageBitmap?>(null, one.pictures) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { Pictures.show(one.file.readBytes(), 900) } catch (_: Exception) { null } } }
                    Text("Picture", fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = p.soft, modifier = Modifier.semantics { heading() })
                    image?.let { Image(it, contentDescription = "The picture in this report", contentScale = ContentScale.Fit, alignment = Alignment.TopStart, modifier = Modifier.padding(top = 6.dp, bottom = 15.dp).heightIn(max = 260.dp).testTag("report-image")) }
                }
            }
        }
        TextButton(back, Modifier.padding(start = 12.dp, top = 8.dp).heightIn(min = 48.dp).testTag("report-change")) {
            Glyph(R.drawable.gcai_glyph_edit, p.action, size = 20)
            Text("Change something", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.action, modifier = Modifier.padding(start = 10.dp))
        }
        reportProblem?.let { Text(it, fontSize = 15.sp, lineHeight = 21.sp, color = p.danger, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).testTag("report-problem")) }
    }, foot = {
        Button({ sendReport() }, Modifier.fillMaxWidth().heightIn(min = 58.dp).testTag("report-send"), shape = CircleShape, colors = quietButton()) {
            Glyph(R.drawable.gcai_glyph_share, p.onAction, size = 22); Text("Send with another app", fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 10.dp))
        }
        OutlinedButton({ postReport() }, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 58.dp).testTag("report-post"), shape = CircleShape, border = androidx.compose.foundation.BorderStroke(2.dp, p.glass.track)) {
            Glyph(R.drawable.gcai_glyph_globe, p.text, size = 22); Text("Post on GitHub, in public", fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = p.text, modifier = Modifier.padding(start = 10.dp))
        }
        Text("GitHub opens with the text filled in, and you post it there yourself. " + (if (one.picture) "Add the picture there too. " else "") + "The report stays here until you delete it.",
            fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.padding(top = 14.dp))
    })
}

/** Hands the report to an app that the person picks. Nothing is said about whether it was sent, because this app cannot know. */
private fun ConnectedChatActivity.sendReport() {
    val written = report.written()
    val send = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_SUBJECT, "Problem with GoreeCloud AI: " + written.title()).putExtra(Intent.EXTRA_TEXT, written.text())
    try {
        if (report.picture) {
            val picture = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.photos", report.file)
            send.setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, picture).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).clipData = ClipData.newRawUri(null, picture)
        } else send.type = "text/plain"
        startActivity(Intent.createChooser(send, "Send report")); reportProblem = null
    } catch (_: RuntimeException) { reportProblem = "This phone has no app that can take the report." }
}

private fun ConnectedChatActivity.postReport() {
    val link = report.written().link()
    if (link == null) { reportProblem = "This report is too long to fill in on GitHub. Make it shorter, or send it with another app."; return }
    openOutside(link)
}

/** Opens a page of the project in the phone's browser. */
internal fun ConnectedChatActivity.openOutside(link: String) {
    reportProblem = try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)); null } catch (_: RuntimeException) { "This phone has no browser to open the page." }
}
