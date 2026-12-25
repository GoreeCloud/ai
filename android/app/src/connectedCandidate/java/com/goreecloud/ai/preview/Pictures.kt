package com.goreecloud.ai.preview

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Turns a chosen picture into a smaller JPEG on this phone. Only the picture itself survives: where and when it
 * was taken, the camera and everything else stored beside it is left behind.
 */
internal object Pictures {
    fun read(context: Context, uri: Uri, name: String): Pair<Attachment, ByteArray> {
        return smaller(if (Build.VERSION.SDK_INT >= 28) modern(ImageDecoder.createSource(context.contentResolver, uri)) else older(context, uri), name)
    }

    /** One that a model made. It is treated like any other picture from outside. */
    fun made(bytes: ByteArray, name: String): Pair<Attachment, ByteArray> {
        if (Build.VERSION.SDK_INT >= 28) return smaller(modern(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))), name)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
        if (size.outWidth < 1) throw IOException("Not a picture")
        val whole = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample(maxOf(size.outWidth, size.outHeight), Attachment.LONG_SIDE) }) ?: throw IOException("Not a picture")
        val (width, height) = fitted(whole.width, whole.height)
        return smaller(Bitmap.createScaledBitmap(whole, width, height, true), name)
    }

    /** One drawn here, such as a page. */
    fun drawn(page: Bitmap, name: String) = smaller(page, name)

    private fun smaller(from: Bitmap, name: String): Pair<Attachment, ByteArray> {
        var picture = from
        // JPEG has no see-through parts, so they become white instead of black.
        if (picture.hasAlpha()) picture = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(picture, 0f, 0f, null) } }
        for (quality in intArrayOf(86, 74, 60, 45)) {
            val out = ByteArrayOutputStream()
            if (!picture.compress(Bitmap.CompressFormat.JPEG, quality, out)) throw IOException("Not a picture")
            if (out.size() <= Attachment.MAX_PICTURE_BYTES) return out.toByteArray().let { Attachment.picture(name, it, picture.width, picture.height) to it }
        }
        throw IOException("Too large")
    }

    /** Decoded for the screen at no less than [side] pixels where the picture has them. */
    fun show(jpeg: ByteArray, side: Int): ImageBitmap {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, size)
        val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565; inSampleSize = sample(maxOf(size.outWidth, size.outHeight), side) }
        return (BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: throw IOException("Not a picture")).asImageBitmap()
    }

    private fun sample(longest: Int, wanted: Int): Int { var step = 1; while (longest / (step * 2) >= wanted) step *= 2; return step }

    private fun fitted(width: Int, height: Int): Pair<Int, Int> {
        val part = minOf(1f, Attachment.LONG_SIDE.toFloat() / maxOf(width, height))
        return (width * part).toInt().coerceIn(1, Attachment.LONG_SIDE) to (height * part).toInt().coerceIn(1, Attachment.LONG_SIDE)
    }

    @androidx.annotation.RequiresApi(28)
    private fun modern(source: ImageDecoder.Source) = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
        val (width, height) = fitted(info.size.width, info.size.height)
        decoder.setTargetSize(width, height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
    }

    private fun older(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, size) }
        if (size.outWidth < 1) throw IOException("Not a picture")
        val turn = when (resolver.openInputStream(uri)!!.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f }
        val options = BitmapFactory.Options().apply { inSampleSize = sample(maxOf(size.outWidth, size.outHeight), Attachment.LONG_SIDE) }
        val whole = resolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, options) } ?: throw IOException("Not a picture")
        val (width, height) = fitted(whole.width, whole.height)
        val scaled = Bitmap.createScaledBitmap(whole, width, height, true)
        return if (turn == 0f) scaled else Bitmap.createBitmap(scaled, 0, 0, width, height, Matrix().apply { postRotate(turn) }, true)
    }
}
