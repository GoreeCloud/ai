package com.goreecloud.ai.preview

import android.media.MediaPlayer
import android.view.Surface
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

private val veil = Color(0xB809281C)

/** Loudness along a sound. What was already heard is strong, the rest pale. Bars that are not known yet are dots. */
@Composable
internal fun Wave(levels: FloatArray, color: Color, rest: Color, done: Float, modifier: Modifier) = Canvas(modifier) {
    if (levels.isEmpty()) return@Canvas
    val step = size.width / levels.size
    val thick = step * 0.56f
    levels.forEachIndexed { i, level ->
        val tall = (size.height * level).coerceIn(thick, size.height)
        drawRoundRect(if ((i + 0.5f) / levels.size <= done) color else rest, Offset(i * step + (step - thick) / 2, (size.height - tall) / 2), Size(thick, tall), CornerRadius(thick / 2))
    }
}

/** The evergreen diamond around a control, as on the message box. */
@Composable
internal fun DiamondButton(icon: Int, name: String, tag: String, size: Int, ground: Color, on: Color, glyph: Int = (size * 0.42f).toInt(), enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(size.dp).diamond(ground).testTag(tag)) {
        Icon(painterResource(icon), contentDescription = name, tint = on, modifier = Modifier.size(glyph.dp))
    }

@Composable
private fun PlaySign(size: Int, modifier: Modifier = Modifier) = Box(modifier.size(size.dp).background(veil, CircleShape), contentAlignment = Alignment.Center) {
    Glyph(R.drawable.gcai_glyph_play, Color.White, size = (size * 0.45f).toInt()) }

/** A video waiting in the message box. */
@Composable
internal fun ConnectedChatActivity.VideoTile(what: Attachment) = Box(Modifier.size(104.dp, 84.dp).clip(RoundedCornerShape(18.dp))
    .clickable(role = Role.Button, onClickLabel = "Play video") { viewing = null to what }.testTag("attached-video")) {
    Picture(null, what, Modifier.fillMaxSize(), large = false)
    PlaySign(40, Modifier.align(Alignment.Center))
    Text(what.size(), fontSize = 13.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
        modifier = Modifier.align(Alignment.BottomStart).padding(8.dp, 6.dp).background(veil, RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
}

/** A sound waiting in the message box. Tap to hear it. */
@Composable
internal fun ConnectedChatActivity.SoundTile(what: Attachment) {
    val p = palette
    val here = player.on == what.id
    LaunchedEffect(what.id) { loadWave(null, what) }
    Column(Modifier.size(132.dp, 84.dp).clip(RoundedCornerShape(18.dp)).background(if (p.dark) Color(0x1FFFFFFF) else Color.White)
        .clickable(role = Role.Button, onClickLabel = if (here && player.playing) "Pause" else "Play sound") { hear(null, what) }.testTag("attached-sound").padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Wave(remember(waves[what.id]) { thin(waves[what.id], 20) }, p.action, p.glass.soft.copy(alpha = 0.45f), if (here) player.part else 1f, Modifier.fillMaxWidth().height(30.dp))
        Row {
            Text(what.name.substringBeforeLast('.').ifBlank { what.name }, style = rowDetail, color = p.glass.soft, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Text(", " + what.size(), style = rowDetail, color = p.glass.soft, maxLines = 1)
        }
    }
}

/** The first page of a PDF that goes along as pictures. */
@Composable
internal fun ConnectedChatActivity.PageTile(what: Attachment) = Picture(null, what, Modifier.size(62.dp, 84.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, palette.line, RoundedCornerShape(8.dp))
    .clickable(role = Role.Button, onClickLabel = "Open page") { viewing = null to what }.testTag("attached-page"), large = false)

private fun thin(levels: FloatArray?, bars: Int) = if (levels == null) FloatArray(bars) else FloatArray(bars) { i -> levels[i * levels.size / bars] }

/** A sound that was sent. */
@Composable
internal fun ConnectedChatActivity.SoundBubble(chat: String?, what: Attachment) {
    val p = palette
    val here = player.on == what.id
    LaunchedEffect(what.id) { loadWave(chat, what) }
    Row(Modifier.clip(RoundedCornerShape(24.dp)).background(p.tint).clickable(role = Role.Button, onClickLabel = if (here && player.playing) "Pause" else "Play") { hear(chat, what) }
        .semantics { contentDescription = "Sound, " + what.size() }.testTag("given-sound").padding(horizontal = 18.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (here && player.playing) R.drawable.gcai_glyph_pause else R.drawable.gcai_glyph_play, p.text, size = 18)
        if (what.id in missing) Text("Not on this phone", style = rowDetail, color = p.soft, modifier = Modifier.padding(horizontal = 12.dp))
        else Wave(remember(waves[what.id]) { thin(waves[what.id], 26) }, p.text, p.text.copy(alpha = 0.3f), if (here) player.part else 1f, Modifier.padding(horizontal = 12.dp).size(150.dp, 26.dp))
        Text(if (here && player.millis > 0) Attachment.time(player.millis / 1000) else what.size(), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"), color = p.text)
    }
}

/** A video that was sent. */
@Composable
internal fun ConnectedChatActivity.VideoInChat(chat: String?, what: Attachment) {
    val shape = what.height / 100f
    val wide = if (shape >= 1f) 236f else (300f * shape).coerceIn(130f, 236f)
    Box(Modifier.size(wide.dp, (wide / shape).coerceIn(110f, 300f).dp).clip(RoundedCornerShape(24.dp)).clickable(role = Role.Button, onClickLabel = "Play video") { viewing = chat to what }.testTag("given-video")) {
        Picture(chat, what, Modifier.fillMaxSize(), large = true)
        if (what.id !in missing) PlaySign(40, Modifier.align(Alignment.Center))
    }
}

/** An answer being read aloud. */
@Composable
internal fun ConnectedChatActivity.PlayerBar() {
    val p = palette
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).heightIn(min = 54.dp).testTag("player"), verticalAlignment = Alignment.CenterVertically) {
        DiamondButton(if (player.playing) R.drawable.gcai_glyph_pause else R.drawable.gcai_glyph_play, if (player.playing) "Pause" else "Go on", "player-toggle", 50, p.action, p.onAction) { player.toggle() }
        Wave(player.levels, p.action, p.soft.copy(alpha = 0.45f), player.part, Modifier.weight(1f).padding(horizontal = 12.dp).height(26.dp))
        Text(Attachment.time(player.millis / 1000), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"), color = p.soft)
        val speed = (if (player.speed % 1f == 0f) player.speed.toInt().toString() else player.speed.toString()) + "×"
        TextButton(onClick = { player.faster() }, contentPadding = PaddingValues(horizontal = 6.dp), modifier = Modifier.padding(start = 6.dp).widthIn(min = 48.dp).semantics { contentDescription = "Speed $speed" }.testTag("player-speed")) {
            Text(speed, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.text) }
    }
}

// ---------------------------------------------------------------- Speaking a message

/** Takes the place of the text field while the microphone is open, and until what was said is sent or thrown away. */
@Composable
internal fun ConnectedChatActivity.SpeakingBox(target: Long?) {
    val p = palette
    val words = ear.makesWords == true
    Column(Modifier.fillMaxWidth().testTag("speaking")) {
        val typed = draft.text.trim()
        val heard = ear.settled.isNotEmpty() || ear.fresh.isNotEmpty()
        Text(if (!heard) buildAnnotatedString { withStyle(SpanStyle(color = p.glass.soft)) { append(if (!ear.hearing) "Not listening any more" else if (words) "Say what you want to ask" else "Recording") } } else buildAnnotatedString {
            if (typed.isNotEmpty()) append("$typed ")
            append(ear.settled)
            if (ear.fresh.isNotEmpty()) withStyle(SpanStyle(color = p.glass.soft)) { append((if (ear.settled.isEmpty()) "" else " ") + ear.fresh) }
        }, style = TextStyle(fontSize = 19.sp, lineHeight = 28.sp), color = p.text, maxLines = 6, overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.fillMaxWidth().clickable(enabled = heard, role = Role.Button, onClickLabel = "Edit the words") { editSpoken() }.padding(horizontal = 24.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("speaking-words"))
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            val shown = ear.levels.takeLast(38)
            Wave(FloatArray(46) { shown.getOrElse(it) { 0f } }, p.action, p.glass.soft.copy(alpha = 0.45f), shown.size / 46f, Modifier.weight(1f).height(40.dp))
            Text(Attachment.time(ear.seconds.toInt()), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum"), color = p.text, modifier = Modifier.padding(start = 14.dp))
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { ear.close() }, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("speaking-discard")) {
                Glyph(R.drawable.gcai_glyph_close, p.text, size = 20)
                Text("Discard", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = p.text, modifier = Modifier.padding(start = 9.dp))
            }
            Spacer(Modifier.weight(1f))
            val able = !(own() && !heard) && !ear.finishing && ear.seconds > 0.4f && !diskBusy
            if (heard && !own()) TextButton(onClick = { sendSound(target) }, enabled = able, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.heightIn(min = 48.dp).testTag("speaking-sound")) {
                Text("Send the sound", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = p.action) }
            DiamondButton(R.drawable.gcai_glyph_send, if (heard) "Send the words" else "Send the sound", "speaking-send", 58, if (able) p.action else p.glass.soft.copy(alpha = 0.16f), if (able) p.onAction else p.glass.soft, 24, able) { sendSpoken(target) }
        }
        Text(when {
            ear.finishing -> "Working out the last words"
            words -> "Turned into words on this phone"
            ear.makesWords == false && own() -> "This phone cannot make words, and your server needs them"
            ear.makesWords == false -> "This phone cannot make words, so the sound is sent"
            else -> " "
        }, style = rowDetail, color = p.glass.soft, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 6.dp))
    }
}

// ---------------------------------------------------------------- Watching a video

/** Plays from memory, so nothing unencrypted is written to be watched. */
@Composable
internal fun ConnectedChatActivity.VideoScreen(chat: String?, what: Attachment, modifier: Modifier) {
    var bytes by remember(what.id) { mutableStateOf<ByteArray?>(null) }
    var film by remember(what.id) { mutableStateOf<MediaPlayer?>(null) }
    var going by remember(what.id) { mutableStateOf(false) }
    var part by remember(what.id) { mutableFloatStateOf(0f) }
    var broken by remember(what.id) { mutableStateOf(false) }
    LaunchedEffect(what.id) { player.stop(); content(chat, what) { if (it == null) broken = true else bytes = it } }
    LaunchedEffect(film, going) { while (going) { film?.let { try { part = it.currentPosition / it.duration.coerceAtLeast(1).toFloat() } catch (_: IllegalStateException) { } }; delay(60) } }
    DisposableEffect(what.id) { onDispose { film?.release(); film = null } }
    Box(modifier.clickable(role = Role.Button, onClickLabel = if (going) "Pause" else "Play") { film?.let { if (going) it.pause() else it.start(); going = !going } }.testTag("video-screen"), contentAlignment = Alignment.Center) {
        val held = bytes
        if (broken) Text("This video cannot be played on this phone.", color = Color.White, modifier = Modifier.padding(24.dp))
        else if (held != null) AndroidView(modifier = Modifier.aspectRatio(what.height / 100f), factory = { context ->
            TextureView(context).apply { surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                    val surface = Surface(texture)
                    film?.let { it.setSurface(surface); return }
                    val next = MediaPlayer()
                    try {
                        next.setDataSource(Memory(held))
                        next.setSurface(surface)
                        next.setOnCompletionListener { going = false; part = 1f }
                        next.setOnPreparedListener { it.start(); going = true }
                        next.setOnErrorListener { _, _, _ -> broken = true; true }
                        next.prepareAsync()
                        film = next
                    } catch (_: Exception) { next.release(); broken = true }
                }
                override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) { }
                override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { try { film?.setSurface(null) } catch (_: IllegalStateException) { }; return true }
                override fun onSurfaceTextureUpdated(texture: SurfaceTexture) { }
            } }
        })
        if (!going && !broken) PlaySign(64)
        if (!broken) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).safeDrawingPadding().padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Attachment.time((part * what.width).toInt()), style = rowDetail.copy(fontFeatureSettings = "tnum"), color = Color.White)
            Box(Modifier.weight(1f).padding(horizontal = 14.dp).height(4.dp).clip(CircleShape).background(Color(0x59FFFFFF))) { Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).fillMaxHeight().background(Color.White)) }
            Text(what.size(), style = rowDetail.copy(fontFeatureSettings = "tnum"), color = Color.White)
        }
    }
}
