// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.arafeh.myapps.sdk.Cloud
import com.arafeh.myapps.sdk.CloudStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SyncTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** An account, by the rules of the server: the newest change of a thing stays. */
    private class Server {
        class Row(val seq: Long, val at: Long, val data: String?, val by: String)
        val rows = LinkedHashMap<String, Row>(); var seq = 0L; var down = false; var ended = false; val sent = ArrayList<String>()
        fun door(who: String) = object : Cloud.Door {
            override fun ask(what: String, body: String?): Cloud.Answer = synchronized(this@Server) {
                if (down) return answer(0, "")
                if (ended) return answer(401, """{"error":"Sign in first","code":"signed-out"}""")
                if (what.startsWith("POST /v1/sync")) {
                    val c = JSONObject(body!!).getJSONArray("changes")
                    for (i in 0 until c.length()) c.getJSONObject(i).let { x ->
                        val id = x.getString("id"); sent.add(id)
                        if ((rows[id]?.at ?: Long.MIN_VALUE) < x.getLong("at")) rows[id] = Row(++seq, x.getLong("at"), if (x.isNull("data")) null else x.getString("data"), who)
                    }
                    return answer(200, """{"epoch":"e1"}""")
                }
                if (what.startsWith("GET /v1/sync")) {
                    val after = Regex("after=(\\d+)").find(what)!!.groupValues[1].toLong(); val list = JSONArray()
                    rows.filter { it.value.seq > after }.toList().sortedBy { it.second.seq }.forEach { (id, r) -> list.put(JSONObject().put("id", id).put("at", r.at).put("data", r.data ?: JSONObject.NULL).put("mine", r.by == who)) }
                    return answer(200, JSONObject().put("epoch", "e1").put("last", seq).put("more", false).put("changes", list).toString())
                }
                if (what == "POST /v1/sign-out") return answer(200, "{}")
                throw IOException("not in this test")
            }
        }
        private fun answer(status: Int, text: String) = Cloud.Answer(status, 0, text.byteInputStream())
    }

    private inner class Phone(name: String, server: Server) {
        val vault = Vault(context, null); val sync = Sync(context, vault, server.door(name), null)
        init { sync.cloud.start(); all.add(this) }
        fun signIn() { sync.signedIn(null); settle() }
        /** Looks at what is new, as when the keyboard opens. */
        fun open() { sync.cloud.live = false; sync.cloud.live = true; settle() }
        fun recent() = vault.recent().map { it.text }
        fun pins() = vault.pins().mapNotNull { it.text }.toSet()
    }
    private val all = ArrayList<Phone>()
    @After fun close() = all.forEach { it.sync.cloud.close() }

    private fun settle() {
        val main = shadowOf(Looper.getMainLooper()); var calm = 0
        for (i in 0 until 600) {
            main.idleFor(Duration.ofMillis(100)); Thread.sleep(15)
            calm = if (all.all { !it.sync.signedIn || (it.sync.toSend == 0 && it.sync.status == CloudStatus.UpToDate) || it.sync.status == CloudStatus.Offline }) calm + 1 else 0
            if (calm > 30) return
        }
        error("never settled: " + all.map { "${it.sync.status} ${it.sync.toSend}" })
    }

    @Test fun `pins tags and folders reach another phone, and only pins`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        val tag = a.vault.addTag("Work")!!; val folder = a.vault.addFolder("Letters", tag.id)!!
        val c = a.vault.addText("hello", 1000)!!; a.vault.setFolder(c.id, folder.id); a.vault.setNote(c.id, "a note")
        a.vault.addText("only copied", 2000)
        a.signIn(); b.signIn()
        val got = b.vault.clip(c.id)!!
        assertEquals("hello", got.text); assertEquals("a note", got.note); assertEquals(folder.id, got.folder); assertEquals(tag.id, got.tag); assertEquals(1000, got.copied)
        assertEquals("Work", b.vault.tag(tag.id)?.name); assertEquals(1, b.vault.all().size); assertEquals(1, b.sync.arrived)

        b.vault.setNote(c.id, "changed there"); settle(); a.open()
        assertEquals("changed there", a.vault.clip(c.id)?.note)
        val before = s.seq; a.open(); b.open(); assertEquals(before, s.seq, "what was received must not be sent back")
        b.vault.pin(c.id, false); settle(); a.open()
        assertEquals(false, a.vault.clip(c.id)?.pinned)
        b.vault.deleteTag(tag.id); settle(); a.open()
        assertNull(a.vault.tag(tag.id)); assertNull(a.vault.folder(folder.id)!!.tag)
    }

    @Test fun `the same text and tag made on two phones become one`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        val ta = a.vault.addTag("Work")!!; val tb = b.vault.addTag("work")!!
        a.vault.setTag(a.vault.addText("same")!!.id, ta.id); b.vault.setTag(b.vault.addText("same")!!.id, tb.id)
        a.signIn(); b.signIn(); a.open(); b.open(); a.open()
        assertEquals(1, a.vault.all.size); assertEquals(a.vault.all.map { it.id }, b.vault.all.map { it.id })
        assertEquals(1, a.vault.tags.size); assertEquals(a.vault.tags.map { it.id }, b.vault.tags.map { it.id })
        assertEquals(a.vault.tags[0].id, a.vault.all.first().tag); assertEquals(a.vault.tags[0].id, b.vault.all.first().tag)
        assertEquals(2, s.rows.values.count { it.data != null })
    }

    @Test fun `changes wait for the internet, and the last change wins`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        val c = a.vault.addText("x", pinned = true)!!; a.signIn(); b.signIn()
        s.down = true
        a.vault.setNote(c.id, "first"); Thread.sleep(20); b.vault.setNote(c.id, "second"); a.vault.addText("offline", pinned = true); settle()
        assertTrue(a.sync.toSend > 0)
        s.down = false
        b.open(); a.open(); b.open()
        assertEquals("second", a.vault.clip(c.id)?.note); assertEquals("second", b.vault.clip(c.id)?.note); assertEquals(setOf("x", "offline"), b.pins())
    }

    @Test fun `being signed out keeps the pins, and signing in again brings both sides together`() {
        val s = Server(); val a = Phone("a", s)
        a.vault.addText("kept", pinned = true); a.signIn()
        s.ended = true; a.vault.addText("later", pinned = true); settle()
        assertEquals(false, a.sync.signedIn); assertEquals(setOf("kept", "later"), a.pins())
        s.ended = false; a.signIn()
        assertEquals(2, s.rows.size)
    }

    @Test fun `what arrives after signing in is on top of Recent, and an edit doesn't bring it back up`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        val old = a.vault.addText("old pin", pinned = true)!!; a.signIn(); b.vault.addText("copied here"); b.signIn()
        assertEquals(setOf("old pin"), b.pins()); assertEquals(listOf<String?>("copied here"), b.recent(), "not what was there already")

        val tag = a.vault.addTag("Work")!!; val folder = a.vault.addFolder("Letters", tag.id)!!
        val c = a.vault.addText("sent", 1000)!!; a.vault.setFolder(c.id, folder.id); settle(); b.open()
        assertEquals(listOf<String?>("sent", "copied here"), b.recent())
        assertEquals(listOf(true, tag.id, folder.id, 1000L), b.vault.clip(c.id)!!.run { listOf(pinned, this.tag, this.folder, copied) })
        assertTrue(a.recent().isEmpty(), "pinned on that phone itself")

        b.vault.addText("newer"); Thread.sleep(5)
        val came = b.vault.clip(c.id)!!.received
        a.vault.setNote(c.id, "a note"); a.vault.setNote(old.id, "a note"); a.vault.setTag(old.id, tag.id); settle(); b.open()
        assertEquals("a note", b.vault.clip(old.id)?.note); assertEquals(came, b.vault.clip(c.id)!!.received)
        assertEquals(listOf<String?>("newer", "sent", "copied here"), b.recent())
        assertTrue(s.rows.values.none { "received" in it.data.orEmpty() })

        val before = s.seq
        b.vault.clearRecent(); settle(); a.open(); b.open()
        assertTrue(b.recent().isEmpty()); assertEquals(before, s.seq, "clearing stays on this phone"); assertEquals(2, b.vault.all.size); assertEquals(2, a.vault.all.size)
    }

    @Test fun `getting everything again puts nothing in Recent, and neither do old pins of a device that signs in later`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        a.vault.addText("one", pinned = true); a.signIn(); b.signIn()
        a.vault.addText("two", pinned = true); settle(); b.open(); assertEquals(listOf<String?>("two"), b.recent())
        val came = b.vault.recent().first().received
        b.sync.signOut(); settle()
        a.vault.addText("while away", pinned = true); settle(); b.signIn()
        assertEquals(setOf("one", "two", "while away"), b.pins()); assertEquals(listOf<String?>("two"), b.recent()); assertEquals(came, b.vault.recent().first().received)

        val now = System.currentTimeMillis(); val ahead = (now + 3_600_000) * 10_000 + 621_355_968_000_000_000
        fun pc(id: String, at: Long) { s.rows["i:$id"] = Server.Row(++s.seq, at, """{"kind":"item","text":"$id","tag":null,"folder":null,"note":null,"created":$ahead}""", "pc") }
        pc("long ago", now - Vault.RECEIVED_STAYS - 1000); pc("just now", now); b.open()
        assertTrue("long ago" in b.pins()); assertEquals(listOf<String?>("just now", "two"), b.recent())
        Thread.sleep(5); b.vault.addText("copied after"); assertEquals("copied after", b.recent().first(), "also when the clock of the PC is ahead")
    }

    @Test fun `text that was only copied here goes to the top when it arrives as a pin, and stays one clip`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s); a.signIn(); b.signIn()
        b.vault.addText("same", 1); b.vault.addText("other", 2)
        val c = a.vault.addText("same", pinned = true)!!; settle(); b.open()
        assertEquals(listOf<String?>("same", "other"), b.recent()); assertEquals(true, b.vault.clip(c.id)?.pinned)
        a.vault.pin(c.id, false); settle(); b.open()
        assertEquals(listOf<String?>("other", "same"), b.recent()); assertEquals(false, b.vault.clip(c.id)?.pinned)
    }

    private fun Phone.is1(id: String, text: String) { assertEquals(listOf<String?>(text), vault.all().map { it.text }); assertEquals(id, vault.all().single().id) }

    @Test fun `an edited pin changes on the other phone, in its place, and the old words are gone`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s); a.signIn(); b.signIn()
        val tag = a.vault.addTag("Work")!!; val c = a.vault.addText("old", 1000)!!; a.vault.setTag(c.id, tag.id); a.vault.setNote(c.id, "n"); settle(); b.open()
        val had = b.vault.clip(c.id)!!; Thread.sleep(5); b.vault.addText("newer")
        a.vault.setText(c.id, "new"); settle(); b.open(); a.open()
        val got = b.vault.clip(c.id)!!
        assertEquals(had.copy(text = "new", hash = got.hash, updated = got.updated), got); assertEquals(listOf<String?>("newer", "new"), b.recent())
        a.is1(c.id, "new"); assertEquals(1, s.rows.values.count { it.data?.contains("item") == true }); assertTrue(s.rows.values.none { it.data?.contains("\"old\"") == true })
        b.vault.setText(c.id, "back"); settle(); a.open(); a.is1(c.id, "back"); assertEquals("n", a.vault.clip(c.id)?.note)
        a.sync.signOut(); settle(); a.vault.setText(c.id, "while signed out"); a.signIn(); b.open()
        a.is1(c.id, "while signed out"); assertEquals(setOf("while signed out"), b.vault.all().filter { it.pinned }.map { it.text }.toSet())
    }

    @Test fun `the same pin edited on both phones without internet ends with the last words`() {
        for (aFirst in listOf(true, false)) {
            val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
            val c = a.vault.addText("old", pinned = true)!!; a.signIn(); b.signIn()
            s.down = true
            val (first, last) = if (aFirst) a to b else b to a
            first.vault.setText(c.id, "first"); Thread.sleep(20); last.vault.setText(c.id, "last"); settle()
            s.down = false; a.open(); b.open(); a.open(); b.open()
            a.is1(c.id, "last"); b.is1(c.id, "last"); assertEquals(1, s.rows.values.count { it.data != null })
        }
    }

    @Test fun `editing a pin into another one leaves one on both phones`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        val tag = a.vault.addTag("Work")!!; val x = a.vault.addText("x", 1, true)!!; val y = a.vault.addText("y", 2)!!; a.vault.setTag(y.id, tag.id); a.vault.setNote(y.id, "of y")
        a.signIn(); b.signIn()
        a.vault.setText(x.id, "y"); settle(); b.open(); a.open()
        for (p in listOf(a, b)) { p.is1(x.id, "y"); assertEquals(tag.id to "of y", p.vault.clip(x.id)!!.run { this.tag to note }) }
        assertNull(s.rows["i:${y.id}"]!!.data)
    }

    @Test fun `a pin edited into what another phone has already becomes one there too`() {
        for (smaller in listOf(true, false)) {
            val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
            fun pin(p: Phone, id: String, text: String, at: Long) = p.vault.set(Clip(id, text, null, null, Vault.hash(text.toByteArray()), at, true, null, null, null, 5000))
            pin(a, "m", "x", 10); val tag = b.vault.addTag("Work")!!
            a.signIn(); b.signIn(); s.down = true
            val other = if (smaller) "a" else "z"
            pin(b, other, "y", 20); b.vault.setTag(other, tag.id); Thread.sleep(20)
            a.vault.setNote("m", "of x"); a.vault.setText("m", "y"); settle()
            s.down = false; a.open(); b.open(); a.open(); b.open(); a.open()
            val id = if (smaller) "a" else "m"
            for (p in listOf(a, b)) { p.is1(id, "y"); assertEquals(tag.id to "of x", p.vault.clip(id)!!.run { this.tag to note }) }
            assertEquals(setOf("t:${tag.id}", "i:$id"), s.rows.filter { it.value.data != null }.keys)
            val before = s.seq; a.open(); b.open(); assertEquals(before, s.seq, "calm afterwards")
        }
    }

    @Test fun `an edit takes the place of a copy of the same words, also when the clock of the PC is ahead`() {
        val s = Server(); val a = Phone("a", s); val now = System.currentTimeMillis()
        fun pc(id: String, text: String, at: Long) { s.rows["i:$id"] = Server.Row(++s.seq, at, """{"kind":"item","text":"$text","tag":null,"folder":null,"note":null,"created":638000000000000000}""", "pc") }
        pc("3", "old", now); a.signIn(); val place = a.vault.clip("3")!!.copied; a.vault.addText("new")
        pc("3", "new", now + 3_600_000); a.open(); a.is1("3", "new")
        assertEquals(place, a.vault.clip("3")!!.copied); assertTrue(a.recent().isEmpty(), "an edit isn't news")
        a.vault.setText("3", "mine"); settle(); a.open(); a.is1("3", "mine")
        assertEquals("mine", JSONObject(s.rows["i:3"]!!.data!!).getString("text"))
    }

    @Test fun `folders inside folders from a PC keep their place`() {
        val s = Server(); val a = Phone("a", s); val t = 638_000_000_000_000_000
        s.rows["f:2"] = Server.Row(1, 5000, """{"kind":"folder","name":"Child","parent":"1","tab":null,"created":$t}""", "pc")
        s.rows["f:1"] = Server.Row(2, 5000, """{"kind":"folder","name":"Top","parent":null,"tab":null,"created":$t}""", "pc")
        s.rows["t:9"] = Server.Row(3, 5000, """{"kind":"tag","name":"Bank","icon":"glyph:E1"}""", "pc")
        s.rows["i:3"] = Server.Row(4, 5000, """{"kind":"item","text":"in it","tag":"9","folder":"2","note":null,"created":$t}""", "pc")
        s.rows["i:4"] = Server.Row(5, 5000, """{"kind":"something new"}""", "pc"); s.seq = 5
        a.signIn()
        assertEquals("Top / Child", a.vault.title(a.vault.folder("2")!!)); assertEquals("2", a.vault.clip("3")?.folder); assertEquals("9", a.vault.clip("3")?.tag)
        assertEquals(5, s.seq, "nothing to send back")
        a.vault.renameTag("9", "Money"); settle()
        assertEquals("glyph:E1", JSONObject(s.rows["t:9"]!!.data!!).getString("icon"), "the icon the PC chose stays")
        a.vault.deleteFolder("1"); settle(); assertEquals("Child", a.vault.title(a.vault.folder("2")!!)); assertNull(s.rows["f:1"]!!.data)
    }

    private fun picture(v: Vault, w: Int, h: Int, color: Int = Color.TRANSPARENT): Clip {
        val f = File(context.cacheDir, "p$w$h$color.png"); val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); b.eraseColor(color); b.setPixel(3, 3, Color.RED)
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        var got: Clip? = null; v.addImage(Uri.fromFile(f), "image/png") { got = it }
        repeat(200) { if (got == null) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) } }
        return got!!
    }

    @Test fun `a pinned picture arrives small, and is passed on as it is`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        val c = picture(a.vault, 3200, 1000); a.signIn(); b.signIn()
        assertTrue(s.rows.isEmpty(), "not pinned")
        a.vault.pin(c.id, true); settle(); b.open()
        val got = assertNotNull(b.vault.clip(c.id)); assertEquals(c.hash, got.hash); assertTrue(got.isImage)
        val small = BitmapFactory.decodeFile(b.vault.fileOf(got).path); assertEquals(1600, small.width); assertEquals(500, small.height); assertEquals(1600 to 500, got.width to got.height); assertEquals(3200 to 1000, c.width to c.height); assertEquals(Color.WHITE, small.getPixel(800, 250))
        assertEquals(3200, BitmapFactory.decodeFile(a.vault.fileOf(a.vault.clip(c.id)!!).path).width, "the original stays")

        val data = JSONObject(s.rows["i:${c.id}"]!!.data!!).getString("data")
        b.vault.setNote(c.id, "n"); settle(); a.open()
        assertEquals("n", a.vault.clip(c.id)?.note); assertEquals(data, JSONObject(s.rows["i:${c.id}"]!!.data!!).getString("data"))
        assertEquals(3200, BitmapFactory.decodeFile(a.vault.fileOf(a.vault.clip(c.id)!!).path).width)
        b.vault.delete(c.id); settle(); a.open(); assertNull(a.vault.clip(c.id))
    }

    @Test fun `many pictures all arrive`() {
        val s = Server(); val a = Phone("a", s); val b = Phone("b", s)
        for (i in 1..20) a.vault.pin(picture(a.vault, 100 + i, 100, Color.rgb(i * 10, 0, 0)).id, true)
        a.vault.addText("words", pinned = true)
        a.signIn(); b.signIn()
        assertEquals(21, b.vault.all.size)
        assertEquals("i:" + a.vault.pins().first { it.text == "words" }.id, s.sent.first(), "words go first")
    }
}
