// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.util.concurrent.Executors

/** What can be saved besides copies. Each has its own switch, and its own place in the pictures up to which it was looked at. */
enum class Shots(internal val pref: String) {
    Screen("clipvault_screenshots"),
    /** Photos taken with the camera. */
    Camera("clipvault_photos");
    /** Id of the newest picture that was looked at. */
    internal val last get() = "${pref}_last"
    /** Ids of the pictures up to there that were still being written then. */
    internal val waiting get() = "${pref}_waiting"
    /** When it was turned on. */
    internal val since get() = "${pref}_since"
}

/**
 * Keeps new screenshots and photos as if they were copied. Android doesn't put them on the clipboard, so this needs to be allowed to see pictures.
 * Only the ones taken after it was turned on are kept, and nothing else is read. Of a photo a smaller copy is kept, without the place and what else
 * the camera noted in it, see [Pictures.photo].
 */
object Screenshots {
    private const val TAG = "Screenshots"
    private const val PREF_ASKED = "clipvault_screenshots_asked"
    /** After a long time without the keyboard, or many photos in a row, only the newest are kept. */
    private const val MOST = 20
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private var watching: ContentObserver? = null

    fun allowed(context: Context) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    fun on(context: Context, what: Shots) = context.prefs().getBoolean(what.pref, false) && allowed(context)

    /** Saving screenshots is meant to be on, but Android wants the person to allow it. True only until that was asked once, or the switch was used. */
    fun shouldAsk(context: Context) = context.prefs().let { !it.contains(Shots.Screen.pref) && !it.getBoolean(PREF_ASKED, false) }
    fun asked(context: Context) = context.prefs().edit { putBoolean(PREF_ASKED, true) }

    fun turn(context: Context, what: Shots, on: Boolean) {
        val app = context.applicationContext
        app.prefs().edit { putBoolean(what.pref, on); putLong(what.since, System.currentTimeMillis()); remove(what.last); remove(what.waiting) }
        if (Shots.entries.any { on(app, it) }) start(app) else stop(app)
    }

    /** Also looks for pictures that were taken while the keyboard wasn't running. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (Shots.entries.none { on(app, it) }) return
        if (watching == null) {
            val o = object : ContentObserver(main) {
                val look = Runnable { look(app) }
                override fun onChange(selfChange: Boolean) { main.removeCallbacks(look); main.postDelayed(look, 500) } // Android tells several times about each picture
            }
            app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, o)
            watching = o
        }
        look(app)
    }
    private fun stop(app: Context) { watching?.let { app.contentResolver.unregisterContentObserver(it) }; watching = null }

    private class Shot(val uri: Uri, val mime: String, val at: Long)
    private class Found(val newest: Long, val waiting: Set<String>, val shots: List<Shot>)

    private fun look(app: Context) = background.execute { Shots.entries.forEach { look(app, it) } }
    private fun look(app: Context, what: Shots) {
        val prefs = app.prefs()
        if (!on(app, what)) return
        val last = prefs.getLong(what.last, -1); val waiting = prefs.getStringSet(what.waiting, null).orEmpty()
        val found = try { read(app, what, last, waiting, prefs.getLong(what.since, 0)) } catch (e: Exception) { Log.w(TAG, "the pictures couldn't be read", e); return }
        if (found.newest > last || found.waiting != waiting) prefs.edit { putLong(what.last, found.newest); putStringSet(what.waiting, found.waiting) }
        if (!prefs.getBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, Defaults.PREF_ENABLE_CLIPBOARD_HISTORY)) return // what was taken while nothing is saved doesn't come later either
        main.post { Vault.open(app)?.let { v -> found.shots.forEach { v.addImage(it.uri, it.mime, it.at, what == Shots.Camera) { c -> if (c != null) Sync.open(app)?.copied(c, it.at) } } } }
    }

    /** The pictures after [last] and those that were [waiting]. One that is still being written waits for the next look, also when a newer one is ready first. */
    private fun read(app: Context, what: Shots, last: Long, waiting: Set<String>, since: Long): Found {
        val all = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        @Suppress("DEPRECATION") val place = if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.RELATIVE_PATH else MediaStore.Images.Media.DATA
        val columns = arrayOf(MediaStore.Images.Media._ID, place, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.DATE_TAKEN) +
            if (Build.VERSION.SDK_INT >= 29) arrayOf(MediaStore.Images.Media.IS_PENDING) else emptyArray()
        val which = "${MediaStore.Images.Media._ID} > ?" + if (waiting.isEmpty()) "" else " OR ${MediaStore.Images.Media._ID} IN (${waiting.joinToString { "${it.toLong()}" }})"
        val order = "${MediaStore.Images.Media._ID} ASC"
        val rows = if (Build.VERSION.SDK_INT >= 30) app.contentResolver.query(all, columns, Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, which); putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$last")); putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }, null) else @Suppress("DEPRECATION") app.contentResolver.query(if (Build.VERSION.SDK_INT >= 29) MediaStore.setIncludePending(all) else all, columns, which, arrayOf("$last"), order)
        var newest = maxOf(last, 0); val shots = ArrayList<Shot>(); val later = HashSet<String>()
        rows?.use {
            while (it.moveToNext()) {
                val id = it.getLong(0); newest = maxOf(newest, id)
                val folder = it.getString(1); val name = it.getString(2); val mime = it.getString(3)
                if (last < 0 || !(if (what == Shots.Screen) isScreenshot(folder, name) else isPhoto(folder, name, mime))) continue
                if (Build.VERSION.SDK_INT >= 29 && it.getInt(6) != 0) { later.add("$id"); continue }
                val added = it.getLong(4) * 1000
                // Old photos get a new id when they are edited, copied to the phone or counted anew. Some times are in whole seconds.
                if (what == Shots.Camera && (it.getLong(5).takeIf { t -> t > 0 } ?: added) < since / 1000 * 1000) continue
                shots.add(Shot(ContentUris.withAppendedId(all, id), mime ?: "image/png", added))
            }
        }
        return Found(newest, later, shots.takeLast(MOST))
    }

    internal fun isScreenshot(folder: String?, name: String?) = listOf(folder, name).any { it != null && (it.contains("screenshot", true) || it.contains("screen_shot", true)) }

    /** The camera's own folder: DCIM/Camera, or one such as DCIM/100ANDRO. A photo's raw file is there next to it, and is the same photo. */
    internal fun isPhoto(folder: String?, name: String?, mime: String?) = folder != null && CAMERA.containsMatchIn(folder) && !isScreenshot(folder, name) && mime?.startsWith("image/x-") != true
    private val CAMERA = Regex("(^|/)DCIM/(Camera|\\d{3}\\w{5})/[^/]*$", RegexOption.IGNORE_CASE)
}
