package com.atlas.bigmoe.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * A photo made the size Vocal MOE sends one at by default (its Settings > Images "Normal": 1024 px on
 * the longest side) before it goes into a message, upright (the camera's EXIF rotation applied: the
 * engine's decoder ignores it), as JPEG. An image already that small, or one that cannot be decoded
 * here, goes as it is. As in Vocal MOE (chat/ImageShrink.kt).
 */
object ImageShrink {
    private const val QUALITY = 90

    /** Longest side, in pixels, a photo is sent at: Vocal MOE's default image detail. */
    const val LONG_SIDE = 1024

    fun shrink(mime: String?, bytes: ByteArray, longSide: Int = LONG_SIDE): Pair<String?, ByteArray> {
        if (longSide <= 0) return mime to bytes
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            val rotation = rotationOf(bytes)
            val target = ImageSizing.scaledSize(w, h, longSide)
            if (target == null && rotation == 0) return mime to bytes
            val opts = BitmapFactory.Options().apply { inSampleSize = ImageSizing.sampleSize(w, h, longSide) }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return mime to bytes
            val (tw, th) = ImageSizing.scaledSize(decoded.width, decoded.height, longSide) ?: (decoded.width to decoded.height)
            val m = Matrix().apply {
                postScale(tw.toFloat() / decoded.width, th.toFloat() / decoded.height)
                if (rotation != 0) postRotate(rotation.toFloat())
            }
            val out = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
            val buf = ByteArrayOutputStream()
            out.compress(Bitmap.CompressFormat.JPEG, QUALITY, buf)
            if (out !== decoded) out.recycle()
            decoded.recycle()
            "image/jpeg" to buf.toByteArray()
        }.getOrElse { mime to bytes }
    }

    private fun rotationOf(bytes: ByteArray): Int = runCatching {
        when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)
}

object ImageSizing {
    /**
     * The size an image of [w] x [h] is sent at so its longest side is at most [longSide], aspect
     * kept; null when it is sent as it is ([longSide] 0, or already that small).
     */
    fun scaledSize(w: Int, h: Int, longSide: Int): Pair<Int, Int>? {
        if (longSide <= 0 || w <= 0 || h <= 0) return null
        val long = maxOf(w, h)
        if (long <= longSide) return null
        val f = longSide.toDouble() / long
        return maxOf(1, Math.round(w * f).toInt()) to maxOf(1, Math.round(h * f).toInt())
    }

    /**
     * The decoder's power-of-two subsampling for that target: the largest that still leaves the
     * long side at [longSide] or more, so a 12 MP photo is never decoded whole into memory and the
     * final scale only ever shrinks.
     */
    fun sampleSize(w: Int, h: Int, longSide: Int): Int {
        if (longSide <= 0) return 1
        var s = 1
        while (maxOf(w, h) / (s * 2) >= longSide) s *= 2
        return s
    }
}
