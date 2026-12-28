// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.webkit.MimeTypeMap
import androidx.core.content.edit
import androidx.core.content.FileProvider
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Something that was copied. Clips with a tag or in a folder are always pinned, as in ClipVault for Windows.
 * [received] is when a pin arrived from another device, or 0 when it was copied here since. Only this phone knows it: it isn't synced.
 * [width] and [height] are those of a picture as it is seen: 0 when it wasn't measured yet, less when it can't be.
 */
data class Clip(
    val id: String, val text: String?, val file: String?, val mime: String?, val hash: String,
    val copied: Long, val pinned: Boolean, val tag: String?, val folder: String?, val note: String?, val updated: Long, val received: Long = 0,
    val width: Int = 0, val height: Int = 0,
) {
    val isImage get() = file != null
}
/** [icon] is one of those of ClipVault for Windows. This app only keeps it. */
data class Tag(val id: String, val name: String, val updated: Long, val icon: String? = null)
/** [parent] is set for a folder that was made inside another one on a PC. */
data class Folder(val id: String, val name: String, val tag: String?, val updated: Long, val parent: String? = null, val created: Long = 0)

/**
 * Everything ClipVault keeps on this phone. Used from the main thread only; what is on disk is written as things change.
 * It is stored where Android only gives access after the phone was unlocked once, so [open] can fail before that.
 */
class Vault internal constructor(private val context: Context, name: String?) {
    private val db: SQLiteDatabase = Opener(context, name).writableDatabase
    val filesDir = File(context.filesDir, "clips").apply { mkdirs() }
    private val byId = LinkedHashMap<String, Clip>()
    private val tagList = ArrayList<Tag>()
    private val folderList = ArrayList<Folder>()
    private val listeners = LinkedHashSet<() -> Unit>()
    internal val book = SyncBook(db)
    private val copies = SyncedCopies(db, File(context.filesDir, "synced"))
    private var quiet = false

    init {
        db.rawQuery("SELECT id, text, file, mime, hash, copied, pinned, tag, folder, note, updated, received, width, height FROM clips", null).use {
            while (it.moveToNext()) {
                fun s(i: Int) = if (it.isNull(i)) null else it.getString(i)
                byId[it.getString(0)] = Clip(it.getString(0), s(1), s(2), s(3), it.getString(4), it.getLong(5), it.getInt(6) != 0, s(7), s(8), s(9), it.getLong(10), it.getLong(11), it.getInt(12), it.getInt(13))
            }
        }
        db.rawQuery("SELECT id, name, updated, icon FROM tags ORDER BY rowid", null).use { while (it.moveToNext()) tagList.add(Tag(it.getString(0), it.getString(1), it.getLong(2), if (it.isNull(3)) null else it.getString(3))) }
        db.rawQuery("SELECT id, name, tag, updated, parent, created FROM folders", null).use {
            while (it.moveToNext()) folderList.add(Folder(it.getString(0), it.getString(1), if (it.isNull(2)) null else it.getString(2), it.getLong(3), if (it.isNull(4)) null else it.getString(4), it.getLong(5)))
        }
        val used = byId.values.mapNotNullTo(HashSet()) { it.file }
        filesDir.listFiles()?.forEach { if (it.name !in used) it.delete() } // left over when the app was stopped halfway
    }

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { if (!quiet) listeners.toList().forEach { it() } }

    // ---------------- reading ----------------

    val tags: List<Tag> get() = tagList
    val folders: List<Folder> get() = folderList.sortedBy { title(it).lowercase() }
    fun clip(id: String) = byId[id] ?: copies.find(id)
    fun tag(id: String?) = tagList.firstOrNull { it.id == id }
    fun folder(id: String?) = folderList.firstOrNull { it.id == id }
    /** Folders inside folders come from a PC. Here they are all in one list, with where they are in their name. */
    fun title(f: Folder): String {
        val names = arrayListOf(f.name); var up = folder(f.parent)
        while (up != null && names.size < 10) { names.add(0, up.name); up = folder(up.parent) }
        return names.joinToString(" / ")
    }
    /** Every clip, the last one copied first. */
    fun all(): List<Clip> = byId.values.sortedByDescending { it.copied }
    /** What was copied here and isn't pinned: pins have their own place. */
    fun recent(): List<Clip> = all().filter { !it.pinned }
    /** The last things copied on the person's other devices, the newest first. They aren't in any other list. */
    fun synced(): List<Clip> = copies.list(pinnedHashes())
    private fun pinnedHashes() = byId.values.filter { it.pinned }.mapTo(HashSet()) { it.hash }
    /** Pins with this tag, or without any filter, that aren't in a folder. */
    fun pins(tag: String? = null): List<Clip> = all().filter { it.pinned && it.folder == null && (tag == null || it.tag == tag) }
    fun foldersOf(tag: String? = null): List<Folder> = folders.filter { it.tag == tag }
    fun inFolder(id: String): List<Clip> = all().filter { it.folder == id }

    fun search(words: String): List<Clip> {
        val parts = words.trim().split(' ').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return emptyList()
        return (all() + synced()).filter { c -> parts.all { w -> c.text?.contains(w, true) == true || c.note?.contains(w, true) == true || folder(c.folder)?.let(::title)?.contains(w, true) == true } }
            .sortedByDescending { it.pinned }.distinctBy { it.hash }
    }

    fun uri(c: Clip): Uri = FileProvider.getUriForFile(context, context.getString(R.string.clipboard_provider_authority), fileOf(c))
    fun fileOf(c: Clip) = File(if (SyncedCopies.isSynced(c.id)) copies.dir else filesDir, c.file!!)

    // ---------------- copies ----------------

    /** Keeps copied text. The same text again only moves it to the top. */
    fun addText(text: String, at: Long = now(), pinned: Boolean = false): Clip? {
        if (text.isBlank() || text.length > MAX_TEXT) return null
        return add(Clip(newId(), text, null, null, hash(text.toByteArray()), at, pinned, null, null, null, now()))
    }

    /** Keeps a copied picture, or the smaller copy of a [photo]. Reading it happens in the background; [done] gets the clip, or null when it can't be kept. */
    fun addImage(uri: Uri, from: String, at: Long = now(), photo: Boolean = false, done: (Clip?) -> Unit = {}) {
        val mime = if (photo) "image/jpeg" else from
        background.execute {
            val id = newId()
            val name = id + "." + (MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "img")
            val target = File(filesDir, name)
            val sum = MessageDigest.getInstance("SHA-1")
            fun readPhoto(): Boolean {
                val jpeg = Pictures.photo(context.contentResolver, uri) ?: return false
                target.writeBytes(jpeg); sum.reset(); sum.update(jpeg)
                return context.contentResolver.query(uri, null, null, null, null)?.use { it.moveToFirst() } == true // thrown away meanwhile, it isn't listed any more
            }
            fun read(): Boolean = try {
                if (photo) return readPhoto()
                var size = 0L
                sum.reset()
                context.contentResolver.openInputStream(uri)?.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            if (size > MAX_IMAGE) return@use
                            sum.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                        }
                    }
                }
                size in 1..MAX_IMAGE
            } catch (e: Exception) { Log.w(TAG, "a copied picture couldn't be read", e); false }
            var ok = read()
            repeat(3) { if (!ok) { Thread.sleep(700); ok = read() } } // a new screenshot can still be on its way to the disk
            val (w, h) = if (ok) Pictures.size(target) else 0 to 0
            main.post {
                val clip = if (ok) add(Clip(id, null, name, mime, hex(sum.digest()), at, false, null, null, null, now(), width = w, height = h)) else null
                if (clip?.file != name) target.delete()
                done(clip)
            }
        }
    }

    /** Pictures from before their size was kept: measured once, in the background. */
    internal fun measure() {
        val old = byId.values.filter { it.isImage && it.width == 0 }
        if (old.isNotEmpty()) background.execute {
            val sizes = old.map { it.id to Pictures.size(fileOf(it)) }
            main.post { fromOutside { sizes.forEach { (id, s) -> byId[id]?.let { put(it.copy(width = s.first, height = s.second)) } } } }
        }
    }

    private fun add(new: Clip): Clip {
        val same = byId.values.firstOrNull { it.hash == new.hash }
        val clip = same?.copy(copied = maxOf(new.copied, same.copied), received = 0, pinned = same.pinned || new.pinned, updated = if (new.pinned && !same.pinned) now() else same.updated) ?: new
        if (clip != same) { put(clip); trim(); changed() }
        return clip
    }

    /** Removes the oldest clips that aren't pinned when there are more than the person wants to keep. */
    fun trim(keep: Int = context.prefs().getInt(PREF_KEEP, KEEP)) {
        byId.values.filter { !it.pinned }.sortedByDescending { it.copied }.drop(keep).forEach { drop(it) }
    }
    fun trimAndTell() { trim(); changed() }
    fun clearRecent() { byId.values.filter { !it.pinned }.forEach { drop(it) }; changed() }

    // ---------------- changing ----------------

    fun pin(id: String, on: Boolean) = edit(id) { if (on) it.copy(pinned = true) else it.copy(pinned = false, tag = null, folder = null, received = 0) }
    fun setTag(id: String, tag: String?) = edit(id) { it.copy(tag = tag, pinned = it.pinned || tag != null, folder = it.folder?.takeIf { f -> folder(f)?.tag == tag }) }
    fun setFolder(id: String, folder: String?) = edit(id) { it.copy(folder = folder, pinned = it.pinned || folder != null, tag = if (folder != null) folder(folder)?.tag else it.tag) }
    fun setNote(id: String, note: String) = edit(id) { it.copy(note = note.trim().ifEmpty { null }, pinned = it.pinned || note.isNotBlank()) }
    /** Only the words change: the clip stays the same one, in its place. When another clip says this already, the two become one. */
    fun setText(id: String, text: String) {
        val old = byId[id] ?: return
        if (old.isImage || text.isBlank() || text.length > MAX_TEXT || text == old.text) return
        val hash = hash(text.toByteArray())
        val same = byId.values.filter { it.id != id && it.hash == hash }
        put(same.fold(old.copy(text = text, hash = hash)) { a, b -> together(a, b) }.copy(updated = after(old)))
        same.forEach { drop(it) }
        changed()
    }
    /** [first] with what only [second] has: being pinned, the tag and folder, the note. */
    internal fun together(first: Clip, second: Clip): Clip {
        val place = first.folder == null && (first.tag == null || first.tag == second.tag)
        val notes = listOfNotNull(first.note, second.note?.takeIf { first.note?.contains(it) != true })
        return first.copy(pinned = first.pinned || second.pinned, tag = if (place) second.tag else first.tag, folder = if (place) second.folder else first.folder, note = notes.joinToString(" \u00B7 ").ifEmpty { null })
    }
    /** Something from another device only goes away here. */
    fun delete(id: String) { byId[id]?.let { drop(it); changed() } ?: copies.find(id)?.let { copies.hide(it.hash); changed() } }

    private fun edit(id: String, change: (Clip) -> Clip) {
        val old = byId[id] ?: return copies.find(id)?.let { keep(it, change) } ?: Unit
        val new = change(old)
        if (new == old) return
        if (old.pinned && !new.pinned) gone("i:$id", "unpinned")
        put(new.copy(updated = after(old))); changed()
    }
    /** Something from another device was pinned, or got a tag or folder: from now on it is a pin like any other. */
    private fun keep(copy: Clip, change: (Clip) -> Clip) {
        val here = byId.values.firstOrNull { it.hash == copy.hash }
        val new = change(here ?: copy.copy(id = newId(), received = now()))
        if (!new.pinned) return
        if (here == null && copy.file != null && !fileOf(copy).renameTo(File(filesDir, copy.file))) return
        copies.hide(copy.hash)
        put(new.copy(updated = here?.let(::after) ?: now())); changed()
    }
    /** Now, but never before the change it follows: that can come from a device with a clock that is ahead, and would win. */
    private fun after(old: Clip) = maxOf(now(), old.updated + 1)

    /** The tag with this name, made when there is none. */
    fun addTag(name: String): Tag? {
        val clean = name.trim().ifEmpty { return null }
        tagList.firstOrNull { it.name.equals(clean, true) }?.let { return it }
        return Tag(newId(), clean, now()).also { tagList.add(it); put(it); changed() }
    }
    fun renameTag(id: String, name: String) {
        val i = tagList.indexOfFirst { it.id == id }
        val clean = name.trim()
        if (i < 0 || clean.isEmpty() || tagList.any { it.id != id && it.name.equals(clean, true) }) return
        tagList[i] = tagList[i].copy(name = clean, updated = now()); put(tagList[i]); changed()
    }
    /** The clips and folders that had it stay, without a tag. */
    fun deleteTag(id: String) {
        byId.values.filter { it.tag == id }.forEach { put(it.copy(tag = null, updated = now())) }
        folderList.forEachIndexed { i, f -> if (f.tag == id) { folderList[i] = f.copy(tag = null, updated = now()); put(folderList[i]) } }
        tagList.removeAll { it.id == id }
        db.delete("tags", "id = ?", arrayOf(id)); gone("t:$id", "deleted"); changed()
    }

    fun addFolder(name: String, tag: String? = null): Folder? {
        val clean = name.trim().ifEmpty { return null }
        folderList.firstOrNull { it.tag == tag && it.parent == null && it.name.equals(clean, true) }?.let { return it }
        return Folder(newId(), clean, tag, now(), null, now()).also { folderList.add(it); put(it); changed() }
    }
    fun renameFolder(id: String, name: String) {
        val i = folderList.indexOfFirst { it.id == id }
        val clean = name.trim()
        if (i < 0 || clean.isEmpty()) return
        folderList[i] = folderList[i].copy(name = clean, updated = now()); put(folderList[i]); changed()
    }
    /** The clips and folders in it stay, outside of it. */
    fun deleteFolder(id: String) {
        val parent = folder(id)?.parent
        byId.values.filter { it.folder == id }.forEach { put(it.copy(folder = parent, updated = now())) }
        folderList.forEachIndexed { i, f -> if (f.parent == id) { folderList[i] = f.copy(parent = parent, updated = now()); put(folderList[i]) } }
        folderList.removeAll { it.id == id }
        db.delete("folders", "id = ?", arrayOf(id)); gone("f:$id", "deleted"); changed()
    }

    // ---------------- for syncing ----------------

    /** What other devices changed: told once at the end, and not sent back. */
    internal fun fromOutside(what: () -> Unit) {
        quiet = true; db.beginTransaction()
        try { what(); db.setTransactionSuccessful() } finally { db.endTransaction(); quiet = false }
        changed()
    }
    internal val all: Collection<Clip> get() = byId.values
    /** Changes what was copied on other devices. */
    internal fun synced(what: SyncedCopies.() -> Unit) { copies.what(); copies.trim(pinnedHashes()) }
    /** Something the account knows about isn't here any more. */
    private fun gone(id: String, state: String) { if (!quiet && book.synced[id] != null) { book.synced.remove(id); book.graves[id] = "$state ${now()}" } }
    internal fun set(c: Clip) = put(c)
    internal fun set(t: Tag) { val i = tagList.indexOfFirst { it.id == t.id }; if (i < 0) tagList.add(t) else tagList[i] = t; put(t) }
    internal fun set(f: Folder) { val i = folderList.indexOfFirst { it.id == f.id }; if (i < 0) folderList.add(f) else folderList[i] = f; put(f) }
    /** Takes it out without telling the other devices. */
    internal fun forget(c: Clip) { byId.remove(c.id); db.delete("clips", "id = ?", arrayOf(c.id)) }
    internal fun changeId(c: Clip, id: String): Clip { byId.remove(c.id); db.delete("clips", "id = ?", arrayOf(c.id)); return c.copy(id = id).also { put(it) } }
    /** The clips and folders that have it say so by its id, so they changed too. */
    internal fun changeTagId(t: Tag, id: String): Tag {
        val new = t.copy(id = id); tagList[tagList.indexOf(t)] = new; db.delete("tags", "id = ?", arrayOf(t.id)); put(new)
        byId.values.filter { it.tag == t.id }.forEach { put(it.copy(tag = id, updated = now())) }
        folderList.forEachIndexed { i, f -> if (f.tag == t.id) { folderList[i] = f.copy(tag = id, updated = now()); put(folderList[i]) } }
        return new
    }

    // ---------------- disk ----------------

    private fun put(c: Clip) {
        db.insertWithOnConflict("clips", null, ContentValues().apply {
            put("id", c.id); put("text", c.text); put("file", c.file); put("mime", c.mime); put("hash", c.hash); put("copied", c.copied)
            put("pinned", c.pinned); put("tag", c.tag); put("folder", c.folder); put("note", c.note); put("updated", c.updated); put("received", c.received); put("width", c.width); put("height", c.height)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        byId[c.id] = c
    }
    private fun put(t: Tag) { db.insertWithOnConflict("tags", null, ContentValues().apply { put("id", t.id); put("name", t.name); put("updated", t.updated); put("icon", t.icon) }, SQLiteDatabase.CONFLICT_REPLACE) }
    private fun put(f: Folder) {
        db.insertWithOnConflict("folders", null, ContentValues().apply { put("id", f.id); put("name", f.name); put("tag", f.tag); put("updated", f.updated); put("parent", f.parent); put("created", f.created) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    private fun drop(c: Clip) {
        if (c.pinned) gone("i:${c.id}", "deleted")
        byId.remove(c.id)
        db.delete("clips", "id = ?", arrayOf(c.id))
        if (c.file != null) fileOf(c).delete()
    }
    internal fun close() = db.close()

    private class Opener(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, 4) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE clips (id TEXT PRIMARY KEY, text TEXT, file TEXT, mime TEXT, hash TEXT NOT NULL, copied INTEGER NOT NULL, pinned INTEGER NOT NULL, tag TEXT, folder TEXT, note TEXT, updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE tags (id TEXT PRIMARY KEY, name TEXT NOT NULL, updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE folders (id TEXT PRIMARY KEY, name TEXT NOT NULL, tag TEXT, updated INTEGER NOT NULL)")
            onUpgrade(db, 1, 4)
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE tags ADD COLUMN icon TEXT")
                db.execSQL("ALTER TABLE folders ADD COLUMN parent TEXT")
                db.execSQL("ALTER TABLE folders ADD COLUMN created INTEGER NOT NULL DEFAULT 0")
                SyncBook.TABLES.dropLast(1).forEach { db.execSQL("CREATE TABLE $it (k TEXT PRIMARY KEY, v TEXT NOT NULL)") }
            }
            if (oldVersion < 3) for (column in listOf("received", "width", "height")) db.execSQL("ALTER TABLE clips ADD COLUMN $column INTEGER NOT NULL DEFAULT 0")
            if (oldVersion < 4) { db.execSQL(SyncedCopies.TABLE); db.execSQL("CREATE TABLE ${SyncBook.TABLES.last()} (k TEXT PRIMARY KEY, v TEXT NOT NULL)") }
        }
    }

    companion object {
        private const val TAG = "Vault"
        const val PREF_KEEP = "clipvault_keep"
        const val KEEP = 500
        const val MAX_TEXT = 500_000 // one row has to fit in the 2 MB that Android reads at a time
        const val MAX_IMAGE = 20_000_000L
        private val main = Handler(Looper.getMainLooper())
        private val background = Executors.newSingleThreadExecutor()
        private var instance: Vault? = null

        /** Null while the phone wasn't unlocked yet since it started. */
        fun open(context: Context): Vault? {
            instance?.let { return it }
            val app = context.applicationContext ?: context
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && app.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return null
            return try { Vault(app, "clipvault.db").also { instance = it; it.measure() } } catch (e: Exception) { Log.e(TAG, "the clips couldn't be opened", e); null }
                ?.also { try { Sync.begin(app, it) } catch (e: Exception) { Log.e(TAG, "syncing couldn't start", e) } } // the clips work without it
        }

        private fun now() = System.currentTimeMillis()
        internal fun newId() = UUID.randomUUID().toString().replace("-", "")
        internal fun hash(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-1").digest(bytes))
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
