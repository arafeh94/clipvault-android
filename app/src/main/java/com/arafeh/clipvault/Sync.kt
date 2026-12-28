// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.arafeh.myapps.sdk.Cloud
import com.arafeh.myapps.sdk.CloudAi
import com.arafeh.myapps.sdk.CloudChange
import com.arafeh.myapps.sdk.CloudException
import com.arafeh.myapps.sdk.CloudListener
import com.arafeh.myapps.sdk.CloudStatus
import androidx.core.content.edit
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/** What this phone knows about what the account has. Ids are those of the account: "i:" and an item's, "t:" a tag's, "f:" a folder's. */
internal class SyncBook(db: SQLiteDatabase) {
    /** Words that are kept on disk as they change. */
    class Page(private val db: SQLiteDatabase, private val table: String) {
        private val map = HashMap<String, String>()
        init { db.rawQuery("SELECT k, v FROM $table", null).use { while (it.moveToNext()) map[it.getString(0)] = it.getString(1) } }
        operator fun get(k: String) = map[k]
        operator fun set(k: String, v: String) { if (map.put(k, v) != v) db.insertWithOnConflict(table, null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE) }
        fun remove(k: String) { if (map.remove(k) != null) db.delete(table, "k = ?", arrayOf(k)) }
        val entries get() = map.entries.map { it.key to it.value }
    }
    /** Id to a fingerprint of how it was sent or received. */
    val synced = Page(db, TABLES[0])
    /** Id to "deleted" or "unpinned" and when: still to be sent. */
    val graves = Page(db, TABLES[1])
    /** "id|tag" and such, to the id of a tag or folder that isn't here yet. */
    val missing = Page(db, TABLES[2])
    /** A tag that was made on two devices: the id that was given up, to the one that stayed. */
    val aliases = Page(db, TABLES[3])
    /** What was copied here and sent: the "sender" this phone is, "since" when, and what each of its places "0" to "9" holds. "was|" and a sender it was before. */
    val copies = Page(db, TABLES[4])
    companion object { val TABLES = listOf("sync_synced", "sync_graves", "sync_missing", "sync_aliases", "sync_copies") }
}

/**
 * Keeps pins, tags and folders the same as in ClipVault on the person's other devices, by the same rules as SyncService.cs in
 * ClipVault for Windows. Main thread only. My Apps does the sending: this app has no internet permission.
 */
open class Sync internal constructor(private val context: Context, private val vault: Vault, door: Cloud.Door? = null, database: String? = "myapps-cloud.db") : CloudListener {
    private val book = vault.book
    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private val problem = { e: Throwable -> if ((e as? CloudException)?.code != "offline") Log.w(TAG, "syncing", e) }
    internal val cloud = if (door == null) Cloud(context, this, database, log = problem) else Cloud(context, this, database, door, problem)
    private val looked = HashMap<String, Long>()  // id -> when it was changed when it was last compared, so unchanged things aren't read again
    private val cannot = HashMap<String, String>() // too big, or not a picture: id -> fingerprint
    private val listeners = LinkedHashSet<() -> Unit>()
    private val viewers = HashSet<Any>()
    private var shrinking = false
    /** How many pins came from the account since signing in. */
    var arrived = 0; private set

    init {
        vault.listen(::lookSoon)
        if (cloud.isSignedIn != (book.copies["sender"] != null)) if (cloud.isSignedIn) newSender() else noSender() // updated while signed in, or stopped while signing out
    }

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun tell() = listeners.toList().forEach { it() }

    val signedIn get() = cloud.isSignedIn
    val status get() = cloud.status
    val arriving get() = cloud.firstTime
    val name get() = cloud.accountName?.ifBlank { null } ?: cloud.accountEmail ?: ""
    val email get() = cloud.accountEmail ?: ""
    open val hasMyApps get() = cloud.hasMyApps
    val oldMyApps get() = cloud.oldMyApps
    /** Changes that didn't leave this phone yet. */
    val toSend get() = cloud.notSent + pictures().size

    fun signInIntent() = cloud.signInIntent()
    fun signedIn(result: Intent?) { arrived = 0; looked.clear(); cannot.clear(); cloud.signedIn(result); newSender(); watch(); tell() }
    /** Everything pinned stays, here and in the account. */
    fun signOut() = cloud.signOut()
    fun openMyApps() = cloud.openMyApps()

    /** The keyboard or the app is on the screen. Changes from other devices arrive at once until a minute after the last one left it. */
    fun seen(by: Any, on: Boolean) {
        if (on) { viewers.add(by); cloud.ai } else viewers.remove(by) // looking at it asks for it again when it is old
        main.removeCallbacks(stop)
        if (viewers.isEmpty()) main.postDelayed(stop, 60_000) else watch()
    }
    private val stop = Runnable { cloud.live = false }
    private fun watch() { if (viewers.isNotEmpty() && cloud.isSignedIn) cloud.live = true }

    override fun status(status: CloudStatus) { if (status == CloudStatus.UpToDate) lookSoon(); tell() }
    override fun aiChanged(ai: CloudAi) = tell()
    override fun signedOut() { cloud.live = false; noSender(); tell() }

    // ---------------- sending ----------------

    private val look = Runnable {
        if (cloud.isSignedIn && !cloud.firstTime) { // the first time everything is sent, once it is asked for
            collect(false).let { if (it.isNotEmpty()) cloud.save(it) }
            shrink()
        }
        tell()
    }
    private fun lookSoon() { main.removeCallbacks(look); main.postDelayed(look, 400) }

    override fun sendEverything() {
        vault.all.filter { it.isImage }.forEach { book.synced.remove("i:${it.id}") } // they follow a few at a time, after what the account has is here
        cloud.save(collect(true))
    }

    /** The changes to send, marked as sent. Removals come first, so something pinned again right after wins. */
    private fun collect(everything: Boolean): List<CloudChange> {
        val list = ArrayList<CloudChange>()
        for ((id, v) in book.graves.entries) {
            val (state, at) = v.split(' ')
            list.add(CloudChange(id, if (state == "unpinned") """{"kind":"unpinned"}""" else null, at.toLong())); book.graves.remove(id)
        }
        val ids = vault.tags.map { "t:${it.id}" } + vault.folders.map { "f:${it.id}" } + vault.all.filter { it.pinned && !it.isImage }.map { "i:${it.id}" }
        for (id in ids) {
            if (!everything && looked[id] == updated(id)) continue
            val e = find(id) ?: continue
            looked[id] = e.updated
            if (!everything && book.synced[id] == e.print) continue
            val text = e.fields.toString()
            if (text.length > Cloud.MAX_ITEM / 3 && text.toByteArray().size > Cloud.MAX_ITEM) { cannot[id] = e.print; continue }
            list.add(CloudChange(id, text, maxOf(e.updated, LONG_AGO))); book.synced[id] = e.print
        }
        return list
    }

    /** Pinned pictures the account doesn't have as they are now. */
    private fun pictures(): List<Clip> = if (!cloud.isSignedIn) emptyList() else vault.all.filter { c ->
        c.pinned && c.isImage && "i:${c.id}".let { id -> val p = find(id)!!.print; book.synced[id] != p && cannot[id] != p }
    }

    /** Makes the small copy of one picture at a time and sends it. A few wait at most, so words never wait for many pictures. */
    private fun shrink() {
        if (shrinking || !cloud.isSignedIn || cloud.firstTime) return
        val c = pictures().maxByOrNull { it.updated } ?: return
        if (cloud.notSent >= 8) { if (status == CloudStatus.UpToDate || status == CloudStatus.Connecting) main.postDelayed(::shrink, 1500); return } // otherwise it goes on when the server is back
        shrinking = true
        val file = vault.fileOf(c)
        background.execute {
            val data = small(file)
            main.post {
                shrinking = false
                val id = "i:${c.id}"; val e = find(id) // it can have changed meanwhile
                if (e != null && cloud.isSignedIn) {
                    if (data == null) cannot[id] = e.print
                    else { book.synced[id] = e.print; cloud.save(listOf(CloudChange(id, e.fields.put("data", data).toString(), maxOf(e.updated, LONG_AGO)))) }
                }
                tell(); shrink()
            }
        }
    }

    private fun small(file: File) = (if (file.name.endsWith(RECEIVED)) file.takeIf { it.exists() }?.readBytes() else Pictures.small(file))?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    // ---------------- copies ----------------
    // The last ten copies of each device are in the account under "c:", the device and a place from 0 to 9. The next one takes the oldest place.

    /** What is copied here goes to the other devices. Without it this phone still gets theirs. */
    var sendsCopies: Boolean
        get() = context.prefs().getBoolean(PREF_COPIES, true)
        set(on) {
            if (on == sendsCopies) return
            context.prefs().edit { putBoolean(PREF_COPIES, on) }
            if (on) book.copies["since"] = "${System.currentTimeMillis()}"
            else { cloud.save(places().map { CloudChange("c:${book.copies["sender"]}:${it.n}", null) }); forgetPlaces() }
            tell()
        }

    private class Place(val n: Int, val hash: String, val sent: Long)
    private fun places() = (0..9).mapNotNull { n -> book.copies["$n"]?.split(' ')?.let { Place(n, it[0], it[1].toLong()) } }
    private fun forgetPlaces() = (0..9).forEach { book.copies.remove("$it") }

    /** After signing in this phone is another sender, and what was copied before stays here. */
    private fun newSender() {
        noSender()
        book.copies["sender"] = Vault.newId().take(8); book.copies["since"] = "${System.currentTimeMillis()}"
    }
    private fun noSender() {
        book.copies["sender"]?.let { book.copies["was|$it"] = "1"; book.copies.remove("sender") } // what it sent is still in the account, and must not come back as from another device
        forgetPlaces(); vault.fromOutside { vault.synced { clear() } }
    }

    /** The person copied this here, or took a screenshot or a photo. */
    fun copied(c: Clip, at: Long) {
        val sender = book.copies["sender"] ?: return
        if (!sendsCopies || at < book.copies["since"]!!.toLong()) return
        if (!c.isImage) return send(sender, c.hash, at, "text", c.text!!)
        val file = vault.fileOf(c)
        background.execute { val data = small(file); if (data != null) main.post { send(sender, c.hash, at, "image", data) } }
    }

    private fun send(sender: String, hash: String, at: Long, type: String, data: String) {
        if (!cloud.isSignedIn || !sendsCopies || sender != book.copies["sender"]) return // that changed while the picture was made smaller
        val sent = ticks(at); val places = places(); val newest = places.maxByOrNull { it.sent }; val same = places.firstOrNull { it.hash == hash }
        if (same != null && (sent <= same.sent || same == newest && sent - same.sent < 2000 * 10_000)) return
        val oldest = places.minByOrNull { it.sent }
        if (same == null && places.size == 10 && sent < oldest!!.sent) return // ten newer ones were faster
        val n = same?.n ?: (0..9).firstOrNull { n -> places.none { it.n == n } } ?: oldest!!.n
        val f = JSONObject().put("kind", "copy").put("type", type).put(if (type == "text") "text" else "data", data).put("copied", sent)
        if (type == "image") f.put("hash", hash)
        val text = f.toString()
        if (text.length > Cloud.MAX_ITEM / 3 && text.toByteArray().size > Cloud.MAX_ITEM) return
        cloud.save("c:$sender:$n", text); book.copies["$n"] = "$hash $sent"
        tell()
    }

    /** Something copied on another device. Returns true when it is so old that it can go from the account, because its device doesn't come any more. */
    private fun SyncedCopies.receive(c: CloudChange): Boolean {
        val sender = COPY.matchEntire(c.id)?.groupValues?.get(1) ?: return false
        if (sender == book.copies["sender"] || book.copies["was|$sender"] != null) return false
        if (c.text == null) { remove(c.id); return false }
        val f = try { JSONObject(c.text) } catch (e: JSONException) { Log.w(TAG, "not readable: ${c.id}", e); return false }
        val sent = f.optLong("copied"); val at = ms(sent); val now = System.currentTimeMillis()
        if (f.optString("kind") != "copy" || at <= 0) return false
        if (now - at > OLD_COPY) { remove(c.id); return true }
        if (has(c.id, sent)) return false // it can have been deleted here
        val copied = minOf(at, now) // the other clock can be ahead
        when (f.optString("type")) {
            "text" -> { val text = str(f, "text"); if (!text.isNullOrBlank() && text.length <= Vault.MAX_TEXT) put(c.id, sent, text, null, Vault.hash(text.toByteArray()), copied) }
            "image" -> {
                val hash = str(f, "hash")?.takeIf { HASH.matches(it) } ?: return false
                val file = File(dir, Vault.newId() + RECEIVED)
                file.writeBytes(try { Base64.decode(str(f, "data") ?: return false, Base64.DEFAULT) } catch (_: IllegalArgumentException) { return false })
                val size = Pictures.size(file)
                if (size.first > 0) put(c.id, sent, null, file.name, hash, copied, size) else file.delete()
            }
        }
        return false
    }

    // ---------------- receiving ----------------

    private class Doc(val id: String, val kind: String?, val at: Long, val f: JSONObject) { // kind is null when it was deleted
        val own get() = id.substring(2)
        val order get() = when { id[0] == 'i' -> if (kind == "item" || kind == "image") 3 else 0; kind == null -> if (id[0] == 'f') 4 else 5; id[0] == 't' -> 1; else -> 2 }
    }

    override fun changed(changes: List<CloudChange>) {
        val docs = changes.mapNotNull { c ->
            if (c.id.length < 3 || c.id[1] != ':' || c.id[0] !in "itf") return@mapNotNull null
            val text = c.text ?: return@mapNotNull Doc(c.id, null, c.at, JSONObject())
            val f = try { JSONObject(text) } catch (e: JSONException) { Log.w(TAG, "not readable: ${c.id}", e); return@mapNotNull null }
            val kind = f.optString("kind")
            if (kind in (if (c.id[0] == 'i') listOf("item", "image", "unpinned") else listOf(if (c.id[0] == 't') "tag" else "folder"))) Doc(c.id, kind, c.at, f) else null // from a newer ClipVault
        }
        val copies = changes.filter { it.id.startsWith("c:") }; val old = ArrayList<CloudChange>()
        if (docs.isEmpty() && copies.isEmpty()) return
        vault.fromOutside {
            docs.sortedBy { it.order }.forEach(::apply) // tags and folders before what is in them, and removing them last
            resolve()
            vault.synced { copies.forEach { if (receive(it)) old.add(CloudChange(it.id, null, it.at + 1)) } } // just after it, so something newer from that device wins
        }
        cloud.save(old)
        if (cloud.firstTime) arrived += docs.count { it.kind == "item" || it.kind == "image" }
        vault.trimAndTell(); tell()
    }

    private fun apply(d: Doc) {
        val here = find(d.id)
        if (here != null && here.print != book.synced[d.id] && here.updated > d.at) return // changed here since; that one is on its way
        if (d.kind == null || d.kind == "unpinned") {
            book.synced.remove(d.id); book.graves.remove(d.id); looked.remove(d.id)
            if (here != null) remove(d)
            return
        }
        // Edited into something that is here too: they become one, in the place of the edited one.
        val hash = if (d.kind == "item") hashOf(d) else ""
        val edited = if (d.kind == "item") vault.clip(d.own)?.takeIf { c -> !c.isImage && c.hash != hash && vault.all.any { it.hash == hash } } else null
        if (edited != null) vault.forget(edited)
        if ((here == null || edited != null) && twin(d)) { edited?.let { keepPlace(it, hash) }; return }
        if (here == null || here.print != printOf(d)) put(d)
        remember(d.id)
        edited?.let { keepPlace(it, hash) }
    }
    private fun keepPlace(was: Clip, hash: String) { vault.all.firstOrNull { it.hash == hash }?.let { vault.set(it.copy(copied = was.copied, received = if (was.pinned) was.received else it.received)) } }
    private fun remember(id: String) { find(id)?.let { book.synced[id] = it.print; looked[id] = it.updated } }

    /**
     * The same thing was pinned, or a tag with the same name was made, on two devices. Both keep the one with the smaller id,
     * so they agree without asking each other, with what was changed last, and the tag, folder and note that only the other one has.
     */
    private fun twin(d: Doc): Boolean {
        if (d.kind == "item" || d.kind == "image") {
            if (vault.clip(d.own) != null) return false // here, but not pinned
            val hash = hashOf(d)
            val twin = vault.all.firstOrNull { it.hash == hash } ?: return false
            if (!twin.pinned) { vault.changeId(twin, d.own); return false }
            val old = "i:${twin.id}"; val newer = d.at > twin.updated
            if (d.own < twin.id) {
                for (k in listOf("|tag", "|folder")) book.missing[old + k]?.let { book.missing.remove(old + k); book.missing[d.id + k] = it }
                vault.changeId(twin, d.own); drop(old)
                if (newer) { put(d); remember(d.id) } else book.synced[d.id] = printOf(d)
            } else {
                drop(d.id)
                if (newer) put(Doc(old, d.kind, d.at, d.f))
            }
            val id = if (d.own < twin.id) d.id else old
            val now = vault.clip(id.substring(2)) ?: return true
            val waits = book.missing["$id|tag"] != null || book.missing["$id|folder"] != null // for a tag or folder of its own
            val other = if (newer) twin else twin.copy(tag = str(d.f, "tag")?.let { lookup("|tag", it) }, folder = str(d.f, "folder")?.let { lookup("|folder", it) }, note = str(d.f, "note"))
            val both = vault.together(now, other).let { if (waits) it.copy(tag = now.tag, folder = now.folder) else it }
            if (both != now) vault.set(both.copy(updated = maxOf(d.at, twin.updated) + 1))
            return true
        }
        if (d.kind == "tag") {
            val name = str(d.f, "name")
            val mine = vault.tags.firstOrNull { it.name.equals(name, true) } ?: return false
            val newer = d.at > mine.updated; val theirs = d.own < mine.id
            book.aliases[if (theirs) mine.id else d.own] = if (theirs) d.own else mine.id
            drop("t:" + if (theirs) mine.id else d.own)
            var tag = mine
            if (theirs) { tag = vault.changeTagId(mine, d.own); book.synced[d.id] = printOf(d) }
            val icon = str(d.f, "icon")
            vault.set(tag.copy(icon = if (icon != null && (newer || tag.icon == null)) icon else tag.icon, updated = maxOf(d.at, mine.updated) + 1))
            return true
        }
        return false
    }
    /** Removes a double from the account. */
    private fun drop(id: String) { book.synced.remove(id); looked.remove(id); book.graves[id] = "deleted ${System.currentTimeMillis()}" }

    private fun put(d: Doc) {
        val f = d.f
        when (d.kind) {
            "tag" -> tagId(d.own).let { id -> val t = vault.tag(id); vault.set(Tag(t?.id ?: d.own, t?.name ?: str(f, "name") ?: "Tag", d.at, str(f, "icon"))) }
            "folder" -> vault.set(Folder(d.own, str(f, "name") ?: "Folder", refer(d.id + "|tab", str(f, "tab")), d.at, refer(d.id + "|parent", str(f, "parent")), vault.folder(d.own)?.created ?: ms(f)))
            else -> {
                val old = vault.clip(d.own); val hash = hashOf(d); val now = System.currentTimeMillis()
                val copied = old?.copied ?: minOf(ms(f), now) // the other clock can be ahead
                val base = if (old != null && old.hash == hash) old else if (d.kind == "item") {
                    if (old?.isImage == true) return
                    Clip(d.own, str(f, "text") ?: "", null, null, hash, copied, true, null, null, null, 0)
                } else {
                    val data = str(f, "data") ?: return
                    val name = (if (d.own.all { it.isLetterOrDigit() }) d.own else Vault.newId()) + RECEIVED
                    val file = File(vault.filesDir, name)
                    file.writeBytes(try { Base64.decode(data, Base64.DEFAULT) } catch (_: IllegalArgumentException) { return })
                    val (w, h) = Pictures.size(file)
                    Clip(d.own, null, name, "image/jpeg", hash, copied, true, null, null, null, 0, width = w, height = h)
                }
                vault.set(base.copy(pinned = true, tag = refer(d.id + "|tag", str(f, "tag")), folder = refer(d.id + "|folder", str(f, "folder")), note = str(f, "note"), updated = d.at, received = old?.received ?: now))
            }
        }
    }
    private fun remove(d: Doc) = when (d.id[0]) {
        't' -> vault.deleteTag(d.own)
        'f' -> vault.deleteFolder(d.own)
        else -> if (d.kind == "unpinned") vault.pin(d.own, false) else vault.delete(d.own)
    }

    // ---------------- tags and folders that things point to ----------------
    // An item can arrive before the folder or tag it is in. What it points to is kept until that is here.

    private fun tagId(id: String): String { var now = id; repeat(20) { now = book.aliases[now] ?: return now }; return now }
    private fun lookup(ref: String, id: String) = if (ref.endsWith("|tag") || ref.endsWith("|tab")) vault.tag(tagId(id))?.id else vault.folder(id)?.id
    private fun refer(ref: String, id: String?): String? {
        val found = id?.let { lookup(ref, it) }
        if (id != null && found == null) book.missing[ref] = id else book.missing.remove(ref)
        return found
    }
    private fun resolve() = book.missing.entries.forEach { (ref, wanted) ->
        val (id, what) = ref.split('|'); val found = lookup(ref, wanted)
        val c = if (id[0] == 'i') vault.clip(id.substring(2))?.takeIf { it.pinned } else null
        val f = if (id[0] == 'f') vault.folder(id.substring(2)) else null
        if (c == null && f == null) book.missing.remove(ref)
        else if (found != null) {
            when (what) {
                "tag" -> vault.set(c!!.copy(tag = c.tag ?: found)); "folder" -> vault.set(c!!.copy(folder = c.folder ?: found))
                "tab" -> vault.set(f!!.copy(tag = f.tag ?: found)); else -> vault.set(f!!.copy(parent = f.parent ?: found))
            }
            book.missing.remove(ref)
        }
    }

    // ---------------- what syncs ----------------

    private class Thing(val print: String, val updated: Long, val fields: JSONObject)

    private fun updated(id: String) = id.substring(2).let { own -> when (id[0]) { 't' -> vault.tag(own)?.updated; 'f' -> vault.folder(own)?.updated; else -> vault.clip(own)?.updated } }

    /** A pin, tag or folder as it is now (a picture without its data), or null when it isn't here or not pinned. */
    private fun find(id: String): Thing? {
        val own = id.substring(2)
        fun thing(updated: Long, vararg f: Pair<String, Any?>) = JSONObject().let { o -> f.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }; Thing(print(o), updated, o) }
        return when (id[0]) {
            't' -> vault.tag(own)?.let { thing(it.updated, "kind" to "tag", "name" to it.name, "icon" to it.icon) }
            'f' -> vault.folder(own)?.let { thing(it.updated, "kind" to "folder", "name" to it.name, "parent" to (it.parent ?: book.missing["$id|parent"]), "tab" to (it.tag ?: book.missing["$id|tab"]), "created" to ticks(it.created)) }
            else -> vault.clip(own)?.takeIf { it.pinned }?.let {
                val what = if (it.isImage) arrayOf<Pair<String, Any?>>("kind" to "image", "hash" to it.hash) else arrayOf("kind" to "item", "text" to it.text)
                thing(it.updated, *what, "tag" to (it.tag ?: book.missing["$id|tag"]), "folder" to (it.folder ?: book.missing["$id|folder"]), "note" to it.note, "created" to ticks(it.copied))
            }
        }
    }

    private fun printOf(d: Doc) = print(d.f)
    /** A fingerprint of what counts as a change. When it was copied doesn't. */
    private fun print(f: JSONObject): String {
        val kind = f.getString("kind")
        val parts = when (kind) { "tag" -> listOf("name", "icon"); "folder" -> listOf("name", "parent", "tab"); "image" -> listOf("hash", "tag", "folder", "note"); else -> listOf("text", "tag", "folder", "note") }
        return Vault.hash((kind + "\u001F" + parts.joinToString("\u001F") { str(f, it) ?: "\u0000" }).toByteArray())
    }
    private fun hashOf(d: Doc) = if (d.kind == "image") str(d.f, "hash") ?: "" else Vault.hash((str(d.f, "text") ?: "").toByteArray())

    companion object {
        private const val TAG = "Sync"
        /** How the file of a picture ends that came from another device. It is the small copy already, and is passed on as it is. */
        internal const val RECEIVED = ".sync.jpg"
        private const val LONG_AGO = 978_307_200_000L // 2001: things from before changes had a time
        private const val PREF_COPIES = "clipvault_sync_copies"
        private const val OLD_COPY = 30 * 24 * 60 * 60_000L
        private val COPY = Regex("c:([0-9a-f]{8}):[0-9]")
        private val HASH = Regex("[0-9a-f]{40}")
        // Times of copying are kept as ClipVault for Windows counts them: steps of 100 ns since the year 1.
        private fun ticks(ms: Long) = if (ms == 0L) 0L else ms * 10_000 + 621_355_968_000_000_000
        private fun ms(ticks: Long) = if (ticks <= 621_355_968_000_000_000) 0 else (ticks - 621_355_968_000_000_000) / 10_000
        private fun ms(f: JSONObject) = ms(f.optLong("created"))
        private fun str(f: JSONObject, k: String): String? = if (f.isNull(k)) null else f.optString(k).ifEmpty { null }

        private var instance: Sync? = null
        internal fun begin(context: Context, vault: Vault) { instance = Sync(context, vault).also { it.cloud.start() } }
        /** Null while the phone wasn't unlocked yet since it started. */
        fun open(context: Context): Sync? = if (Vault.open(context) == null) null else instance
    }
}
