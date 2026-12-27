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

    private fun received(v: Vault, text: String, copied: Long, at: Long) = v.addText(text, copied, true)!!.copy(received = at).also { v.set(it) }

    @Test fun `what arrived from another device is in Recent by when it arrived, for a week`() {
        val v = Vault(context, null); val week = Vault.RECEIVED_STAYS; val now = 10 * week
        v.addText("before", now - 10); v.addText("own pin", now - 5, true)
        val c = received(v, "arrived", 1, now); v.setTag(c.id, v.addTag("Work")!!.id); v.setFolder(c.id, v.addFolder("Letters")!!.id)
        assertEquals(listOf<String?>("arrived", "before"), texts(v.recent(now)))
        v.addText("after", now + 10)
        assertEquals(listOf<String?>("after", "arrived", "before"), texts(v.recent(now + 10)))
        assertEquals(listOf<String?>("after", "own pin", "before", "arrived"), texts(v.all()), "other lists keep their order")
        v.addText("arrived", now + 20)
        assertEquals(listOf<String?>("arrived", "after", "before"), texts(v.recent(now + 20)))
        assertEquals(3, v.recent(now + week - 1).size); assertEquals(listOf<String?>("after", "before"), texts(v.recent(now + week)))
        assertTrue(v.clip(c.id)!!.pinned); assertEquals(1, v.search("arrived").size)
    }

    @Test fun `unpinning what arrived makes it like any other clip`() {
        val v = Vault(context, null); val now = System.currentTimeMillis()
        val c = received(v, "arrived", 1, now); v.addText("copied", 2)
        v.pin(c.id, false)
        assertEquals(listOf<String?>("copied", "arrived"), texts(v.recent()))
        v.pin(c.id, true)
        assertEquals(listOf<String?>("copied"), texts(v.recent()))
    }

    @Test fun `editing changes the words of a clip and nothing else`() {
        val v = Vault(context, null)
        val c = v.addText("frist", 1)!!; v.addText("newer", 2)
        v.setFolder(c.id, v.addFolder("Letters", v.addTag("Work")!!.id)!!.id); v.setNote(c.id, "why")
        val before = v.clip(c.id)!!
        v.setText(c.id, "first\n second ")
        val after = v.clip(c.id)!!
        assertEquals(before.copy(text = "first\n second ", hash = after.hash, updated = after.updated), after); assertTrue(after.updated > before.updated)
        assertEquals(listOf<String?>("newer", "first\n second "), texts(v.all()))
        assertEquals(c.id, v.addText("first\n second ", 3)!!.id); assertEquals("frist", v.addText("frist", 4)!!.text); assertEquals(3, v.all().size)
        for (no in listOf(" \n", "", "x".repeat(Vault.MAX_TEXT + 1), after.text!!)) v.setText(c.id, no)
        assertEquals(after.copy(copied = 3), v.clip(c.id))
        val picture = Clip("p", null, "p.png", "image/png", "h", 1, false, null, null, null, 0); v.set(picture)
        v.setText("p", "words"); assertEquals(picture, v.clip("p"))
    }

    @Test fun `editing a clip into another one leaves one with what both had`() {
        val v = Vault(context, null); val work = v.addTag("Work")!!; val home = v.addTag("Home")!!; val box = v.addFolder("Letters", work.id)!!
        val a = v.addText("a", 1)!!; val b = v.addText("b", 2)!!
        v.setFolder(b.id, box.id); v.setNote(b.id, "of b")
        v.setText(a.id, "b")
        assertEquals(listOf(a.id), v.all().map { it.id })
        assertEquals(listOf("b", 1L, true, work.id, box.id, "of b"), v.clip(a.id)!!.run { listOf(text, copied, pinned, tag, folder, note) })
        val c = v.addText("c", 3)!!; v.setTag(c.id, home.id); v.setNote(c.id, "of c")
        v.setText(c.id, "b")
        assertEquals(listOf(home.id, null, "of c \u00B7 of b"), v.all().single().run { listOf(tag, folder, note) })
        v.addText("copied", 9); v.setText(c.id, "copied"); assertTrue(v.all().single().pinned)
    }

    /** The clips database as version 1 or 2 of it was, with a pin and a copy. */
    private fun oldDatabase(name: String, version: Int) = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
        db.execSQL("CREATE TABLE clips (id TEXT PRIMARY KEY, text TEXT, file TEXT, mime TEXT, hash TEXT NOT NULL, copied INTEGER NOT NULL, pinned INTEGER NOT NULL, tag TEXT, folder TEXT, note TEXT, updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE tags (id TEXT PRIMARY KEY, name TEXT NOT NULL, updated INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE folders (id TEXT PRIMARY KEY, name TEXT NOT NULL, tag TEXT, updated INTEGER NOT NULL)")
        db.execSQL("INSERT INTO tags VALUES ('t', 'Work', 5)"); db.execSQL("INSERT INTO folders VALUES ('f', 'Letters', 't', 6)")
        if (version == 2) {
            db.execSQL("ALTER TABLE tags ADD COLUMN icon TEXT"); db.execSQL("ALTER TABLE folders ADD COLUMN parent TEXT"); db.execSQL("ALTER TABLE folders ADD COLUMN created INTEGER NOT NULL DEFAULT 0")
            listOf("sync_synced", "sync_graves", "sync_missing", "sync_aliases").forEach { db.execSQL("CREATE TABLE $it (k TEXT PRIMARY KEY, v TEXT NOT NULL)") }
            db.execSQL("UPDATE tags SET icon = 'glyph:E1'"); db.execSQL("UPDATE folders SET created = 4"); db.execSQL("INSERT INTO sync_synced VALUES ('i:p', 'print')")
        }
        db.execSQL("INSERT INTO clips VALUES ('p', 'pin', NULL, NULL, 'h1', 1, 1, 't', 'f', 'why', 7)")
        db.execSQL("INSERT INTO clips VALUES ('i', NULL, 'i.png', 'image/png', 'h3', 0, 1, NULL, NULL, NULL, 9)")
        db.execSQL("INSERT INTO clips VALUES ('c', 'copy', NULL, NULL, 'h2', 2, 0, NULL, NULL, NULL, 8)")
        db.version = version
    }

    @Test fun `databases of older versions keep everything, and nothing in them just arrived`() {
        for (version in 1..2) {
            oldDatabase("old$version.db", version)
            repeat(2) { // upgraded, and then opened again
                val v = Vault(context, "old$version.db"); val two = version == 2
                assertEquals(Clip("p", "pin", null, null, "h1", 1, true, "t", "f", "why", 7, 0), v.clip("p"))
                assertEquals(Clip("c", "copy", null, null, "h2", 2, false, null, null, null, 8, 0), v.clip("c"))
                assertEquals(Clip("i", null, "i.png", "image/png", "h3", 0, true, null, null, null, 9, 0, 0, 0), v.clip("i")); assertEquals(3, v.all().size)
                assertEquals(listOf(Tag("t", "Work", 5, if (two) "glyph:E1" else null)), v.tags)
                assertEquals(listOf(Folder("f", "Letters", "t", 6, null, if (two) 4 else 0)), v.folders)
                assertEquals(if (two) "print" else null, v.book.synced["i:p"])
                assertEquals(listOf<String?>("copy"), texts(v.recent()))
                v.close()
            }
        }
    }

    @Test fun `when something arrived is still known after a restart`() {
        val v = Vault(context, "arrived.db"); val now = System.currentTimeMillis()
        val c = received(v, "arrived", 1, now); v.close()
        val again = Vault(context, "arrived.db")
        assertEquals(now, again.clip(c.id)!!.received); assertEquals(listOf<String?>("arrived"), texts(again.recent()))
        again.close()
    }

    @Test fun `knows a screenshot by its folder or name`() {
        assertTrue(Screenshots.isScreenshot("Pictures/Screenshots/", "1.png"))
        assertTrue(Screenshots.isScreenshot("DCIM/Screenshots/", "Screenshot_20261227_050100_WhatsApp.jpg"))
        assertTrue(Screenshots.isScreenshot("/storage/emulated/0/Pictures/Screenshots/a.png", null))
        assertFalse(Screenshots.isScreenshot("DCIM/Camera/", "IMG_1.jpg"))
    }
}
