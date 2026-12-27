// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/**
 * What is rewritten: the selected text, or everything in the field when it is the [whole]. The cursor was [from] to [to].
 * Only when it is [sure] did the field show all it has, and only then may something be put in its place.
 */
internal class Piece(val text: String, val start: Int, val whole: Boolean, val from: Int, val to: Int, var sure: Boolean) {
    /** The answer with the spaces around it that the text had, so words next to a selection stay apart. */
    fun around(answer: String) = text.takeWhile { it.isWhitespace() } + answer.trim() + text.takeLastWhile { it.isWhitespace() }
}

/** Reads and replaces text in the field of another app, and never leaves it half replaced. */
internal object FieldText {
    private const val MOST = 64 * 1024
    private class All(val text: String, val from: Int, val to: Int)

    /** Everything in the field, or null when it doesn't show all: some, such as those of web pages, only tell what is around the cursor. */
    private fun all(ic: InputConnection): All? {
        val said = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val text = said.text?.toString() ?: return null
        val from = minOf(said.selectionStart, said.selectionEnd); val to = maxOf(said.selectionStart, said.selectionEnd)
        if (said.startOffset != 0 || said.partialStartOffset >= 0 || from < 0 || to > text.length) return null
        val before = ic.getTextBeforeCursor(MOST, 0)?.toString(); val after = ic.getTextAfterCursor(MOST, 0)?.toString()
        return if (before == text.substring(0, from).takeLast(MOST) && after == text.substring(to).take(MOST)) All(text, from, to) else null
    }

    fun read(ic: InputConnection): Piece? {
        val all = all(ic)
        val piece = if (all != null) Piece(if (all.from == all.to) all.text else all.text.substring(all.from, all.to), if (all.from == all.to) 0 else all.from, all.from == all.to, all.from, all.to, true)
            else Piece(ic.getSelectedText(0)?.toString().orEmpty().ifEmpty { "${ic.getTextBeforeCursor(MOST, 0) ?: ""}${ic.getTextAfterCursor(MOST, 0) ?: ""}" }, 0, false, 0, 0, false)
        return piece.takeIf { it.text.isNotBlank() }
    }

    /** Where something new goes, and the space it needs before it. Null when the field doesn't show all it has. */
    fun cursor(ic: InputConnection): Pair<String, Piece>? {
        val all = all(ic) ?: return null
        return (if (all.from > 0 && !all.text[all.from - 1].isWhitespace()) " " else "") to Piece(all.text.substring(all.from, all.to), all.from, false, all.from, all.to, true)
    }

    private fun All.holds(p: Piece) = if (p.whole) text == p.text else text.startsWith(p.text, p.start)
    fun holds(ic: InputConnection, p: Piece) = p.sure && all(ic)?.holds(p) == true

    fun select(ic: InputConnection, p: Piece) { if (p.sure) ic.setSelection(p.start, p.start + p.text.length) }
    /** Puts the cursor back where it was, unless somebody moved it. False when the field can't be reached, as after another app came to the front. */
    fun unselect(ic: InputConnection, p: Piece): Boolean {
        val all = (if (p.sure) all(ic) else null) ?: return false
        if (all.from == p.start && all.to == p.start + p.text.length && all.holds(p)) ic.setSelection(p.from, p.to)
        return true
    }

    /** Puts [new] where [p] is, in one step. False when the field changed or doesn't take all of it; then it stays as it was. */
    fun replace(ic: InputConnection, p: Piece, new: String): Boolean {
        val all = if (p.sure) all(ic) else null
        if (all == null || !all.holds(p)) return false
        val end = p.start + p.text.length
        ic.finishComposingText()
        if (!ic.setSelection(p.start, end) || ic.getSelectedText(0)?.toString().orEmpty() != p.text) { ic.setSelection(all.from, all.to); return false }
        ic.commitText(new, 1)
        val now = all(ic)
        if (now != null && same(now.text, all.text.replaceRange(p.start, end, new))) return true
        // It took only a part, such as a field that is full: everything goes back.
        if (now?.text != all.text) {
            if (now == null || !ic.setSelection(0, now.text.length)) ic.performContextMenuAction(android.R.id.selectAll)
            ic.commitText(all.text, 1)
        }
        ic.setSelection(all.from, all.to)
        return false
    }
    /** Web pages write some spaces in their own way. */
    private fun same(a: String, b: String) = a.replace('\u00A0', ' ') == b.replace('\u00A0', ' ')
}
