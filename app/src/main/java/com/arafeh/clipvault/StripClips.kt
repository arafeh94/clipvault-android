// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.ClipDescription
import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.isValidNumber
import helium314.keyboard.latin.utils.InputTypeUtils

/** The newest clips above the keys, while there are no words to suggest. */
internal object StripClips {
    private const val MOST = 8
    private const val JUST_COPIED = 3 * 60_000L

    /** What to show, the newest first. [takes] are the kinds of pictures the field says it accepts; many fields that do say nothing. */
    fun pick(vault: Vault?, on: Boolean, inputType: Int, takes: Array<String>, now: Long = System.currentTimeMillis()): List<Clip> {
        if (vault == null || !on || InputTypeUtils.isAnyPasswordInputType(inputType)) return emptyList()
        val number = InputTypeUtils.isNumberInputType(inputType)
        val kind = inputType and InputType.TYPE_MASK_CLASS
        val pictures = (kind == InputType.TYPE_CLASS_TEXT || kind == InputType.TYPE_NULL) && !InputTypeUtils.isUriOrEmailType(inputType)
        fun fits(c: Clip) = if (c.isImage) pictures && (takes.isEmpty() || takes.any { ClipDescription.compareMimeTypes(c.mime ?: "image/*", it) })
            else !number || c.text!!.length < 100 && c.text.isValidNumber()
        val justPinned = vault.all().filter { it.pinned && now - it.copied < JUST_COPIED } // Recent leaves these out
        return (vault.recent(now) + justPinned).distinctBy { it.id }.sortedByDescending { maxOf(it.copied, it.received) }.asSequence().filter(::fits).take(MOST).toList()
    }

    /** Goes 6 dp above the place for words, so the gap over the chips takes taps too. */
    fun view(context: Context, vault: Vault, clips: List<Clip>, tap: (View, Clip) -> Unit, hold: (Clip) -> Unit): View {
        val colors = PanelColors(); val gap = context.dp(6); val match = LinearLayout.LayoutParams.MATCH_PARENT; val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        fun chip(c: Clip) = FrameLayout(context).apply {
            setPadding(0, gap, 0, 0); isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
            val face = if (c.isImage) ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                Thumbs.into(this, vault.fileOf(c), context.dp(44), resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height) - gap)
            } else label(context, c.text!!.take(200).trim().replace(Regex("\\s+"), " "), 14f, colors.text).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(context.dp(14), 0, context.dp(14), 0)
                if (clips.size > 1) maxWidth = context.dp(140)
            }
            face.background = round(colors.card, context.dp(12).toFloat(), colors.text); face.clipToOutline = true
            addView(face, FrameLayout.LayoutParams(if (c.isImage) context.dp(44) else wrap, match))
            contentDescription = c.text?.take(200) ?: "Picture"
            setOnClickListener { tap(it, c) }
            setOnLongClickListener { hold(c); true }
        }
        val all = if (clips.size == 1) FrameLayout(context).apply { addView(chip(clips[0]), FrameLayout.LayoutParams(wrap, match)) }
        else HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(context.dp(24))
            addView(LinearLayout(context).apply {
                clips.forEachIndexed { i, c -> addView(chip(c), LinearLayout.LayoutParams(wrap, match).apply { if (i > 0) leftMargin = gap }) }
            }, FrameLayout.LayoutParams(wrap, match))
        }
        all.layoutDirection = View.LAYOUT_DIRECTION_LTR // the newest is at the left in every language
        all.layoutParams = LinearLayout.LayoutParams(match, match).apply { topMargin = -gap; leftMargin = context.dp(3) }
        return all
    }
}
