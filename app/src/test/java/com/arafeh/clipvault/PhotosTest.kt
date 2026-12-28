// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.time.Duration
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [PhotosTest.Files::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotosTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Robolectric has no second handle for an open file, which reading how a photo was turned asks for. */
    @Implements(Os::class) class Files { companion object { @JvmStatic @Implementation fun dup(f: FileDescriptor) = f } }

    class Row(val id: Long, val folder: String, val name: String, val file: File, val taken: Long, var pending: Boolean = false, val mime: String = "image/jpeg")

    /** The phone's pictures. Like Android, it only tells about one that is still being written when it is asked to, and doesn't open it. */
    class Gallery : ContentProvider() {
        val rows = ArrayList<Row>()
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, args: Bundle?, signal: CancellationSignal?): Cursor {
            val columns = projection ?: arrayOf("_id"); val one = uri.lastPathSegment!!.toLongOrNull()
            val which = args?.getString("android:query-arg-sql-selection"); val after = args?.getStringArray("android:query-arg-sql-selection-args")?.first()?.toLong()
            val also = which?.substringAfter(" IN (", "")?.substringBefore(")")?.split(", ")?.mapNotNull { it.toLongOrNull() }.orEmpty()
            val all = args?.getInt(MediaStore.QUERY_ARG_MATCH_PENDING) == MediaStore.MATCH_INCLUDE
            return MatrixCursor(columns).also { c ->
                rows.filter { (all || !it.pending) && if (one != null) it.id == one else after == null || it.id > after || it.id in also }.forEach { r ->
                    c.addRow(columns.map { when (it) { "_id" -> r.id; "relative_path" -> r.folder; "_display_name" -> r.name; "mime_type" -> r.mime; "date_added" -> r.taken / 1000; "datetaken" -> r.taken; "is_pending" -> if (r.pending) 1 else 0; else -> null } })
                }
            }
        }
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) = query(uri, projection, null, null)
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(rows.firstOrNull { it.id == uri.lastPathSegment!!.toLong() && !it.pending }?.file ?: throw FileNotFoundException(), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun getType(uri: Uri) = "image/jpeg"
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
    private val gallery = Robolectric.buildContentProvider(Gallery::class.java).create("media").get()
    private fun uri(id: Long) = Uri.parse("content://media/external/images/media/$id")

    /** Red, green, blue and yellow corners, lying as the camera saves it, with a place in it. */
    private fun shot(name: String, w: Int = 400, h: Int = 200, orientation: Int = 1) = File(context.cacheDir, name).also { f ->
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint()
        listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW).forEachIndexed { i, color -> p.color = color; val x = i % 2 * w / 2f; val y = i / 2 * h / 2f; c.drawRect(x, y, x + w / 2f, y + h / 2f, p) }
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(f.path).run {
            setAttribute(ExifInterface.TAG_ORIENTATION, "$orientation"); setAttribute(ExifInterface.TAG_MAKE, "Cameramaker")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "33/1,53/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N"); setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "35/1,30/1,0/1"); setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
            saveAttributes()
        }
    }
    private fun corners(b: Bitmap) = listOf(1 to 1, 3 to 1, 1 to 3, 3 to 3).map { (x, y) ->
        val c = b.getPixel(b.width * x / 4, b.height * y / 4)
        mapOf('R' to Color.RED, 'G' to Color.GREEN, 'B' to Color.BLUE, 'Y' to Color.YELLOW).minByOrNull { (_, o) -> abs(Color.red(c) - Color.red(o)) + abs(Color.green(c) - Color.green(o)) + abs(Color.blue(c) - Color.blue(o)) }!!.key
    }.joinToString("")

    @Test fun `only the camera's own folder has photos`() {
        for (f in listOf("DCIM/Camera/", "dcim/camera/", "DCIM/100ANDRO/", "DCIM/100MEDIA/", "/storage/emulated/0/DCIM/Camera/IMG_1.jpg")) assertTrue(Screenshots.isPhoto(f, "IMG_1.jpg", "image/jpeg"), f)
        for (f in listOf(null, "DCIM/", "DCIM/Screenshots/", "DCIM/Facebook/", "DCIM/Camera/Secret/", "Pictures/", "Pictures/Camera/", "Download/", "Pictures/WhatsApp Images/", "MyDCIM/Camera/")) assertFalse(Screenshots.isPhoto(f, "IMG_1.jpg", "image/jpeg"), f)
        assertTrue(Screenshots.isPhoto("DCIM/Camera/", "IMG_1.heic", "image/heic"))
        assertFalse(Screenshots.isPhoto("DCIM/Camera/", "IMG_1.dng", "image/x-adobe-dng")) // the same photo is there as a JPEG
        assertFalse(Screenshots.isPhoto("DCIM/Camera/", "Screenshot_1.jpg", "image/jpeg")) // the other switch
    }

    @Test fun `a photo is kept the right way up, without the place and the camera`() {
        // what is seen for each way a camera can note it
        for ((orientation, seen) in listOf("RGBY", "GRYB", "YBGR", "BYRG", "RBGY", "BRYG", "YGBR", "GYRB").withIndex().map { it.index + 1 to it.value }) {
            val f = shot("o$orientation.jpg", orientation = orientation); gallery.rows.add(Row(orientation.toLong(), "DCIM/Camera/", f.name, f, 0))
            assertTrue(String(f.readBytes(), Charsets.ISO_8859_1).contains("Cameramaker")); assertTrue(ExifInterface(f.path).getLatLong(FloatArray(2)))
            val jpeg = Pictures.photo(context.contentResolver, uri(orientation.toLong()))!!; val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            assertEquals(if (orientation < 5) 400 to 200 else 200 to 400, b.width to b.height, "$orientation"); assertEquals(seen, corners(b), "$orientation")
            val raw = String(jpeg, Charsets.ISO_8859_1); assertFalse(raw.contains("Exif")); assertFalse(raw.contains("Cameramaker"))
            val kept = File(context.cacheDir, "kept.jpg").apply { writeBytes(jpeg) }
            assertFalse(ExifInterface(kept.path).getLatLong(FloatArray(2))); assertNull(ExifInterface(kept.path).getAttribute(ExifInterface.TAG_MAKE))
        }
    }

    @Test fun `a big photo is kept smaller`() {
        val f = shot("big.jpg", 8160, 1200, 6); gallery.rows.add(Row(1, "DCIM/Camera/", f.name, f, 0))
        val jpeg = Pictures.photo(context.contentResolver, uri(1))!!; val b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals(Pictures.PHOTO, b.height); assertEquals("BRYG", corners(b)); assertTrue(jpeg.size <= Pictures.PHOTO_MOST)
    }

    private fun look(what: () -> Unit = { Screenshots.start(context) }) { what(); repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(10) } }
    private var made = 0
    private fun take(id: Long, folder: String = "DCIM/Camera/", taken: Long = System.currentTimeMillis(), pending: Boolean = false) =
        Row(id, folder, "$id.jpg", shot("$id.jpg", 100 + 10 * ++made), taken, pending).also { gallery.rows.add(it) }

    @Test fun `each switch only brings what was taken after it was turned on, once`() {
        shadowOf(context as Application).grantPermissions(Screenshots.permission)
        val v = Vault.open(context)!!; fun widths() = v.all().map { it.width }.sorted()
        take(1); take(2, "Pictures/Screenshots/")
        look { Screenshots.turn(context, Shots.Camera, true) }; assertEquals(emptyList(), widths())
        assertFalse(Screenshots.on(context, Shots.Screen))
        take(3); take(4, "Pictures/Screenshots/"); take(5, "Download/"); look()
        assertEquals(listOf(130), widths()); assertEquals("image/jpeg", v.all()[0].mime)
        look(); assertEquals(1, v.all().size)
        v.delete(v.all()[0].id); look(); assertEquals(0, v.all().size) // it doesn't come back

        look { Screenshots.turn(context, Shots.Screen, true) }; assertEquals(0, v.all().size) // the older screenshots stay out
        take(6, "Pictures/Screenshots/"); take(7); look(); assertEquals(listOf(160, 170), widths())
        look { Screenshots.turn(context, Shots.Screen, false) }
        take(8, "Pictures/Screenshots/"); take(9); look(); assertEquals(listOf(160, 170, 190), widths()) // photos also without screenshots

        // an old photo with a new id, one that is ready after a newer one, and one that is gone before it was
        take(10, taken = System.currentTimeMillis() - 86_400_000); val slow = take(11, pending = true); val gone = take(12, pending = true); take(13); look()
        assertEquals(listOf(160, 170, 190, 230), widths())
        slow.pending = false; gallery.rows.remove(gone); look(); assertEquals(listOf(160, 170, 190, 210, 230), widths())
        look(); assertEquals(5, v.all().size)
    }
}
