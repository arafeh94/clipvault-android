// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.ClipDescription

/** What this phone finds out about a text by itself, without the AI. */
internal object Words {
    private val word = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['\u2019][\\p{L}\\p{M}\\p{N}]+)*")
    private const val MOST = 1_000_000 // comparisons, so it is over before anybody sees it

    /** Where the words of [new] are that weren't in [old] at that place. Only added marks, such as a full stop, don't count. */
    fun changed(old: String, new: String): List<IntRange> {
        val a = word.findAll(old).map { it.value }.toList(); val found = word.findAll(new).toList(); val b = found.map { it.value }
        var from = 0; while (from < a.size && from < b.size && a[from] == b[from]) from++
        var end = 0; while (end < a.size - from && end < b.size - from && a[a.size - 1 - end] == b[b.size - 1 - end]) end++
        val x = a.subList(from, a.size - end); val y = b.subList(from, b.size - end)
        if (x.size.toLong() * y.size > MOST) { val had = x.toHashSet(); return y.indices.filter { y[it] !in had }.map { found[from + it].range } } // a long text: good enough
        // The longest row of words that both have; the others are new.
        val same = Array(x.size + 1) { IntArray(y.size + 1) }
        for (i in x.indices.reversed()) for (j in y.indices.reversed()) same[i][j] = if (x[i] == y[j]) same[i + 1][j + 1] + 1 else maxOf(same[i + 1][j], same[i][j + 1])
        val out = ArrayList<IntRange>(); var i = 0; var j = 0
        while (j < y.size) when {
            i < x.size && x[i] == y[j] -> { i++; j++ }
            i < x.size && same[i + 1][j] >= same[i][j + 1] -> i++
            else -> out.add(found[from + j++].range)
        }
        return out
    }

    /** The language to start with: the one the text isn't in. */
    fun other(text: String): Language {
        val arabic = text.count { Character.isLetter(it) && Character.UnicodeBlock.of(it) in ARABIC }
        return if (arabic * 2 > text.count { Character.isLetter(it) }) Language.English else Language.Arabic
    }
    private val ARABIC = setOf(Character.UnicodeBlock.ARABIC, Character.UnicodeBlock.ARABIC_SUPPLEMENT, Character.UnicodeBlock.ARABIC_EXTENDED_A, Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_A, Character.UnicodeBlock.ARABIC_PRESENTATION_FORMS_B)

    /**
     * The message to answer: what was copied last on this phone, not long ago, when it is words. [on] is what Android says is on the
     * clipboard: something private isn't kept here, and what was copied before it is not the last thing any more.
     */
    fun message(vault: Vault?, on: ClipDescription?, now: Long = System.currentTimeMillis()): String? {
        if (on != null && helium314.keyboard.latin.ClipboardHistoryManager.isPrivate(on, null)) return null
        val last = vault?.all()?.firstOrNull { it.received == 0L } ?: return null
        return last.text?.takeIf { now - last.copied in 0..StripClips.JUST_COPIED && isMessage(it) }?.trim()
    }

    /** Two words or more, and neither a link, a number nor a code. */
    fun isMessage(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+")).filter { w -> w.any { Character.isLetter(it) } && !LINK.containsMatchIn(w) }
        return words.size >= 2 && !(DIGITS.containsMatchIn(text) && SECRET.containsMatchIn(text)) && PROGRAM.findAll(text).count() < 2
    }
    private val LINK = Regex("://|^www\\.|^\\S+@\\S+\\.\\S+$", RegexOption.IGNORE_CASE)
    /** "Your code is 482 913". */
    private val DIGITS = Regex("(?<!\\d)\\d(?:[ -]?\\d){3,7}(?!\\d)")
    private val SECRET = Regex("\\b(code|otp|pin|passcode|password|verification|verify)\\b|\u0631\u0645\u0632|\u0643\u0648\u062F|\u0643\u0644\u0645\u0629 \u0627\u0644\u0645\u0631\u0648\u0631|\u0627\u0644\u062A\u062D\u0642\u0642", RegexOption.IGNORE_CASE)
    private val PROGRAM = Regex("[{}<>=;]|\\w\\(\\)")
}
