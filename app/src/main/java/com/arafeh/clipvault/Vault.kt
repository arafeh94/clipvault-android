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

/** Something that was copied. Clips with a tag or in a folder are always pinned, as in ClipVault for Windows. */
data class Clip(
    val id: String, val text: String?, val file: String?, val mime: String?, val hash: String,
    val copied: Long, val pinned: Boolean, val tag: String?, val folder: String?, val note: String?, val updated: Long,
) {
    val isImage get() = file != null
}
data class Tag(val id: String, val name: String, val updated: Long)
data class Folder(val id: String, val name: String, val tag: String?, val updated: Long)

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

    init {
        db.rawQuery("SELECT id, text, file, mime, hash, copied, pinned, tag, folder, note, updated FROM clips", null).use {
            while (it.moveToNext()) {
                fun s(i: Int) = if (it.isNull(i)) null else it.getString(i)
                byId[it.getString(0)] = Clip(it.getString(0), s(1), s(2), s(3), it.getString(4), it.getLong(5), it.getInt(6) != 0, s(7), s(8), s(9), it.getLong(10))
            }
        }
        db.rawQuery("SELECT id, name, updated FROM tags ORDER BY rowid", null).use { while (it.moveToNext()) tagList.add(Tag(it.getString(0), it.getString(1), it.getLong(2))) }
        db.rawQuery("SELECT id, name, tag, updated FROM folders", null).use {
            while (it.moveToNext()) folderList.add(Folder(it.getString(0), it.getString(1), if (it.isNull(2)) null else it.getString(2), it.getLong(3)))
        }
        val used = byId.values.mapNotNullTo(HashSet()) { it.file }
        filesDir.listFiles()?.forEach { if (it.name !in used) it.delete() } // left over when the app was stopped halfway
    }

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { listeners.toList().forEach { it() } }

    // ---------------- reading ----------------

    val tags: List<Tag> get() = tagList
    val folders: List<Folder> get() = folderList.sortedBy { it.name.lowercase() }
    fun clip(id: String) = byId[id]
    fun tag(id: String?) = tagList.firstOrNull { it.id == id }
    fun folder(id: String?) = folderList.firstOrNull { it.id == id }
    fun recent(): List<Clip> = byId.values.sortedByDescending { it.copied }
    /** Pins with this tag, or without any filter, that aren't in a folder. */
    fun pins(tag: String? = null): List<Clip> = recent().filter { it.pinned && it.folder == null && (tag == null || it.tag == tag) }
    fun foldersOf(tag: String? = null): List<Folder> = folders.filter { it.tag == tag }
    fun inFolder(id: String): List<Clip> = recent().filter { it.folder == id }

    fun search(words: String): List<Clip> {
        val all = words.trim().split(' ').filter { it.isNotEmpty() }
        if (all.isEmpty()) return emptyList()
        return recent().filter { c -> all.all { w -> c.text?.contains(w, true) == true || c.note?.contains(w, true) == true || folder(c.folder)?.name?.contains(w, true) == true } }
            .sortedByDescending { it.pinned }
    }

    fun uri(c: Clip): Uri = FileProvider.getUriForFile(context, context.getString(R.string.clipboard_provider_authority), fileOf(c))
    fun fileOf(c: Clip) = File(filesDir, c.file!!)

    // ---------------- copies ----------------

    /** Keeps copied text. The same text again only moves it to the top. */
    fun addText(text: String, at: Long = now(), pinned: Boolean = false): Clip? {
        if (text.isBlank() || text.length > MAX_TEXT) return null
        return add(Clip(newId(), text, null, null, hash(text.toByteArray()), at, pinned, null, null, null, now()))
    }

    /** Keeps a copied picture. Reading it happens in the background; [done] gets the clip, or null when it can't be kept. */
    fun addImage(uri: Uri, mime: String, at: Long = now(), done: (Clip?) -> Unit = {}) {
        background.execute {
            val id = newId()
            val name = id + "." + (MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "img")
            val target = File(filesDir, name)
            val sum = MessageDigest.getInstance("SHA-1")
            fun read(): Boolean = try {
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
            main.post {
                val clip = if (ok) add(Clip(id, null, name, mime, hex(sum.digest()), at, false, null, null, null, now())) else null
                if (clip?.file != name) target.delete()
                done(clip)
            }
        }
    }

    private fun add(new: Clip): Clip {
        val same = byId.values.firstOrNull { it.hash == new.hash }
        val clip = same?.copy(copied = maxOf(new.copied, same.copied), pinned = same.pinned || new.pinned, updated = if (new.pinned && !same.pinned) now() else same.updated) ?: new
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

    fun pin(id: String, on: Boolean) = edit(id) { if (on) it.copy(pinned = true) else it.copy(pinned = false, tag = null, folder = null) }
    fun setTag(id: String, tag: String?) = edit(id) { it.copy(tag = tag, pinned = it.pinned || tag != null, folder = it.folder?.takeIf { f -> folder(f)?.tag == tag }) }
    fun setFolder(id: String, folder: String?) = edit(id) { it.copy(folder = folder, pinned = it.pinned || folder != null, tag = if (folder != null) folder(folder)?.tag else it.tag) }
    fun setNote(id: String, note: String) = edit(id) { it.copy(note = note.trim().ifEmpty { null }, pinned = it.pinned || note.isNotBlank()) }
    fun delete(id: String) { byId[id]?.let { drop(it); changed() } }

    private fun edit(id: String, change: (Clip) -> Clip) {
        val old = byId[id] ?: return
        val new = change(old)
        if (new != old) { put(new.copy(updated = now())); changed() }
    }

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
        db.delete("tags", "id = ?", arrayOf(id)); changed()
    }

    fun addFolder(name: String, tag: String? = null): Folder? {
        val clean = name.trim().ifEmpty { return null }
        folderList.firstOrNull { it.tag == tag && it.name.equals(clean, true) }?.let { return it }
        return Folder(newId(), clean, tag, now()).also { folderList.add(it); put(it); changed() }
    }
    fun renameFolder(id: String, name: String) {
        val i = folderList.indexOfFirst { it.id == id }
        val clean = name.trim()
        if (i < 0 || clean.isEmpty()) return
        folderList[i] = folderList[i].copy(name = clean, updated = now()); put(folderList[i]); changed()
    }
    /** The clips in it stay pinned, outside of it. */
    fun deleteFolder(id: String) {
        byId.values.filter { it.folder == id }.forEach { put(it.copy(folder = null, updated = now())) }
        folderList.removeAll { it.id == id }
        db.delete("folders", "id = ?", arrayOf(id)); changed()
    }

    // ---------------- disk ----------------

    private fun put(c: Clip) {
        db.insertWithOnConflict("clips", null, ContentValues().apply {
            put("id", c.id); put("text", c.text); put("file", c.file); put("mime", c.mime); put("hash", c.hash); put("copied", c.copied)
            put("pinned", c.pinned); put("tag", c.tag); put("folder", c.folder); put("note", c.note); put("updated", c.updated)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        byId[c.id] = c
    }
    private fun put(t: Tag) { db.insertWithOnConflict("tags", null, ContentValues().apply { put("id", t.id); put("name", t.name); put("updated", t.updated) }, SQLiteDatabase.CONFLICT_REPLACE) }
    private fun put(f: Folder) {
        db.insertWithOnConflict("folders", null, ContentValues().apply { put("id", f.id); put("name", f.name); put("tag", f.tag); put("updated", f.updated) }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    private fun drop(c: Clip) {
        byId.remove(c.id)
        db.delete("clips", "id = ?", arrayOf(c.id))
        if (c.file != null) fileOf(c).delete()
    }
    internal fun close() = db.close()

    private class Opener(context: Context, name: String?) : SQLiteOpenHelper(context, name, null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE clips (id TEXT PRIMARY KEY, text TEXT, file TEXT, mime TEXT, hash TEXT NOT NULL, copied INTEGER NOT NULL, pinned INTEGER NOT NULL, tag TEXT, folder TEXT, note TEXT, updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE tags (id TEXT PRIMARY KEY, name TEXT NOT NULL, updated INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE folders (id TEXT PRIMARY KEY, name TEXT NOT NULL, tag TEXT, updated INTEGER NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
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
            return try { Vault(app, "clipvault.db").also { instance = it } } catch (e: Exception) { Log.e(TAG, "the clips couldn't be opened", e); null }
        }

        private fun now() = System.currentTimeMillis()
        private fun newId() = UUID.randomUUID().toString().replace("-", "")
        private fun hash(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-1").digest(bytes))
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
