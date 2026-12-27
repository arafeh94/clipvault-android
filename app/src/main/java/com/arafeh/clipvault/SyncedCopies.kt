// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * The last things that were copied on the person's other devices, by the rules that ClipVault for Windows has too. They are apart from
 * the clips, so nothing here counts for the history, is cleared with it or is sent. Pinning one makes a clip of it, see [Vault].
 */
internal class SyncedCopies(private val db: SQLiteDatabase, val dir: File) {
    /** What a place of another device holds. [clip] is null when it was pinned, deleted or pushed out here: then it stays away until there is something new. */
    private class Copy(val place: String, val sent: Long, val clip: Clip?)
    private val copies = LinkedHashMap<String, Copy>()

    init {
        dir.mkdirs()
        db.rawQuery("SELECT place, sent, text, file, hash, copied, width, height FROM synced_copies", null).use {
            while (it.moveToNext()) {
                val place = it.getString(0); val sent = it.getLong(1); val text = if (it.isNull(2)) null else it.getString(2); val file = if (it.isNull(3)) null else it.getString(3)
                copies[place] = Copy(place, sent, if (text == null && file == null) null else clip(place, sent, text, file, it.getString(4), it.getLong(5), it.getInt(6), it.getInt(7)))
            }
        }
        val used = copies.values.mapNotNullTo(HashSet()) { it.clip?.file }
        dir.listFiles()?.forEach { if (it.name !in used) it.delete() } // left over when the app was stopped halfway
    }

    /** The newest from all devices together, without what is [pinned] here. The same thing copied on two devices is there once. */
    fun list(pinned: Set<String>): List<Clip> =
        copies.values.filter { it.clip != null }.sortedByDescending { it.sent }.map { it.clip!! }.filter { it.hash !in pinned }.sortedByDescending { it.copied }.distinctBy { it.hash }.take(MOST)
    fun find(id: String): Clip? = if (isSynced(id)) copies.values.firstNotNullOfOrNull { c -> c.clip?.takeIf { it.id == id } } else null
    fun has(place: String, sent: Long) = copies[place]?.sent == sent

    /** With [text], or the [file] of a picture that is in [dir]. */
    fun put(place: String, sent: Long, text: String?, file: String?, hash: String, copied: Long, size: Pair<Int, Int> = 0 to 0) =
        put(Copy(place, sent, clip(place, sent, text, file, hash, copied, size.first, size.second)))
    fun remove(place: String) { copies.remove(place)?.let { db.delete("synced_copies", "place = ?", arrayOf(place)); it.clip?.file?.let { f -> File(dir, f).delete() } } }
    /** Takes this out, wherever it was copied. */
    fun hide(hash: String) = copies.values.filter { it.clip?.hash == hash }.forEach { put(Copy(it.place, it.sent, null)) }
    /** What isn't in the list any more doesn't come back, and its pictures go. */
    fun trim(pinned: Set<String>) {
        val stay = list(pinned).mapTo(HashSet()) { it.id }
        copies.values.filter { it.clip != null && it.clip.id !in stay }.forEach { put(Copy(it.place, it.sent, null)) }
    }
    fun clear() = copies.keys.toList().forEach(::remove)

    private fun put(c: Copy) {
        copies.put(c.place, c)?.clip?.file?.let { if (it != c.clip?.file) File(dir, it).delete() }
        db.insertWithOnConflict("synced_copies", null, ContentValues().apply {
            put("place", c.place); put("sent", c.sent); put("text", c.clip?.text); put("file", c.clip?.file); put("hash", c.clip?.hash ?: ""); put("copied", c.clip?.copied ?: 0); put("width", c.clip?.width ?: 0); put("height", c.clip?.height ?: 0)
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    /** The id says when it was copied too, so something new in the same place is another clip. */
    private fun clip(place: String, sent: Long, text: String?, file: String?, hash: String, copied: Long, width: Int, height: Int) =
        Clip("$place:$sent", text, file, file?.let { "image/jpeg" }, hash, copied, false, null, null, null, 0, width = width, height = height)

    companion object {
        const val MOST = 10
        const val TABLE = "CREATE TABLE synced_copies (place TEXT PRIMARY KEY, sent INTEGER NOT NULL, text TEXT, file TEXT, hash TEXT NOT NULL, copied INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL)"
        fun isSynced(id: String) = id.startsWith("c:")
    }
}
