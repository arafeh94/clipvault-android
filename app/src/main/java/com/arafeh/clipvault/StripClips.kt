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
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.isValidNumber
import helium314.keyboard.latin.utils.InputTypeUtils

/** The newest clips above the keys, while there are no words to suggest. */
internal object StripClips {
    private const val MOST = 8
    /** How wide a picture is, in dp. */
    const val PICTURE = 96
    private const val JUST_COPIED = 3 * 60_000L
    /** Video links that were copied one after the other are downloaded together. */
    private const val TOGETHER = 5 * 60_000L

    /**
     * What to show, the newest first. [takes] are the kinds of pictures the field says it accepts; many fields that do say nothing.
     * What was there when the bar was [cleared] doesn't come back, unless it is copied again.
     */
    fun pick(vault: Vault?, on: Boolean, inputType: Int, takes: Array<String>, cleared: Long = 0, now: Long = System.currentTimeMillis()): List<Clip> =
        fitting(vault, on, inputType, takes, cleared, now).take(MOST).toList()

    private fun fitting(vault: Vault?, on: Boolean, inputType: Int, takes: Array<String>, cleared: Long, now: Long): Sequence<Clip> {
        if (vault == null || !on || InputTypeUtils.isAnyPasswordInputType(inputType)) return emptySequence()
        val number = InputTypeUtils.isNumberInputType(inputType)
        val kind = inputType and InputType.TYPE_MASK_CLASS
        val pictures = (kind == InputType.TYPE_CLASS_TEXT || kind == InputType.TYPE_NULL) && !InputTypeUtils.isUriOrEmailType(inputType)
        fun fits(c: Clip) = if (c.isImage) pictures && (takes.isEmpty() || takes.any { ClipDescription.compareMimeTypes(c.mime ?: "image/*", it) })
            else !number || c.text!!.length < 100 && c.text.isValidNumber()
        // Recent leaves pins out. One that was just copied here is wanted all the same.
        return vault.all().asSequence().filter { (!it.pinned || it.received == 0L && now - it.copied < JUST_COPIED) && it.copied > cleared && fits(it) }
    }

    /** What the download button gives away, when the newest text of what is [shown] links to a video: that, and the others that were copied just before. */
    fun videos(vault: Vault, shown: List<Clip>, cleared: Long = 0, now: Long = System.currentTimeMillis()): List<String> {
        val first = shown.firstOrNull { !it.isImage }?.let(Downloader::links).orEmpty()
        if (first.isEmpty()) return first
        return VideoLinks.once(first + fitting(vault, true, InputType.TYPE_CLASS_TEXT, emptyArray(), cleared, now).filter { now - it.copied < TOGETHER }.flatMap(Downloader::links))
    }

    /** In the middle, after a rewrite took the place of what was typed. */
    fun undo(context: Context, run: Runnable): View {
        val colors = PanelColors(); val gap = context.dp(6); val match = LinearLayout.LayoutParams.MATCH_PARENT
        val face = LinearLayout(context).apply {
            gravity = Gravity.CENTER; background = round(colors.card, context.dp(12).toFloat(), colors.text); isDuplicateParentStateEnabled = true
            addView(icon(context, R.drawable.cv_undo, colors.muted), LinearLayout.LayoutParams(context.dp(18), context.dp(18)).apply { marginEnd = context.dp(6) })
            addView(label(context, "Undo", 14f, colors.text))
        }
        val chip = FrameLayout(context).apply {
            setPadding(0, gap, 0, 0); contentDescription = "Undo"; isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
            addView(face, FrameLayout.LayoutParams(context.dp(112), match))
            setOnClickListener { AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS); run.run() }
        }
        return FrameLayout(context).apply {
            addView(chip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, match, Gravity.CENTER_HORIZONTAL))
            layoutParams = LinearLayout.LayoutParams(match, match).apply { topMargin = -gap }
        }
    }

    /** Goes 6 dp above the place for words, so the gap over the chips takes taps too. */
    fun view(context: Context, vault: Vault, clips: List<Clip>, tap: (View, Clip) -> Unit, hold: (Clip) -> Unit, clear: (View) -> Unit, videos: List<String> = emptyList(), download: (View) -> Unit = {}): View {
        val link = if (videos.isEmpty()) null else clips.firstOrNull { !it.isImage }
        val colors = PanelColors(); val gap = context.dp(6); val match = LinearLayout.LayoutParams.MATCH_PARENT; val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        fun chip(face: View, width: Int, says: String) = FrameLayout(context).apply {
            setPadding(0, gap, 0, 0); isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false; contentDescription = says
            face.background = round(colors.card, context.dp(12).toFloat(), colors.text); face.clipToOutline = true
            addView(face, FrameLayout.LayoutParams(width, match))
        }
        fun words(text: String, color: Int) = label(context, text, 14f, color).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(context.dp(14), 0, context.dp(14), 0) }
        fun chip(c: Clip) = if (c.isImage) chip(ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            Thumbs.into(this, vault.fileOf(c), context.dp(PICTURE), resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height) - gap, true)
        }, context.dp(PICTURE), "Picture")
        else chip(words(c.text!!.take(200).trim().replace(Regex("\\s+"), " ").let { if (c == link) it.replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "") else it }, colors.text).apply { maxWidth = context.dp(140) }, wrap, c.text.take(200))

        val chips = clips.map { c -> chip(c).apply { setOnClickListener { tap(it, c) }; setOnLongClickListener { hold(c); true } } }
        // A button: its colour tells it from a copied text that says the same.
        val tint = listOf(colors.accent, colors.muted, ColorBlend.quiet(colors)).firstOrNull { it != colors.text && ColorUtils.calculateContrast(it, colors.card) >= 4.5 } ?: colors.text
        val last = chip(words("Clear", tint), wrap, "Clear bar").apply { setOnClickListener(clear) }
        // Right behind the link, so both are there without scrolling.
        val row = if (link == null) chips + last else chips.toMutableList().apply {
            val face = LinearLayout(context).apply {
                gravity = Gravity.CENTER; minimumWidth = context.dp(48); setPadding(context.dp(7), 0, context.dp(7), 0)
                addView(icon(context, R.drawable.cv_down, colors.onAccent), LinearLayout.LayoutParams(context.dp(19), context.dp(19)))
                if (videos.size > 1) addView(label(context, "${videos.size}", 14f, colors.onAccent, true), LinearLayout.LayoutParams(wrap, wrap).apply { marginStart = context.dp(5) })
            }
            val button = chip(face, wrap, if (videos.size > 1) "Download ${videos.size}" else "Download").apply { setOnClickListener(download) }
            face.background = round(colors.accent, context.dp(12).toFloat(), colors.onAccent)
            addAll(clips.indexOf(link) + 1, listOf(button, last))
        }
        val alone = if (link != null) chips[clips.indexOf(link)].getChildAt(0) as TextView else if (clips.size == 1) chips[0].getChildAt(0) as? TextView else null
        val beside = row.subList(if (link == null) 1 else clips.indexOf(link) + 1, row.indexOf(last) + 1)
        val fade = context.dp(24)
        val all = object : HorizontalScrollView(context) {
            /** One text alone may be as wide as the place, next to the button. A video link leaves room for its two, also where the row fades out because it goes on. */
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                if (alone != null) {
                    beside.forEach { it.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED) }
                    val room = (MeasureSpec.getSize(widthSpec) - beside.sumOf { it.measuredWidth + gap } - if (row.last() != last) fade else 0).coerceAtLeast(context.dp(44))
                    val most = if (link != null) minOf(room, context.dp(186)) else room
                    if (alone.maxWidth != most) alone.maxWidth = most
                }
                super.onMeasure(widthSpec, heightSpec)
            }
        }
        all.isHorizontalScrollBarEnabled = false; all.isHorizontalFadingEdgeEnabled = true; all.setFadingEdgeLength(fade)
        all.isFillViewport = true // so a row that fits is in the middle, and a longer one starts at the left
        all.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            row.forEachIndexed { i, chip -> addView(chip, LinearLayout.LayoutParams(wrap, match).apply { if (i > 0) leftMargin = gap }) }
        }, FrameLayout.LayoutParams(wrap, match))
        all.layoutDirection = View.LAYOUT_DIRECTION_LTR // the newest is at the left in every language
        all.layoutParams = LinearLayout.LayoutParams(match, match).apply { topMargin = -gap; leftMargin = context.dp(3); rightMargin = leftMargin }
        return all
    }
}
