// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.FoldableUtils
import helium314.keyboard.latin.utils.SubtypeSettings
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
    private fun shown(v: Vault?, type: Int = words, on: Boolean = true, takes: Array<String> = emptyArray(), at: Long = now) = StripClips.pick(v, on, type, takes, at).map { it.text ?: it.id }

    @Test fun `the eight newest, with what arrived and pictures, newest first`() {
        val v = Vault(context, null)
        for (i in 1..9) v.addText("c$i", now - 1000 + i)
        v.picture("p", now - 500)
        v.set(v.addText("arrived", 5, true)!!.copy(received = now - 400))
        assertEquals(listOf("arrived", "p", "c9", "c8", "c7", "c6", "c5", "c4"), shown(v))
        v.clearRecent(); assertTrue(shown(v).isEmpty())
    }

    @Test fun `a pin is only there while it was just copied`() {
        val v = Vault(context, null); val minute = 60_000L
        v.addText("copy", now - 10 * minute); v.addText("old pin", now - 4 * minute, true); v.addText("new pin", now - 2 * minute, true)
        assertEquals(listOf("new pin", "copy"), shown(v)); assertEquals(listOf("copy"), shown(v, at = now + 2 * minute))
    }

    @Test fun `nothing for passwords, when it is turned off, or while the phone is locked`() {
        val v = Vault(context, null); v.addText("4411", now)
        for (type in listOf(words or InputType.TYPE_TEXT_VARIATION_PASSWORD, words or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, words or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)) assertTrue(shown(v, type).isEmpty())
        assertTrue(shown(v, on = false).isEmpty()); assertTrue(shown(null).isEmpty()); assertEquals(listOf("4411"), shown(v))
    }

    @Test fun `only numbers for number fields, and pictures only where they can go`() {
        val v = Vault(context, null)
        v.addText("4411", now - 3); v.addText("12.5", now - 2); v.addText("Order 5531", now - 1); v.picture("p", now)
        assertEquals(listOf("12.5", "4411"), shown(v, InputType.TYPE_CLASS_NUMBER))
        assertEquals("p", shown(v, takes = arrayOf("image/*")).first()); assertEquals("p", shown(v, takes = arrayOf("image/gif", "image/png")).first())
        assertFalse("p" in shown(v, takes = arrayOf("image/gif"))); assertFalse("p" in shown(v, words or InputType.TYPE_TEXT_VARIATION_URI)); assertFalse("p" in shown(v, InputType.TYPE_CLASS_PHONE))
    }

    @Test fun `chips have the sizes of the design, and one alone may be wide`() {
        FoldableUtils.init(context); Settings.init(context); SubtypeSettings.init(context); Settings.getInstance().loadSettings(context)
        val v = Vault(context, null); val long = "Meeting moved to 3 pm on Tuesday"; var tapped = ""; var held = ""
        v.addText(long, now); v.picture("p", now - 1); v.addText("ok", now - 2)
        fun show(clips: List<Clip>) = StripClips.view(context, v, clips, { _, c -> tapped = c.id }, { held = it.id }).apply {
            measure(View.MeasureSpec.makeMeasureSpec(context.dp(300), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(context.dp(40), View.MeasureSpec.EXACTLY)); layout(0, 0, measuredWidth, measuredHeight)
        } as ViewGroup
        val clips = StripClips.pick(v, true, words, emptyArray(), now)
        val chips = ((show(clips) as HorizontalScrollView).getChildAt(0) as ViewGroup).children.toList()
        assertEquals(context.dp(140), chips[0].width); assertEquals(context.dp(44), chips[1].width); assertEquals(context.dp(6), chips[1].left - chips[0].right)
        for (c in chips) { assertEquals(context.dp(40), c.height); assertEquals(context.dp(34), (c as ViewGroup).getChildAt(0).height) }
        chips[1].performClick(); chips[2].performLongClick(); assertEquals("p", tapped); assertEquals(clips[2].id, held)
        val alone = show(clips.take(1)).getChildAt(0); assertTrue(alone.width > context.dp(140) && alone.width <= context.dp(300))
    }
}
