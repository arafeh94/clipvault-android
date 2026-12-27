// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import java.util.concurrent.Executors

/**
 * Keeps new screenshots as if they were copied. Android doesn't put them on the clipboard, so this needs to be allowed to see pictures.
 * Only the ones taken after it was turned on are kept, and nothing else is read.
 */
object Screenshots {
    private const val TAG = "Screenshots"
    private const val PREF_ON = "clipvault_screenshots"
    private const val PREF_ASKED = "clipvault_screenshots_asked"
    private const val PREF_LAST = "clipvault_screenshots_last" // id of the newest picture that was looked at
    val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private var watching: ContentObserver? = null

    fun allowed(context: Context) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    fun on(context: Context) = context.prefs().getBoolean(PREF_ON, false) && allowed(context)

    /** Saving is meant to be on, but Android wants the person to allow it. True only until that was asked once, or the switch was used. */
    fun shouldAsk(context: Context) = context.prefs().let { !it.contains(PREF_ON) && !it.getBoolean(PREF_ASKED, false) }
    fun asked(context: Context) = context.prefs().edit { putBoolean(PREF_ASKED, true) }

    fun turn(context: Context, on: Boolean) {
        val app = context.applicationContext
        app.prefs().edit { putBoolean(PREF_ON, on); remove(PREF_LAST) }
        if (on) start(app) else stop(app)
    }

    /** Also looks for screenshots that were taken while the keyboard wasn't running. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (!on(app)) return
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

    private fun look(app: Context) = background.execute {
        val prefs = app.prefs()
        if (!on(app) || !prefs.getBoolean(helium314.keyboard.latin.settings.Settings.PREF_ENABLE_CLIPBOARD_HISTORY, helium314.keyboard.latin.settings.Defaults.PREF_ENABLE_CLIPBOARD_HISTORY)) return@execute
        val last = prefs.getLong(PREF_LAST, -1)
        val found = try { read(app, last) } catch (e: Exception) { Log.w(TAG, "the pictures couldn't be read", e); return@execute }
        if (found.first > last) prefs.edit { putLong(PREF_LAST, found.first) }
        if (last >= 0) main.post { Vault.open(app)?.let { v -> found.second.forEach { v.addImage(it.uri, it.mime, it.at) { c -> if (c != null) Sync.open(app)?.copied(c, it.at) } } } }
    }

    /** The newest id, and the screenshots after [last]. One that is still being written is left for the next look. */
    private fun read(app: Context, last: Long): Pair<Long, List<Shot>> {
        val all = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        @Suppress("DEPRECATION") val place = if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.RELATIVE_PATH else MediaStore.Images.Media.DATA
        val columns = arrayOf(MediaStore.Images.Media._ID, place, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_ADDED)
        var newest = maxOf(last, 0); val shots = ArrayList<Shot>()
        app.contentResolver.query(all, columns, "${MediaStore.Images.Media._ID} > ?", arrayOf("$last"), "${MediaStore.Images.Media._ID} ASC")?.use {
            while (it.moveToNext()) {
                val id = it.getLong(0); newest = maxOf(newest, id)
                if (isScreenshot(it.getString(1), it.getString(2))) shots.add(Shot(ContentUris.withAppendedId(all, id), it.getString(3) ?: "image/png", it.getLong(4) * 1000))
            }
        }
        return newest to shots.takeLast(20)
    }

    internal fun isScreenshot(folder: String?, name: String?) = listOf(folder, name).any { it != null && (it.contains("screenshot", true) || it.contains("screen_shot", true)) }
}
