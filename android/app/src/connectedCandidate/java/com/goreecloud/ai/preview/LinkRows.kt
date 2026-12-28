package com.goreecloud.ai.preview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** What the site behind a link says about itself. Kept in memory only, so nothing about it stays on the phone. */
internal object LinkPeek {
    class Seen(val title: String, val picture: Bitmap?)
    private val kept = object : android.util.LruCache<String, Seen>(12_000_000) { override fun sizeOf(key: String, value: Seen) = 500 + (value.picture?.allocationByteCount ?: 0) }
    private val few = Semaphore(3)
    fun known(address: String): Seen? = kept.get(address)
    fun forget() = kept.evictAll()

    /** How the web is reached. Tests put a page of their own here. */
    class Reply(val type: String, val next: String?, val bytes: ByteArray)
    var net: (URI, Int) -> Reply = ::ask

    suspend fun look(address: String): Seen = known(address) ?: few.withPermit { known(address) ?: withContext(Dispatchers.IO) {
        try {
            val (at, page) = follow(URI(address), Links.MAX_PAGE)
            if (!page.type.startsWith("text/html") && !page.type.startsWith("application/xhtml")) Seen("", null) else {
                val set = Regex("charset=\"?([\\w-]+)").find(page.type)?.groupValues?.get(1) ?: Regex("(?i)<meta[^>]{0,200}charset=[\"']?([\\w-]+)").find(String(page.bytes, 0, minOf(page.bytes.size, 2_048), Charsets.ISO_8859_1))?.groupValues?.get(1) ?: "UTF-8"
                val about = Links.about(String(page.bytes, try { charset(set) } catch (_: IllegalArgumentException) { Charsets.UTF_8 }), at)
                Seen(about.title, if (about.picture.isEmpty()) null else try { draw(follow(URI(about.picture), Links.MAX_PICTURE).second) } catch (_: IOException) { null })
            }
        } catch (_: IOException) { Seen("", null) } catch (_: java.net.URISyntaxException) { Seen("", null) } catch (_: RuntimeException) { Seen("", null) }
    }.also { kept.put(address, it) } }

    /** Every step is checked anew, because a page can send the visitor on to somewhere else. */
    private fun follow(from: URI, most: Int): Pair<URI, Reply> {
        var at = from
        repeat(Links.MAX_HOPS + 1) {
            if (!Links.loads(Links.safe(at.toString()))) throw IOException("Not an address to load")
            val reply = net(at, most)
            val next = reply.next ?: return at to reply
            at = at.resolve(next)
        }
        throw IOException("Sent on too often")
    }

    private fun ask(at: URI, most: Int): Reply {
        if (InetAddress.getAllByName(at.host).any { !Links.everybodys(it) }) throw IOException("Not a public computer")
        val line = at.toURL().openConnection() as HttpsURLConnection
        try {
            line.instanceFollowRedirects = false; line.connectTimeout = 6_000; line.readTimeout = 6_000; line.useCaches = false
            line.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; link preview)"); line.setRequestProperty("Accept", if (most == Links.MAX_PAGE) "text/html" else "image/webp,image/jpeg,image/png"); line.setRequestProperty("Accept-Language", "en")
            val code = line.responseCode
            if (code in 300..399) return Reply("", line.getHeaderField("Location") ?: throw IOException("Sent nowhere"), ByteArray(0))
            if (code != 200) throw IOException("No page")
            return Reply(line.contentType.orEmpty().lowercase(), null, line.inputStream.use { read(it, most, most == Links.MAX_PAGE) })
        } finally { line.disconnect() }
    }
    /** The top of a page is enough. A picture that is too large is left out. */
    private fun read(from: InputStream, most: Int, part: Boolean): ByteArray {
        val out = ByteArrayOutputStream(); val some = ByteArray(16_384); val end = System.nanoTime() + 12_000_000_000
        while (true) {
            val n = from.read(some, 0, minOf(some.size, most - out.size() + 1)); if (n < 0) break
            out.write(some, 0, n)
            if (out.size() > most) { if (part) break; throw IOException("Too large") }
            if (System.nanoTime() > end) throw IOException("Too slow")
        }
        return out.toByteArray()
    }
    private fun draw(reply: Reply): Bitmap? {
        if (!Regex("image/(jpeg|png|webp)\\b.*").matches(reply.type)) return null
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(reply.bytes, 0, reply.bytes.size, size)
        if (size.outWidth < 32 || size.outHeight < 32 || size.outWidth.toLong() * size.outHeight > 50_000_000) return null
        var part = 1; while (minOf(size.outWidth, size.outHeight) / (part * 2) >= 260) part *= 2
        return BitmapFactory.decodeByteArray(reply.bytes, 0, reply.bytes.size, BitmapFactory.Options().apply { inSampleSize = part; inPreferredConfig = Bitmap.Config.RGB_565 })
    }
}

/** The links of one message as rows: a picture, the title and the site. [texts] is what the person wrote and tools brought back. */
@Composable
internal fun LinkRows(message: String, texts: () -> List<String>, load: Boolean, mine: Boolean, open: (String) -> Unit) {
    val links = remember(message) { Links.`in`(message) }
    if (links.isEmpty()) return
    val given = remember(message, load) { if (!load) emptySet() else texts().let { all -> links.filter { Links.given(it.address, all) }.mapTo(HashSet()) { it.address } } }
    val p = palette
    Column(Modifier.fillMaxWidth().padding(start = if (mine) 48.dp else 0.dp, top = if (mine) 10.dp else 8.dp).testTag("links")) {
        links.forEachIndexed { index, one ->
            val seen by produceState(LinkPeek.known(one.address), one.address, given) { if (value == null && one.address in given) value = LinkPeek.look(one.address) }
            if (index > 0) HorizontalDivider(color = p.line)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClickLabel = "Open in the browser") { open(one.address) }.testTag("link-row").padding(vertical = if (mine) 6.dp else 13.dp), verticalAlignment = Alignment.CenterVertically) {
                val shape = RoundedCornerShape(16.dp)
                Box(Modifier.size(if (mine) 84.dp else 112.dp, if (mine) 64.dp else 84.dp).clip(shape).background(p.tint), contentAlignment = Alignment.Center) {
                    val picture = seen?.picture
                    if (picture != null) Image(remember(picture) { picture.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Glyph(R.drawable.gcai_glyph_globe, p.quiet, size = if (mine) 26 else 32)
                }
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(seen?.title?.ifEmpty { null } ?: one.title, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold, color = p.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(one.host, fontSize = 15.sp, lineHeight = 21.sp, color = p.soft, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                }
            }
        }
    }
}
