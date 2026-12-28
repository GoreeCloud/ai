package com.goreecloud.ai.preview

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Makes the files of replies and lends one to another app when the person opens or shares it. */
internal object MadeFiles {
    /** [bytes] is null when there is nothing in the block that this kind of file can hold. */
    class Ready(val bytes: ByteArray?, val said: String)
    private val kept = object : android.util.LruCache<MadeFile, Ready>(8_000_000) { override fun sizeOf(key: MadeFile, value: Ready) = (value.bytes?.size ?: 0) + key.text.length * 2 + 1 }
    fun known(file: MadeFile): Ready? = kept.get(file)

    fun make(file: MadeFile): Ready = known(file) ?: try {
        if (file.type == MadeFile.Type.PDF) {
            val draft = file.draft(); val blocks = Doc.read(draft.body)
            if (blocks.isEmpty() && draft.title.isEmpty()) Ready(null, EMPTY) else PaperPages.draw(draft.title, blocks).let { Ready(it.bytes, MadeFile.many(it.pages, "page")) }
        } else file.make()?.let { Ready(it.bytes, it.said) } ?: Ready(null, if (file.type == MadeFile.Type.EXCEL && file.text.isNotEmpty()) "There is no table in it. Ask for it again." else EMPTY)
    } catch (_: IOException) { Ready(null, "It could not be made. Ask for it again.") } catch (_: RuntimeException) { Ready(null, "It could not be made. Ask for it again.") }
        .also { kept.put(file, it) }
    private const val EMPTY = "It is empty. Ask for it again."

    /** Copies for other apps live in a folder of this app. Android lends them one by one, and after a day they go. */
    private fun folder(context: Context) = File(context.applicationContext.cacheDir, "made")
    fun lend(context: Context, file: MadeFile, bytes: ByteArray): android.net.Uri {
        val place = File(folder(context), UUID.randomUUID().toString()).apply { if (!mkdirs()) throw IOException("No room") }
        val copy = File(place, file.name()); copy.writeBytes(bytes)
        return androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".photos", copy)
    }
    fun forget(context: Context, before: Long = System.currentTimeMillis() - DAY) { folder(context).listFiles()?.forEach { if (it.lastModified() <= before) it.deleteRecursively() } }
    private const val DAY = 86_400_000L

    /** Null when it worked, and otherwise what to tell the person. */
    fun open(context: Context, file: MadeFile, bytes: ByteArray): String? = go(context, file, bytes) { uri ->
        Intent(Intent.ACTION_VIEW).setDataAndType(uri, file.type.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    fun share(context: Context, file: MadeFile, bytes: ByteArray): String? = go(context, file, bytes) { uri ->
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType(file.type.mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, file.name())
            .apply { clipData = android.content.ClipData.newRawUri(file.name(), uri) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null) }
    private fun go(context: Context, file: MadeFile, bytes: ByteArray, how: (android.net.Uri) -> Intent): String? = try { context.startActivity(how(lend(context, file, bytes))); null }
        catch (_: ActivityNotFoundException) { "No app on this phone opens ${file.type.label} files. You can keep a copy or share it." }
        catch (_: IOException) { "There is no room on this phone for a copy." }
        catch (_: SecurityException) { "That app may not be opened from here." }
}

/** One finished file in a reply: how it looks, what it is, and the two things to do with it. */
@Composable
internal fun MadeFileRow(file: MadeFile, writing: Boolean, last: Boolean, keep: ((MadeFile, ByteArray) -> Unit)?) {
    val p = palette; val context = LocalContext.current
    val ready by produceState(if (file.whole) MadeFiles.known(file) else null, file) { value = if (file.whole) withContext(Dispatchers.Default) { MadeFiles.make(file) } else null }
    var trouble by remember(file) { mutableStateOf<String?>(null) }
    val now = ready; val bytes = now?.bytes
    Column(Modifier.fillMaxWidth().testTag("made-file")) {
        Row(Modifier.fillMaxWidth().padding(vertical = 15.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(104.dp), contentAlignment = Alignment.Center) { FilePicture(file.type) }
            Column(Modifier.weight(1f).padding(start = 18.dp)) {
                Text(file.name(), fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text)
                Text(when {
                    !file.whole -> if (writing) "Being written" else "It was not finished. Ask for it again."
                    now == null -> "Being made"
                    bytes == null -> now.said
                    else -> now.said + ", " + MadeFile.size(bytes.size)
                }, fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.testTag("made-file-said"))
                if (bytes != null) Row(Modifier.offset(x = (-8).dp)) {
                    Do("Open", file, "made-open") { trouble = MadeFiles.open(context, file, bytes) }
                    Do("Share", file, "made-share") { trouble = MadeFiles.share(context, file, bytes) }
                }
            }
        }
        val said = trouble
        if (said != null && bytes != null) Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("made-trouble"), verticalAlignment = Alignment.CenterVertically) {
            Text(said, fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, modifier = Modifier.weight(1f))
            if (keep != null) Do("Keep a copy", file, "made-keep") { keep(file, bytes) }
        }
        if (!last) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
    }
}

@Composable
private fun Do(what: String, file: MadeFile, tag: String, onClick: () -> Unit) = Box(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp).testTag(tag), contentAlignment = Alignment.Center) {
    Text(what, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = palette.action, modifier = Modifier.semantics { contentDescription = what + " " + file.name() }) }

private val sheetGreen = Color(0xFF0E5C40)

/** A small sheet of paper, or a slide. White in the dark too, because that is what comes out. */
@Composable
private fun FilePicture(type: MadeFile.Type) {
    val slide = type == MadeFile.Type.SLIDES
    Canvas(Modifier.size(if (slide) 103.dp else 79.dp, if (slide) 58.dp else 101.dp).shadow(4.dp, RoundedCornerShape(6.dp)).background(if (slide) sheetGreen else Color.White)) {
        val u = size.width / if (slide) 120f else 92f
        fun bar(x: Float, y: Float, w: Float, h: Float, color: Color, round: Float = h / 2) = drawRoundRect(color, Offset(x * u, y * u), Size(w * u, h * u), CornerRadius(round * u))
        when (type) {
            MadeFile.Type.SLIDES -> { bar(12f, 24f, 60f, 8f, Color.White); bar(12f, 38f, 40f, 5f, Color(0xFF9CCDB6)); drawCircle(Lime, 12 * u, Offset(98 * u, 36 * u)) }
            MadeFile.Type.EXCEL -> { bar(8f, 12f, 76f, 14f, sheetGreen, 3f); for (r in 0..4) for (c in 0..2) bar(8f + c * 26, 30f + r * 14, 24f, 12f, if (c == 2) Color(0xFFCFE6DA) else Color(0xFFE6EFEA), 2f) }
            else -> { bar(12f, 14f, 40f, 7f, sheetGreen, 3f); for (i in 0..6) bar(12f, 30f + i * 10, if (i == 2 || i == 6) 54f else 68f, 4f, Color(0xFFB9C9C0)) }
        }
    }
}
