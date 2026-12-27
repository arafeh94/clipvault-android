// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File

/** The small copy of a picture that other devices get. The original stays where it was pinned. ClipVault for Windows makes the same. */
internal object Pictures {
    const val LONGEST = 1600
    const val QUALITY = 50
    /** With what is added to send it, this stays under the 512 KB that one thing may have. */
    const val MOST = 370 * 1024

    /** A JPEG, or null when this can't be read as a picture. */
    fun small(file: File): ByteArray? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0) null else {
            o.inSampleSize = 1; o.inJustDecodeBounds = false
            while (maxOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= LONGEST) o.inSampleSize *= 2
            BitmapFactory.decodeFile(file.path, o)?.let { full ->
                var longest = LONGEST; var jpeg: ByteArray
                do { jpeg = draw(full, turned(file), longest); longest = longest * 3 / 4 } while (jpeg.size > MOST && longest > 200)
                full.recycle()
                jpeg.takeIf { it.size <= MOST }
            }
        }
    } catch (_: OutOfMemoryError) { null }

    private fun draw(from: Bitmap, degrees: Int, longest: Int): ByteArray {
        val scale = minOf(1f, longest.toFloat() / maxOf(from.width, from.height))
        val w = (from.width * scale).toInt().coerceAtLeast(1); val h = (from.height * scale).toInt().coerceAtLeast(1)
        val flat = degrees % 180 == 0
        val to = Bitmap.createBitmap(if (flat) w else h, if (flat) h else w, Bitmap.Config.ARGB_8888)
        to.eraseColor(Color.WHITE) // JPEG has no transparency
        val m = Matrix().apply { postTranslate(-from.width / 2f, -from.height / 2f); postScale(w / from.width.toFloat(), h / from.height.toFloat()); postRotate(degrees.toFloat()); postTranslate(to.width / 2f, to.height / 2f) }
        Canvas(to).drawBitmap(from, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return ByteArrayOutputStream().also { to.compress(Bitmap.CompressFormat.JPEG, QUALITY, it); to.recycle() }.toByteArray()
    }

    /** Cameras save photos lying down and only note how to turn them. */
    private fun turned(file: File) = try {
        when (ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)) { ExifInterface.ORIENTATION_ROTATE_90 -> 90; ExifInterface.ORIENTATION_ROTATE_180 -> 180; ExifInterface.ORIENTATION_ROTATE_270 -> 270; else -> 0 }
    } catch (_: Exception) { 0 }
}
