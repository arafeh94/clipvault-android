// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.Constants

/** Searching clips while the keys stay in place: what is typed goes here instead of into the app. */
class ClipSearch(context: Context, attrs: AttributeSet?) : LinearLayout(context, attrs) {
    private var words = StringBuilder()
    private var vault: Vault? = null
    private var listener: KeyboardActionListener? = null
    private lateinit var adapter: RowAdapter
    private lateinit var field: TextView
    private lateinit var found: TextView
    private lateinit var results: RecyclerView
    private lateinit var nothing: TextView
    private val changed: () -> Unit = { update() }

    init { orientation = VERTICAL }
    val isOpen get() = isVisible
    var onClose: Runnable? = null

    fun open(to: KeyboardActionListener): Boolean {
        val v = Vault.open(context) ?: return false
        close()
        listener = to; vault = v; v.listen(changed); words = StringBuilder(); isVisible = true
        val colors = PanelColors()
        removeAllViews(); setBackgroundColor(colors.background); setPadding(context.dp(5), context.dp(5), context.dp(5), context.dp(4))
        adapter = RowAdapter(v, colors, context.dp(197), context.dp(56), false, { if (it is Row.OfClip) use(it.clip) }, {}, { v.pin(it.id, !it.pinned) })
        results = RecyclerView(context).apply { layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false); itemAnimator = null; adapter = this@ClipSearch.adapter }
        nothing = label(context, "", 14f, colors.muted).apply { gravity = Gravity.CENTER }
        addView(FrameLayout(context).apply { addView(results); addView(nothing, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) }, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(62)))
        field = label(context, "", 16f, colors.text)
        found = label(context, "", 13f, colors.muted)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; background = round(colors.card, context.dp(21).toFloat(), 0); setPadding(context.dp(14), 0, 0, 0)
            addView(icon(context, R.drawable.cv_find, colors.muted), LayoutParams(context.dp(18), context.dp(18)))
            addView(field, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = context.dp(10) })
            addView(View(context).apply { setBackgroundColor(colors.accent) }, LayoutParams(context.dp(2), context.dp(20)).apply { marginStart = context.dp(1) }) // the cursor
            addView(found, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)); found.gravity = Gravity.END
            addView(icon(context, R.drawable.cv_close, colors.text, "Close").apply { val p = context.dp(13); setPadding(p, p, p, p); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; setOnClickListener { close() } },
                LayoutParams(context.dp(46), LayoutParams.MATCH_PARENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(42)).apply { setMargins(context.dp(2), context.dp(3), context.dp(2), 0) })
        update()
        return true
    }

    fun close() {
        if (!isVisible) return
        isVisible = false; vault?.unlisten(changed); vault = null
        onClose?.run()
    }

    /** True when the key was meant for the search. Keys that only change the keyboard, such as shift, are not. */
    fun handle(e: Event): Boolean {
        if (!isVisible) return false
        when {
            e.codePoint == Constants.CODE_ENTER -> { firstFound()?.let { use(it) }; return true }
            e.keyCode == KeyCode.DELETE -> if (words.isEmpty()) { close(); return true } else words.setLength(words.offsetByCodePoints(words.length, -1))
            e.codePoint >= Constants.CODE_SPACE -> words.appendCodePoint(e.codePoint)
            e.keyCode == KeyCode.MULTIPLE_CODE_POINTS -> words.append(e.textToCommit ?: "")
            e.keyCode in STAY || e.keyCode >= 0 -> return false
            else -> { close(); return false } // another tool of the keyboard was opened
        }
        update()
        return true
    }

    private fun firstFound() = vault?.search(words.toString())?.firstOrNull()

    private fun use(c: Clip) {
        val v = vault ?: return; val to = listener ?: return
        close() // first, or the text would land in the search
        ClipPanel.paste(context, v, c, to)
    }

    private fun update() {
        val v = vault ?: return
        val typed = words.toString()
        val hits = if (typed.isBlank()) v.all().take(20) else v.search(typed)
        field.text = typed.replace(' ', '\u00A0')
        field.ellipsize = android.text.TextUtils.TruncateAt.START; field.maxWidth = (resources.displayMetrics.widthPixels * .5f).toInt()
        found.gravity = if (typed.isBlank()) Gravity.START else Gravity.END
        found.text = if (typed.isBlank()) "Search your clips" else if (hits.isEmpty()) "" else "${hits.size} found"
        nothing.text = if (hits.isEmpty()) (if (typed.isBlank()) "Nothing copied yet" else "Nothing found") else ""
        adapter.submitList(hits.map { Row.OfClip(it) }) { results.scrollToPosition(0) }
    }

    companion object {
        private val STAY = setOf(KeyCode.SHIFT, KeyCode.CAPS_LOCK, KeyCode.SYMBOL_ALPHA, KeyCode.SYMBOL, KeyCode.ALPHA, KeyCode.LANGUAGE_SWITCH, KeyCode.NOT_SPECIFIED, KeyCode.UNSPECIFIED)
    }
}
