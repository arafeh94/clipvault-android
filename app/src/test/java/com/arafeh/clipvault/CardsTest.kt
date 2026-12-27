// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import androidx.test.core.app.ApplicationProvider
import androidx.core.view.children
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.SubtypeSettings
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Red at the top and blue below, lying on its side with a note how to turn it when [turned]. */
    private fun picture(name: String, w: Int, h: Int, turned: Boolean = false): File {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(Color.BLUE)
        if (turned) for (x in 0 until w / 4) for (y in 0 until h) b.setPixel(x, y, Color.RED) // the left side is the top after turning it to the right
        else for (x in 0 until w) for (y in 0 until h / 4) b.setPixel(x, y, Color.RED)
        val f = File(context.cacheDir, name)
        f.outputStream().use { b.compress(if (turned) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 95, it) }
        if (turned) ExifInterface(f.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "${ExifInterface.ORIENTATION_ROTATE_90}"); saveAttributes() }
        return f
    }
    private fun red(c: Int) = Color.red(c) > 200 && Color.blue(c) < 60
    private fun clip(w: Int, h: Int) = Clip("i", null, "i", null, "", 0, false, null, null, null, 0, width = w, height = h)

    @Test fun `the height of a picture's card comes from its shape`() {
        fun height(w: Int, h: Int) = pictureHeight(clip(w, h), 200, 64, 136)
        assertEquals(136, height(1080, 2400)); assertEquals(136, height(500, 500))
        assertEquals(112, height(1920, 1080)); assertEquals(64, height(4000, 500))
        assertEquals(136, height(0, 0)); assertEquals(136, height(-1, -1))
    }

    @Test fun `a turned photo is measured as it is seen, and what is no picture is known too`() {
        assertEquals(40 to 80, Pictures.size(picture("tall.png", 40, 80)))
        val turned = picture("turned.jpg", 80, 40, true)
        assertEquals(40 to 80, Pictures.size(turned)); assertEquals(-1 to -1, Pictures.size(File(context.cacheDir, "none").apply { writeText("no picture") }))
    }

    @Test fun `cards show the top of a tall picture and the middle of a wide one`() {
        for (f in listOf(picture("tall.png", 80, 320), picture("turned.jpg", 320, 80, true))) {
            val b = Pictures.top(f, 40, 30)!!
            assertEquals(40 to 30, b.width to b.height); assertTrue(red(b.getPixel(20, 2)) && red(b.getPixel(2, 27)) && red(b.getPixel(37, 27)), f.name)
        }
        val wide = Pictures.top(picture("wide.png", 400, 40), 40, 40)!!
        assertTrue(red(wide.getPixel(1, 2))); assertEquals(Color.BLUE, wide.getPixel(38, 38))
    }

    @Test fun `the strip shows a screenshot from below its status bar, and the middle of other pictures`() {
        assertEquals(90, Pictures.band(1080, 2400, 380, 1080, 90)); assertEquals(86, Pictures.band(1080, 2400, 380, 1440, 90)); assertEquals(86, Pictures.band(1080, 2400, 380, 1080, 0))
        assertEquals(50, Pictures.band(1000, 1700, 1650, 1000, 90)); assertEquals(0, Pictures.band(1000, 1700, 1800, 1000, 90)) // never past the end
        assertEquals(200, Pictures.band(1920, 1080, 680, 1080, 90)); assertEquals(0, Pictures.band(4000, 500, 500, 1080, 90))
        val f = picture("tall.png", 80, 320) // red down to 80
        fun at(start: Int) = Pictures.top(f, 40, 15) { _, _, shown -> assertEquals(30, shown); start }!!
        assertTrue(red(at(40).getPixel(20, 13))); val lower = at(60); assertTrue(red(lower.getPixel(20, 7))); assertEquals(Color.BLUE, lower.getPixel(20, 13))
        assertEquals(Color.BLUE, at(290).getPixel(20, 13))
    }

    @Test fun `the size of a picture is kept when it is added, and older ones are measured once`() {
        val v = Vault(context, null); var got: Clip? = null
        fun wait(done: () -> Boolean) = repeat(300) { if (!done()) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) } }
        v.addImage(Uri.fromFile(picture("a.png", 60, 90)), "image/png") { got = it }; wait { got != null }
        val c = got!!; assertEquals(60 to 90, c.width to c.height)
        v.set(c.copy(width = 0, height = 0)); v.measure(); wait { v.clip(c.id)!!.width != 0 }
        assertEquals(c, v.clip(c.id))
    }

    @Test fun `texts are as high as they need, up to five lines`() {
        FoldableUtils.init(context); Settings.init(context); SubtypeSettings.init(context); Settings.getInstance().loadSettings(context)
        val adapter = RowAdapter(Vault(context, null), PanelColors(), context.dp(190), context.dp(50), true, {}, {}, {})
        val rows = listOf("one", "word ".repeat(12), "word ".repeat(300)).map { Row.OfClip(clip(0, 0).copy(id = it, text = it, file = null)) } + Row.OfFolder(Folder("f", "Letters", null, 0), 3) + Row.Choice("k", "No tag", 0, false)
        adapter.submitList(rows)
        val parent = FrameLayout(context)
        val cards = rows.indices.map { i ->
            adapter.createViewHolder(parent, adapter.getItemViewType(i)).also { h: RowAdapter.Holder ->
                adapter.bindViewHolder(h, i); val height = h.card.layoutParams.height
                h.card.measure(View.MeasureSpec.makeMeasureSpec(context.dp(190), View.MeasureSpec.EXACTLY),
                    if (height == RecyclerView.LayoutParams.WRAP_CONTENT) View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED) else View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            }.card
        }
        assertEquals(context.dp(44), cards[0].measuredHeight); assertTrue(cards[1].measuredHeight in context.dp(45)..context.dp(100))
        val long = cards[2].children.first { it is TextView } as TextView
        assertEquals(5, minOf(long.lineCount, long.maxLines)); assertTrue(cards[2].measuredHeight in context.dp(80)..context.dp(115), "${cards[2].measuredHeight}")
        assertEquals(context.dp(44), cards[3].measuredHeight); assertEquals(context.dp(50), cards[4].measuredHeight)
    }

    @Test fun `another list starts at the top in both columns, whatever was there before`() {
        var heights = emptyList<Pair<String, Int>>()
        val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = heights.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(View(context)) {}
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) { h.itemView.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heights[i].second) }
        }
        val list = RecyclerView(context).apply {
            itemAnimator = null; this.adapter = adapter
            layoutManager = StaggeredGridLayoutManager(2, RecyclerView.VERTICAL).apply { gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_NONE }
        }
        fun lay() { list.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)); list.layout(0, 0, 400, 200) }
        val recent = listOf("shot 1" to 136, "shot 2" to 136, "a" to 90, "b" to 44, "c" to 44) + (0..40).map { "r$it" to 50 + it * 7 % 80 }
        val pins = listOf("folder" to 44, "order" to 44, "tall" to 136, "n8n" to 44, "lines" to 100, "work" to 44)
        repeat(3) { round ->
            for (next in listOf(recent, pins, recent.drop(1), pins.drop(1))) {
                val old = heights; heights = next
                DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                    override fun getOldListSize() = old.size
                    override fun getNewListSize() = next.size
                    override fun areItemsTheSame(a: Int, b: Int) = old[a].first == next[b].first
                    override fun areContentsTheSame(a: Int, b: Int) = old[a] == next[b]
                }).dispatchUpdatesTo(adapter)
                startOver(list); lay()
                val first = list.findViewHolderForAdapterPosition(0)!!.itemView; val second = list.findViewHolderForAdapterPosition(1)!!.itemView
                assertEquals(listOf(0, 0, 0, 200), listOf(first.left, first.top, second.top, second.left), "round $round")
                list.scrollBy(0, 30 * round); lay()
            }
        }
    }
}
