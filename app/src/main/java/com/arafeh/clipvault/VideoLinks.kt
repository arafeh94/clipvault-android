// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.LruCache
import helium314.keyboard.latin.utils.Log

/** Finds links to one video, or to a list of them, on YouTube, TikTok and Instagram. The Downloader app has the same rules. */
internal object VideoLinks {
    /** Only what can be in a link, so words right behind it aren't taken for a part of it. */
    private val LINK = Regex("https?://([^/?#\\s]+)([a-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]*)", RegexOption.IGNORE_CASE)
    private val YOUTUBE = Regex("/(?:shorts|live)/([\\w-]+)/?")
    private val ONE = Regex("/([\\w-]+)/?")
    private val TIKTOK = Regex("/@[\\w.-]+/video/(\\d+)/?")
    private val TIKTOK_SHORT = Regex("/t/([\\w-]+)/?")
    private val INSTAGRAM = Regex("(?:/[\\w.]+)?/(?:reels?|p|tv)/([\\w-]+)/?")
    private val INSTAGRAM_SHARE = Regex("/share/((?:(?:reels?|p|tv)/)?[\\w-]+)/?")
    private val known = LruCache<String, List<String>>(20)

    /** The links in [text] as they are there, each video once. */
    fun find(text: String): List<String> = known.get(text) ?: LINK.findAll(text).map { it.value.trimEnd('.', ',', ';', ':', '!', '?', '\'', ')', ']', '*') }.toList().let(::once).also { known.put(text, it) }

    /** The first link to each video. */
    fun once(links: List<String>): List<String> = links.mapNotNull { l -> video(l)?.let { it to l } }.distinctBy { it.first }.map { it.second }

    /** Which video this is, whatever else the link says, such as who shared it. Null when it is no link to one. */
    private fun video(link: String): String? {
        val (host, rest) = LINK.matchEntire(link)?.destructured ?: return null
        val path = rest.substringBefore('#').substringBefore('?')
        fun Regex.id() = matchEntire(path)?.groupValues?.get(1)
        fun query(name: String) = rest.substringBefore('#').substringAfter('?', "").split('&').firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.ifEmpty { null }
        return when (host.lowercase().removePrefix("www.")) {
            "youtu.be" -> ONE.id()?.let { "youtube $it" }
            "youtube.com", "m.youtube.com", "music.youtube.com" -> when (path.trimEnd('/')) {
                "/watch" -> query("v")?.let { "youtube $it" }
                "/playlist" -> query("list")?.let { "youtube list $it" }
                else -> YOUTUBE.id()?.let { "youtube $it" }
            }
            "vm.tiktok.com", "vt.tiktok.com" -> ONE.id()?.let { "tiktok short $it" }
            "tiktok.com" -> TIKTOK.id()?.let { "tiktok $it" } ?: TIKTOK_SHORT.id()?.let { "tiktok short $it" }
            "instagram.com" -> if (path.startsWith("/share/")) INSTAGRAM_SHARE.id()?.takeIf { it !in listOf("reel", "reels", "p", "tv") }?.let { "instagram share ${it.substringAfter('/')}" } else INSTAGRAM.id()?.let { "instagram $it" }
            else -> null
        }
    }
}

/** The app that downloads what a link shows. It is another app because this one can't use the internet. */
internal object Downloader {
    private const val APP = "com.arafeh.downloader"
    private const val MOST = 50 // it takes no more
    /** As it was when the keyboard was opened. */
    var here = false; private set

    fun look(context: Context) { here = try { context.packageManager.getPackageInfo(APP, 0); true } catch (_: PackageManager.NameNotFoundException) { false } }

    /** The videos this clip links to, while there is an app to give them to. */
    fun links(c: Clip): List<String> = if (here && c.text != null) VideoLinks.find(c.text) else emptyList()

    fun intent(links: List<String>): Intent = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(APP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Intent.EXTRA_TEXT, links.take(MOST).joinToString("\n"))
    fun open(context: Context, links: List<String>) {
        try { context.startActivity(intent(links)) } catch (e: Exception) { Log.w("Downloader", "it couldn't be opened", e); look(context) } // it was removed meanwhile
    }
}
