package com.goreecloud.ai.preview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.OptIn
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Bytes held in memory, for Android's own players. Nothing is written to storage to be played. */
internal class Memory(private val bytes: ByteArray) : MediaDataSource() {
    override fun getSize() = bytes.size.toLong()
    override fun close() { }
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position < 0 || position >= bytes.size) return -1
        val count = minOf(size.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), buffer, offset, count)
        return count
    }
}

/**
 * Turns a chosen sound, video or PDF into what goes along with a message, on this phone. Only what can be heard and
 * seen survives: where and when it was recorded, titles, covers and other details stay behind.
 */
internal object Media {
    /** [cut] when it was longer than one message takes, so only its beginning is here. */
    class Read(val what: Attachment, val content: ByteArray, val cut: Boolean)

    private const val MINUTES = 60_000L
    private val sounds = setOf("m4a", "mp3", "wav", "ogg", "oga", "opus", "flac", "aac", "amr", "3ga")
    private val videos = setOf("mp4", "m4v", "mov", "webm", "mkv", "3gp")

    /** Some apps hand over a file without saying what it is, so its name is the second clue. */
    fun kind(type: String?, name: String): String? {
        val end = name.substringAfterLast('.', "").lowercase()
        return when {
            type?.startsWith("audio/") == true -> Attachment.SOUND
            type?.startsWith("video/") == true -> Attachment.VIDEO
            type != null && type != "application/octet-stream" && type != "application/ogg" -> null
            end in sounds -> Attachment.SOUND
            end in videos -> Attachment.VIDEO
            else -> null
        }
    }

    fun sound(context: Context, uri: Uri, name: String): Read {
        val from = MediaExtractor()
        try {
            from.setDataSource(context, uri, null)
            val track = (0 until from.trackCount).firstOrNull { from.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw FileText.Refused("There is no sound in it.")
            from.selectTrack(track)
            val most = Attachment.MAX_SOUND_BYTES - Wav.HEADER
            val pcm = decode(from, from.getTrackFormat(track), most)
            if (pcm.isEmpty()) throw FileText.Refused("There is no sound in it.")
            val wav = Wav.of(pcm, minOf(pcm.size, most))
            return Read(Attachment.sound(name, wav), wav, pcm.size > most)
        } finally { from.release() }
    }

    private fun decode(from: MediaExtractor, format: MediaFormat, most: Int): ByteArray {
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            var out: Wav.Shrinker? = null
            var floats = false
            var allIn = false
            var idle = 0
            val info = MediaCodec.BufferInfo()
            while (idle < 1_000) {
                if (!allIn) {
                    val slot = codec.dequeueInputBuffer(10_000)
                    if (slot >= 0) {
                        val size = from.readSampleData(codec.getInputBuffer(slot)!!, 0)
                        if (size < 0) { codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); allIn = true }
                        else { codec.queueInputBuffer(slot, 0, size, from.sampleTime.coerceAtLeast(0), 0); from.advance() }
                    }
                }
                val ready = codec.dequeueOutputBuffer(info, 10_000)
                if (ready < 0) { if (ready == MediaCodec.INFO_TRY_AGAIN_LATER) idle++; continue }
                idle = 0
                if (info.size > 0) {
                    val made = codec.getOutputFormat(ready)
                    val to = out ?: Wav.Shrinker(made.getInteger(MediaFormat.KEY_SAMPLE_RATE), made.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).also {
                        out = it
                        floats = made.containsKey(MediaFormat.KEY_PCM_ENCODING) && made.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    val buffer = codec.getOutputBuffer(ready)!!.apply { position(info.offset); limit(info.offset + info.size) }.order(ByteOrder.nativeOrder())
                    val samples = if (floats) buffer.asFloatBuffer().let { all -> ShortArray(all.remaining()) { (all.get().coerceIn(-1f, 1f) * 32_767).toInt().toShort() } }
                        else buffer.asShortBuffer().let { all -> ShortArray(all.remaining()).also { all.get(it) } }
                    to.add(samples, samples.size)
                }
                codec.releaseOutputBuffer(ready, false)
                if ((out?.size() ?: 0) > most || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return out?.pcm() ?: ByteArray(0)
            }
            throw IOException("No answer from the decoder")
        } finally { codec.release() }
    }

    /** The first minute at most, 480 lines tall at most. A half-made copy lives in the app's cache only while this runs. */
    fun video(context: Context, uri: Uri, name: String): Read {
        val seen = MediaMetadataRetriever()
        val millis: Long
        val short: Int
        try {
            seen.setDataSource(context, uri)
            fun fact(key: Int) = seen.extractMetadata(key)?.toLongOrNull() ?: 0L
            millis = fact(MediaMetadataRetriever.METADATA_KEY_DURATION)
            short = minOf(fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)).toInt()
        } catch (_: RuntimeException) { throw IOException("Not a video") } finally { seen.release() }
        if (millis < 1 || short < 1) throw FileText.Refused("There is no video in it.")
        val made = File(folder(context), "video.mp4")
        try {
            for (rate in intArrayOf(600_000, 330_000)) {
                smaller(context, uri, made, millis, short, rate)
                if (made.length() in 1..Attachment.MAX_VIDEO_BYTES) break
            }
            if (made.length() > Attachment.MAX_VIDEO_BYTES) throw FileText.Refused("It could not be made small enough to send.")
            val bytes = made.readBytes()
            val check = MediaMetadataRetriever()
            try {
                check.setDataSource(Memory(bytes))
                fun fact(key: Int) = check.extractMetadata(key)?.toIntOrNull() ?: 0
                // A place must never travel with a video, whatever the tools above do in a later version.
                if (check.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION) != null) throw FileText.Refused("Where it was filmed could not be removed, so it was not added.")
                val wide = fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                val tall = fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                val turned = fact(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
                if (wide < 1 || tall < 1) throw IOException("Not a video")
                val seconds = (fact(MediaMetadataRetriever.METADATA_KEY_DURATION) / 1000f).coerceAtMost(Attachment.MAX_VIDEO_SECONDS.toFloat())
                return Read(Attachment.video(name, bytes, seconds, if (turned) tall else wide, if (turned) wide else tall), bytes, millis > Attachment.MAX_VIDEO_SECONDS * 1_000L + 999)
            } finally { check.release() }
        } finally { made.delete() }
    }

    @OptIn(UnstableApi::class)
    private fun smaller(context: Context, uri: Uri, to: File, millis: Long, short: Int, rate: Int) {
        to.delete()
        val thread = HandlerThread("gcai-video").apply { start() }
        val done = CountDownLatch(1)
        var problem: Exception? = null
        var running: Transformer? = null
        val hands = Handler(thread.looper)
        try {
            hands.post {
                try {
                    val item = MediaItem.Builder().setUri(uri).apply {
                        if (millis > Attachment.MAX_VIDEO_SECONDS * 1_000L) setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(Attachment.MAX_VIDEO_SECONDS * 1_000L).build())
                    }.build()
                    val size = Presentation.createForShortSide(minOf(480, short) / 2 * 2)
                    val encoders = DefaultEncoderFactory.Builder(context).setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(rate).build())
                        .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(64_000).build()).build()
                    val work = Transformer.Builder(context).setLooper(thread.looper).setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                        .setEncoderFactory(encoders).setMuxerFactory(InAppMp4Muxer.Factory { entries -> entries.clear() })
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, result: ExportResult) = done.countDown()
                            override fun onError(composition: Composition, result: ExportResult, exception: ExportException) { problem = exception; done.countDown() }
                        }).build()
                    running = work
                    work.start(EditedMediaItem.Builder(item).setEffects(Effects(emptyList(), listOf(size))).build(), to.path)
                } catch (failed: RuntimeException) { problem = failed; done.countDown() }
            }
            if (!done.await(5 * MINUTES, TimeUnit.MILLISECONDS)) { hands.post { running?.cancel() }; throw FileText.Refused("Making it smaller took too long.") }
            problem?.let { throw IOException("Not a video", it) }
        } catch (_: InterruptedException) { hands.post { running?.cancel() }; throw IOException("Stopped") } finally { thread.quitSafely() }
    }

    /** One picture out of a video, for its place in the message box and the chat. */
    fun frame(mp4: ByteArray, side: Int): ImageBitmap {
        val from = MediaMetadataRetriever()
        try {
            from.setDataSource(Memory(mp4))
            val one = from.getFrameAtTime(200_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: throw IOException("No picture")
            val part = minOf(1f, side.toFloat() / maxOf(one.width, one.height))
            return Bitmap.createScaledBitmap(one, (one.width * part).toInt().coerceAtLeast(1), (one.height * part).toInt().coerceAtLeast(1), true).asImageBitmap()
        } finally { from.release() }
    }

    fun folder(context: Context) = File(context.cacheDir, "media").apply { mkdirs() }

    /** Anything left by a crash. */
    fun clean(context: Context) { folder(context).listFiles()?.forEach { it.delete() } }

    // ---------------------------------------------------------------- Pages of a PDF

    fun pages(context: Context, pdf: ByteArray): Int = open(context, pdf) { it.pageCount }

    /** Each page as one picture, the way it looks on paper. Drawings, tables, stamps and scans are kept. */
    fun pagePictures(context: Context, pdf: ByteArray, name: String, most: Int): List<Pair<Attachment, ByteArray>> = open(context, pdf) { all ->
        (0 until minOf(most, all.pageCount)).map { at ->
            all.openPage(at).use { page ->
                val part = Attachment.LONG_SIDE.toFloat() / maxOf(page.width, page.height, 1)
                val drawn = Bitmap.createBitmap((page.width * part).toInt().coerceIn(1, Attachment.LONG_SIDE), (page.height * part).toInt().coerceIn(1, Attachment.LONG_SIDE), Bitmap.Config.ARGB_8888)
                Canvas(drawn).drawColor(Color.WHITE)
                page.render(drawn, null, Matrix().apply { setScale(drawn.width / page.width.toFloat(), drawn.height / page.height.toFloat()) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                Pictures.drawn(drawn, name + if (all.pageCount == 1) "" else ", page " + (at + 1))
            }
        }
    }

    private fun <T> open(context: Context, pdf: ByteArray, work: (PdfRenderer) -> T): T {
        try {
            val file = if (Build.VERSION.SDK_INT >= 30) inMemory(pdf) else {
                val copy = File(folder(context), "pages.pdf")
                try { copy.writeBytes(pdf); ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY) } finally { copy.delete() }
            }
            return file.use { PdfRenderer(it).use(work) }
        } catch (_: SecurityException) { throw FileText.Refused("That PDF is locked with a password.") }
    }

    @androidx.annotation.RequiresApi(30)
    private fun inMemory(pdf: ByteArray): ParcelFileDescriptor {
        val memory = Os.memfd_create("pages", 0)
        try {
            var at = 0
            while (at < pdf.size) at += Os.write(memory, pdf, at, pdf.size - at)
            Os.lseek(memory, 0, OsConstants.SEEK_SET)
            return ParcelFileDescriptor.dup(memory)
        } finally { Os.close(memory) }
    }
}
