// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.ClipDescription
import android.content.Context
import android.content.pm.PackageInfo
import android.os.PersistableBundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.SubtypeSettings
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StripClipsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val words = InputType.TYPE_CLASS_TEXT
    private val now = 1_800_000_000_000L
    private fun Vault.picture(id: String, at: Long, mime: String = "image/png") = set(Clip(id, null, "$id.png", mime, id, at, false, null, null, null, 0))
    private fun shown(v: Vault?, type: Int = words, on: Boolean = true, takes: Array<String> = emptyArray(), at: Long = now, cleared: Long = 0) = StripClips.pick(v, on, type, takes, cleared, at).map { it.text ?: it.id }

    @Test fun `the eight newest, with pictures, newest first`() {
        val v = Vault(context, null)
        for (i in 1..9) v.addText("c$i", now - 1000 + i)
        v.picture("p", now - 500)
        assertEquals(listOf("p", "c9", "c8", "c7", "c6", "c5", "c4", "c3"), shown(v))
        v.clearRecent(); assertTrue(shown(v).isEmpty())
    }

    @Test fun `a pin is only there while it was just copied`() {
        val v = Vault(context, null); val minute = 60_000L
        v.addText("copy", now - 10 * minute); v.addText("old pin", now - 4 * minute, true); v.addText("new pin", now - 2 * minute, true)
        assertEquals(listOf("new pin", "copy"), shown(v)); assertEquals(listOf("copy"), shown(v, at = now + 2 * minute))
        v.set(v.addText("pin of another device", now - minute, true)!!.copy(received = now)); assertEquals(listOf("new pin", "copy"), shown(v))
    }

    @Test fun `nothing for passwords, when it is turned off, or while the phone is locked`() {
        val v = Vault(context, null); v.addText("4411", now)
        for (type in listOf(words or InputType.TYPE_TEXT_VARIATION_PASSWORD, words or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, words or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)) assertTrue(shown(v, type).isEmpty())
        assertTrue(shown(v, on = false).isEmpty()); assertTrue(shown(null).isEmpty()); assertEquals(listOf("4411"), shown(v))
    }

    @Test fun `a password that is copied is private, also where it can be read`() {
        val plain = ClipDescription("", arrayOf("text/plain")); val marked = ClipDescription("", arrayOf("text/plain")).apply { extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) } }
        for (type in listOf(words or InputType.TYPE_TEXT_VARIATION_PASSWORD, words or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, words or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)) assertTrue(ClipboardHistoryManager.isPrivate(plain, type))
        assertTrue(ClipboardHistoryManager.isPrivate(marked, words)); assertTrue(ClipboardHistoryManager.isPrivate(marked, null))
        assertFalse(ClipboardHistoryManager.isPrivate(plain, words)); assertFalse(ClipboardHistoryManager.isPrivate(plain, null))
    }

    @Test fun `only numbers for number fields, and pictures only where they can go`() {
        val v = Vault(context, null)
        v.addText("4411", now - 3); v.addText("12.5", now - 2); v.addText("Order 5531", now - 1); v.picture("p", now)
        assertEquals(listOf("12.5", "4411"), shown(v, InputType.TYPE_CLASS_NUMBER))
        assertEquals("p", shown(v, takes = arrayOf("image/*")).first()); assertEquals("p", shown(v, takes = arrayOf("image/gif", "image/png")).first())
        assertFalse("p" in shown(v, takes = arrayOf("image/gif"))); assertFalse("p" in shown(v, words or InputType.TYPE_TEXT_VARIATION_URI)); assertFalse("p" in shown(v, InputType.TYPE_CLASS_PHONE))
    }

    @Test fun `what was cleared stays away until it is copied again`() {
        val v = Vault(context, null)
        v.addText("old", now - 50); v.picture("p", now - 40); v.addText("new pin", now - 30, true)
        val recent = v.recent()
        assertEquals(3, shown(v).size); assertTrue(shown(v, cleared = now - 10).isEmpty()); assertEquals(recent, v.recent())
        v.addText("new", now - 5); v.addText("old", now - 3)
        assertEquals(listOf("old", "new"), shown(v, cleared = now - 10))
        v.setText(v.all().first { it.text == "new pin" }.id, "edited"); assertEquals(2, shown(v, cleared = now - 10).size)
    }

    private fun show(v: Vault, clips: List<Clip>, tap: (Clip) -> Unit = {}, hold: (Clip) -> Unit = {}, clear: () -> Unit = {}, videos: List<String> = emptyList(), width: Int = 300, download: () -> Unit = {}): Pair<HorizontalScrollView, List<ViewGroup>> {
        FoldableUtils.init(context); Settings.init(context); SubtypeSettings.init(context); Settings.getInstance().loadSettings(context)
        val all = StripClips.view(context, v, clips, { _, c -> tap(c) }, hold, { clear() }, videos, { download() }) as HorizontalScrollView
        all.measure(View.MeasureSpec.makeMeasureSpec(context.dp(width), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(context.dp(40), View.MeasureSpec.EXACTLY)); all.layout(0, 0, all.measuredWidth, all.measuredHeight)
        return all to (all.getChildAt(0) as ViewGroup).children.map { it as ViewGroup }.toList()
    }
    private fun centred(chips: List<ViewGroup>) = kotlin.math.abs(chips.first().left - (context.dp(300) - chips.last().right)) <= 1

    @Test fun `chips have the sizes of the design, and the last one clears`() {
        val v = Vault(context, null); var tapped = ""; var held = ""; var cleared = 0
        v.addText("Meeting moved to 3 pm on Tuesday", now); v.picture("p", now - 1); v.addText("ok", now - 2)
        val clips = StripClips.pick(v, true, words, emptyArray(), 0, now)
        val (all, chips) = show(v, clips, { tapped = it.id }, { held = it.id }, { cleared++ })
        assertEquals(4, chips.size); assertEquals(context.dp(140), chips[0].width); assertEquals(context.dp(96), chips[1].width); assertEquals(context.dp(6), chips[1].left - chips[0].right)
        for (c in chips) { assertEquals(context.dp(40), c.height); assertEquals(context.dp(34), c.getChildAt(0).height) }
        assertEquals(0, chips[0].left); assertEquals(0, all.scrollX); assertTrue(all.canScrollHorizontally(1), "too many: they start at the left")
        chips[1].performClick(); chips[2].performLongClick(); assertEquals("p", tapped); assertEquals(clips[2].id, held); assertEquals(0, cleared)
        assertEquals("Clear bar", chips[3].contentDescription); chips[3].performClick(); assertEquals(1, cleared); assertEquals("p", tapped); assertEquals(3, v.all().size)
    }

    private fun downloader() { shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = "com.arafeh.downloader" }); Downloader.look(context) }
    @After fun forget() { shadowOf(context.packageManager).removePackage("com.arafeh.downloader"); Downloader.look(context) }
    /** What stands in the bar in a text field. */
    private fun bar(v: Vault, cleared: Long = 0): List<String> { val clips = StripClips.pick(v, true, words, emptyArray(), cleared, now); return show(v, clips, videos = StripClips.videos(v, clips, cleared, now)).second.map { "${it.contentDescription}" } }

    @Test fun `a copied video link has a download button and Clear right behind it`() {
        val v = Vault(context, null); val tik = "https://vm.tiktok.com/ZMh4kQ2/"
        v.addText("words", now - 9); v.addText(tik, now - 8)
        assertEquals(listOf(tik, "words", "Clear bar"), bar(v), "without the Downloader"); downloader()
        assertEquals(listOf(tik, "Download", "Clear bar", "words"), bar(v))
        v.picture("p", now - 7); assertEquals(listOf("Picture", tik, "Download", "Clear bar", "words"), bar(v), "a picture isn't a newer text")
        v.addText("https://example.com/", now - 6); assertEquals(listOf("https://example.com/", "Picture", tik, "words", "Clear bar"), bar(v))
        assertTrue(bar(v, cleared = now).size == 1)
    }

    @Test fun `several video links are counted and handed over together`() {
        downloader(); val v = Vault(context, null); val minute = 60_000L
        fun videos(cleared: Long = 0) = StripClips.videos(v, StripClips.pick(v, true, words, emptyArray(), cleared, now), cleared, now)
        v.addText("https://youtu.be/old", now - 6 * minute); v.addText("https://youtu.be/a", now - 4 * minute); v.addText("words", now - 3 * minute); assertTrue(videos().isEmpty())
        v.addText("https://youtu.be/a?si=x", now - 2 * minute); v.addText("see https://youtu.be/b and https://instagram.com/reel/c/", now - minute)
        assertEquals(listOf("https://youtu.be/b", "https://instagram.com/reel/c/", "https://youtu.be/a?si=x"), videos()); assertEquals("Download 3", bar(v)[1])
        assertEquals(2, videos(now - 90_000).size, "what was cleared isn't counted")
        for (i in 1..12) v.addText("https://youtu.be/n$i", now - 100 + i); assertEquals(15, videos().size, "also those that aren't in the bar")
    }

    @Test fun `a link from long ago keeps its button, and there is none in fields where it can't go`() {
        downloader(); val v = Vault(context, null); v.addText("https://youtu.be/a", now - 3_600_000); assertEquals("Download", bar(v)[1])
        for (type in listOf(InputType.TYPE_CLASS_NUMBER, words or InputType.TYPE_TEXT_VARIATION_PASSWORD)) assertTrue(StripClips.videos(v, StripClips.pick(v, true, type, emptyArray(), 0, now), 0, now).isEmpty())
    }

    @Test fun `the download button has the size of the design, and only downloads`() {
        val v = Vault(context, null); v.addText("https://www.youtube.com/watch?v=dQw4w9WgXcQ", now); var got = 0; var other = 0
        for (videos in listOf(listOf("a"), listOf("a", "b", "c"))) {
            val (all, chips) = show(v, v.all(), { other++ }, { other++ }, { other++ }, videos) { got++ }
            assertEquals(3, chips.size); assertTrue(chips[0].width <= context.dp(186)); assertEquals(context.dp(48), chips[1].width); assertEquals(context.dp(40), chips[1].height)
            val face = chips[1].getChildAt(0) as ViewGroup; assertEquals(if (videos.size == 1) 1 else 2, face.childCount); if (videos.size > 1) assertEquals("3", (face.getChildAt(1) as android.widget.TextView).text)
            assertTrue((chips[0].getChildAt(0) as android.widget.TextView).text.startsWith("www.youtube")); assertEquals("Clear", (chips[2].getChildAt(0) as android.widget.TextView).text)
            if (!all.canScrollHorizontally(1)) assertTrue(centred(chips)); chips[1].performClick()
        }
        assertEquals(2, got); assertEquals(0, other)
    }

    @Test fun `link, download and Clear fit next to each other, also where the row fades out`() {
        val v = Vault(context, null); v.addText("https://www.instagram.com/reel/C1a2b3c4d5e/?igsh=abcdef", now)
        for (more in listOf(false, true)) {
            if (more) for (i in 1..3) v.addText("some other words $i", now - i)
            for (width in listOf(200, 240, 270, 300, 330)) for (count in listOf(1, 4, 12, 50)) {
                val (all, chips) = show(v, v.all(), videos = List(count) { "$it" }, width = width); val what = "$width $count $more"
                assertEquals("Clear bar", chips[2].contentDescription); assertTrue(chips[2].right <= context.dp(width) - if (more) all.horizontalFadingEdgeLength else 0, what); assertTrue(chips[0].width >= context.dp(44), what)
                val face = chips[1].getChildAt(0) as ViewGroup; assertTrue(face.getChildAt(0).left >= context.dp(7) && face.getChildAt(face.childCount - 1).right <= face.width - context.dp(7), what)
                if (width == 330) assertTrue(chips[0].width >= context.dp(if (more) 150 else 180), what)
            }
        }
    }

    @Test fun `few chips stand in the middle, and a long text alone leaves room to clear`() {
        val v = Vault(context, null); val a = v.addText("ok", 1)!!; val b = v.addText("n8n", 2)!!; val long = v.addText("Meeting moved to 3 pm on Tuesday, bring the signed contract", 3)!!
        for (clips in listOf(listOf(a), listOf(b, a))) show(v, clips).let { (all, chips) -> assertTrue(chips.first().left > context.dp(30)); assertTrue(centred(chips)); assertFalse(all.canScrollHorizontally(1)) }
        val (all, chips) = show(v, listOf(long))
        assertTrue(chips[0].width > context.dp(140)); assertTrue(centred(chips)); assertFalse(all.canScrollHorizontally(1)); assertTrue(chips[1].right <= context.dp(300))
    }
}
