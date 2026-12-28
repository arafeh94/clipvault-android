// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileDescriptor
import kotlin.math.ceil

/** The small copy of a picture that other devices get. The original stays where it was pinned. ClipVault for Windows makes the same. */
internal object Pictures {
    const val LONGEST = 1600
    const val QUALITY = 50
    /** With what is added to send it, this stays under the 512 KB that one thing may have. */
    const val MOST = 370 * 1024

    /** The copy of a photo that is kept: most photos of 12, 50 and 200 megapixels are just over this when halved until they fit. */
    const val PHOTO = 2000
    const val PHOTO_QUALITY = 80
    const val PHOTO_MOST = 1536 * 1024
    /** Pixels. A HEIC of 50 megapixels takes some 100 MB for a moment, one of 200 took 600. */
    private const val MOST_WHOLE = 64_000_000

    /** A JPEG, or null when this can't be read as a picture. */
    fun small(file: File): ByteArray? = shrink(orientation { ExifInterface(file.path) }, LONGEST, QUALITY, MOST) { BitmapFactory.decodeFile(file.path, it) }

    /**
     * A photo from the gallery as a JPEG of only what is seen, the right way up: it is drawn anew, so the place, the time, the camera and a motion
     * photo's film aren't in it. It is made smaller while it is read, so a very big one doesn't fill the memory. Android can't do that for HEIC, so of
     * the biggest of those, and of what this phone can't read, it is the small preview that Android has. Null when there is none.
     */
    fun photo(from: ContentResolver, uri: Uri): ByteArray? {
        fun <T> open(read: (FileDescriptor) -> T) = from.openFileDescriptor(uri, "r")?.use { read(it.fileDescriptor) }
        // opened once more for each: older Androids go on where the last one stopped
        val orientation = open { f -> orientation { if (Build.VERSION.SDK_INT >= 24) ExifInterface(f) else ExifInterface(pathOf(from, uri)) } } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; open { BitmapFactory.decodeFileDescriptor(it, null, o) }
        val jpeg = o.outMimeType == "image/jpeg"
        if (jpeg || o.outWidth.toLong() * o.outHeight <= MOST_WHOLE) shrink(orientation, PHOTO, PHOTO_QUALITY, PHOTO_MOST) { open { f -> BitmapFactory.decodeFileDescriptor(f, null, it) } }?.let { return it }
        if (jpeg || Build.VERSION.SDK_INT < 29) return null
        val preview = from.loadThumbnail(uri, Size(PHOTO, PHOTO), null)
        val upright = degrees(orientation) % 180 != 0 && (preview.width > preview.height) != (o.outWidth > o.outHeight) // Android 17 leaves it lying
        return fit(preview, if (upright) 0 else orientation, PHOTO, PHOTO_QUALITY, PHOTO_MOST)
    }

    private fun pathOf(from: ContentResolver, uri: Uri) = @Suppress("DEPRECATION") from.query(uri, arrayOf(MediaStore.Images.Media.DATA), null, null, null)!!.use { it.moveToFirst(); it.getString(0) }

    private fun shrink(orientation: Int, most: Int, quality: Int, size: Int, decode: (BitmapFactory.Options) -> Bitmap?): ByteArray? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(o)
        if (o.outWidth <= 0) null else {
            o.inSampleSize = 1; o.inJustDecodeBounds = false
            while (maxOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= most) o.inSampleSize *= 2
            decode(o)?.let { fit(it, orientation, most, quality, size) }
        }
    } catch (_: OutOfMemoryError) { null }
    private fun fit(full: Bitmap, orientation: Int, most: Int, quality: Int, size: Int): ByteArray? {
        var longest = most; var jpeg: ByteArray
        do { jpeg = draw(full, orientation, longest, quality); longest = longest * 3 / 4 } while (jpeg.size > size && longest > 200)
        full.recycle()
        return jpeg.takeIf { it.size <= size }
    }

    /** Width and height as it is seen, from the start of the file only. -1 when this can't be read as a picture. */
    fun size(file: File): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        return if (o.outWidth <= 0 || o.outHeight <= 0) -1 to -1 else if (turned(file) % 180 == 0) o.outWidth to o.outHeight else o.outHeight to o.outWidth
    }

    /** Fills [w] x [h] pixels with the picture. What doesn't fit is left out at the bottom, or at both sides. [start] says how far down to begin, see [band]. */
    fun top(file: File, w: Int, h: Int, start: (width: Int, height: Int, shown: Int) -> Int = { _, _, _ -> 0 }): Bitmap? = try {
        val (fullW, fullH) = size(file)
        if (fullW <= 0) null else {
            val o = BitmapFactory.Options().apply { inSampleSize = 1 }
            val fill = maxOf(w / fullW.toFloat(), h / fullH.toFloat())
            while (fill * o.inSampleSize * 2 <= 1) o.inSampleSize *= 2
            val from0 = start(fullW, fullH, ceil(h / fill).toInt()) / fullH.toFloat()
            BitmapFactory.decodeFile(file.path, o)?.let { from ->
                val degrees = turned(file); val flat = degrees % 180 == 0
                val seenW = if (flat) from.width else from.height; val seenH = if (flat) from.height else from.width
                val scale = maxOf(w / seenW.toFloat(), h / seenH.toFloat())
                val m = Matrix().apply { postTranslate(-from.width / 2f, -from.height / 2f); postRotate(degrees.toFloat()); postScale(scale, scale); postTranslate(w / 2f, ceil(seenH * scale) / 2f - from0 * seenH * scale) }
                Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(from, m, Paint(Paint.FILTER_BITMAP_FLAG)); from.recycle() }
            }
        }
    } catch (_: OutOfMemoryError) { null }

    /**
     * Where the low, wide part of a picture starts that tells it from others, when [shown] pixels of its height fit: below the status bar of a
     * screenshot ([bar] high on this phone, whose screen is [screen] wide), and around the middle of a picture that isn't tall.
     */
    fun band(width: Int, height: Int, shown: Int, screen: Int, bar: Int) =
        (if (height < width * 1.6f) (height - shown) / 2 else if (width == screen && bar > 0) bar else width * 8 / 100).coerceIn(0, maxOf(0, height - shown))

    private fun draw(from: Bitmap, orientation: Int, longest: Int, quality: Int): ByteArray {
        val degrees = degrees(orientation)
        val scale = minOf(1f, longest.toFloat() / maxOf(from.width, from.height))
        val w = (from.width * scale).toInt().coerceAtLeast(1); val h = (from.height * scale).toInt().coerceAtLeast(1)
        val flat = degrees % 180 == 0
        val to = Bitmap.createBitmap(if (flat) w else h, if (flat) h else w, Bitmap.Config.ARGB_8888)
        to.eraseColor(Color.WHITE) // JPEG has no transparency
        val m = Matrix().apply { postTranslate(-from.width / 2f, -from.height / 2f); postScale((if (orientation in MIRRORED) -w else w) / from.width.toFloat(), h / from.height.toFloat()); postRotate(degrees.toFloat()); postTranslate(to.width / 2f, to.height / 2f) }
        Canvas(to).drawBitmap(from, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return ByteArrayOutputStream().also { to.compress(Bitmap.CompressFormat.JPEG, quality, it); to.recycle() }.toByteArray()
    }

    /** Cameras save photos lying down and only note how to turn them. */
    private fun turned(file: File) = degrees(orientation { ExifInterface(file.path) })
    private fun orientation(open: () -> ExifInterface) = try { open().getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) } catch (_: Exception) { 0 }
    private fun degrees(orientation: Int) = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE -> 90
        ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE -> 270
        else -> 0
    }
    /** Some front cameras also save it mirrored. */
    private val MIRRORED = setOf(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, ExifInterface.ORIENTATION_FLIP_VERTICAL, ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE)
}
