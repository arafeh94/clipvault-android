// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VaultTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun texts(l: List<Clip>) = l.map { it.text }

    @Test fun `the same text again moves to the top and stays one clip`() {
        val v = Vault(context, null)
        v.addText("a", 1); v.addText("b", 2); v.addText("a", 3)
        assertEquals(listOf<String?>("a", "b"), texts(v.recent()))
        assertNull(v.addText("  \n"))
        assertNull(v.addText("x".repeat(Vault.MAX_TEXT + 1)))
    }

    @Test fun `only the newest are kept, and pins always stay`() {
        val v = Vault(context, null)
        val old = v.addText("old pin", 1)!!; v.pin(old.id, true)
        for (i in 2L..6L) v.addText("c$i", i)
        v.trim(2)
        assertEquals(listOf<String?>("c6", "c5"), texts(v.recent())); assertEquals(listOf<String?>("c6", "c5", "old pin"), texts(v.all()))
        v.clearRecent()
        assertEquals(listOf<String?>("old pin"), texts(v.all())); assertTrue(v.recent().isEmpty())
    }

    @Test fun `a tag or a folder pins, and unpinning takes both away`() {
        val v = Vault(context, null)
        val c = v.addText("14 King Street")!!
        val work = v.addTag("Work")!!
        val box = v.addFolder("Addresses", work.id)!!
        v.setFolder(c.id, box.id)
        assertEquals(listOf(true, work.id, box.id), v.clip(c.id)!!.run { listOf(pinned, tag, folder) })
        assertTrue(v.pins().isEmpty()) // it is in the folder
        assertEquals(1, v.inFolder(box.id).size)
        v.setTag(c.id, null) // the folder belongs to the tag
        assertNull(v.clip(c.id)!!.folder)
        v.setFolder(c.id, box.id); v.pin(c.id, false)
        assertEquals(listOf(false, null, null), v.clip(c.id)!!.run { listOf(pinned, tag, folder) })
    }

    @Test fun `deleting a tag or folder keeps the clips`() {
        val v = Vault(context, null)
        val t = v.addTag("Work")!!
        assertEquals(t, v.addTag(" work "))
        val f = v.addFolder("Bank", t.id)!!
        val c = v.addText("IBAN")!!; v.setFolder(c.id, f.id)
        v.deleteTag(t.id)
        assertNull(v.folder(f.id)!!.tag); assertNull(v.clip(c.id)!!.tag)
        v.deleteFolder(f.id)
        assertEquals(listOf<String?>("IBAN"), texts(v.pins()))
    }

    @Test fun `search looks in text, notes and folder names`() {
        val v = Vault(context, null)
        val a = v.addText("14 King Street", 1)!!; v.addText("King size bed", 2); val c = v.addText("4411", 3)!!
        v.setNote(c.id, "gate of the king")
        assertEquals(listOf<String?>("4411", "King size bed", "14 King Street"), texts(v.search("king")))
        assertEquals(listOf<String?>("14 King Street"), texts(v.search("street  king")))
        v.setFolder(a.id, v.addFolder("Addresses")!!.id)
        assertEquals(listOf<String?>("14 King Street"), texts(v.search("addr")))
        assertTrue(v.search(" ").isEmpty())
    }

    @Test fun `everything is there again after a restart`() {
        val v = Vault(context, "test.db")
        val c = v.addText("keep me")!!
        val t = v.addTag("Links")!!
        v.setTag(c.id, t.id); v.setNote(c.id, "why")
        val before = v.clip(c.id)
        v.close()
        val again = Vault(context, "test.db")
        assertEquals(before, again.clip(c.id)); assertEquals(listOf(t), again.tags)
        assertNotNull(again.clip(c.id)!!.note)
        again.close()
    }

    @Test fun `knows a screenshot by its folder or name`() {
        assertTrue(Screenshots.isScreenshot("Pictures/Screenshots/", "1.png"))
        assertTrue(Screenshots.isScreenshot("DCIM/Screenshots/", "Screenshot_20261227_050100_WhatsApp.jpg"))
        assertTrue(Screenshots.isScreenshot("/storage/emulated/0/Pictures/Screenshots/a.png", null))
        assertFalse(Screenshots.isScreenshot("DCIM/Camera/", "IMG_1.jpg"))
    }
}
