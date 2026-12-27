// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import java.io.File

/** The keyboard's own colours, so the clips follow whatever theme the person picks. */
class PanelColors {
    private val k = Settings.getValues().mColors
    val text = opaque(k.get(ColorType.KEY_TEXT))
    val background = opaque(k.get(ColorType.MAIN_BACKGROUND))
    val card = opaque(k.get(if (ColorUtils.calculateLuminance(background) < .4) ColorType.FUNCTIONAL_KEY_BACKGROUND else ColorType.KEY_BACKGROUND)).let { if (it == background) opaque(k.get(ColorType.POPUP_KEYS_BACKGROUND)) else it }
    val accent = opaque(k.get(ColorType.ACTION_KEY_BACKGROUND)).let { if (ColorUtils.calculateContrast(it, card) >= 3) it else text }
    val onAccent = if (ColorUtils.calculateContrast(Color.WHITE, accent) >= 4.5) Color.WHITE else ColorUtils.blendARGB(accent, Color.BLACK, .8f)
    val muted = ColorUtils.blendARGB(text, card, .32f)
    val soft = ColorUtils.blendARGB(accent, background, .68f)
    val onSoft = if (ColorUtils.calculateContrast(Color.WHITE, soft) >= 4.5) Color.WHITE else ColorUtils.blendARGB(accent, Color.BLACK, .5f)
    /** The open tab: the accent, darker on a light keyboard where it would be hard to read. */
    val chosen = if (ColorUtils.calculateContrast(accent, background) >= 4.5) accent else ColorUtils.blendARGB(accent, Color.BLACK, .5f)
    val alert = if (ColorUtils.calculateLuminance(card) < .4) 0xFFFF9C94.toInt() else 0xFFB3261E.toInt()
    private fun opaque(c: Int) = c or 0xFF000000.toInt()
}

fun Context.dp(v: Number) = (v.toFloat() * resources.displayMetrics.density + .5f).toInt()

internal fun round(color: Int, radius: Float, ripple: Int) =
    RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ripple, 40)), GradientDrawable().apply { setColor(color); cornerRadius = radius }, null)

internal fun label(c: Context, text: CharSequence, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
    this.text = text; textSize = size; setTextColor(color); ellipsize = TextUtils.TruncateAt.END; maxLines = 1; includeFontPadding = false
    KeyboardTypeface.applyToTextView(this)
    if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
}

internal fun icon(c: Context, res: Int, color: Int, says: String? = null) = ImageView(c).apply {
    setImageResource(res); imageTintList = ColorStateList.valueOf(color); scaleType = ImageView.ScaleType.CENTER_INSIDE; contentDescription = says
    if (says == null) importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** Small versions of the copied pictures. */
internal object Thumbs {
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).coerceAtMost(24_000_000).toInt()) { override fun sizeOf(key: String, value: Bitmap) = value.byteCount }
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
    fun load(file: File, max: Int = 480): Bitmap? = cache.get("${file.name} $max") ?: run {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        o.inSampleSize = 1
        while (minOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= max / 2 || maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 4096) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        BitmapFactory.decodeFile(file.path, o)?.also { cache.put("${file.name} $max", it) }
    }
    /** Shows the top of a picture in a view of [w] x [h] pixels, or its [Pictures.band]. */
    fun into(view: ImageView, file: File, w: Int, h: Int, band: Boolean = false) {
        val screen = view.resources.displayMetrics.run { minOf(widthPixels, heightPixels) }; val bar = if (band) statusBar(view.resources) else 0
        val key = "${file.name} $w $h" + if (band) " $screen $bar" else ""; val ready = cache.get(key)
        view.tag = key; view.setImageBitmap(ready)
        if (ready == null) pool.execute {
            if (view.tag == key) { // otherwise it was scrolled away meanwhile
                val b = cache.get(key) ?: (if (band) Pictures.top(file, w, h) { width, height, shown -> Pictures.band(width, height, shown, screen, bar) } else Pictures.top(file, w, h))?.also { cache.put(key, it) }
                view.post { if (view.tag == key) view.setImageBitmap(b) }
            }
        }
    }
}

@SuppressLint("DiscouragedApi", "InternalInsetResource") // a keyboard isn't told the insets at the top of the screen
private fun statusBar(res: Resources) = res.getIdentifier("status_bar_height", "dimen", "android").let { if (it == 0) 0 else res.getDimensionPixelSize(it) }

/** How high the card of a picture is that is [width] wide: wide pictures keep their shape, tall and unknown ones show their top. */
internal fun pictureHeight(c: Clip, width: Int, least: Int, most: Int) =
    if (c.width <= 0 || c.height <= 0) most else (width.toLong() * c.height / c.width).coerceIn(least.toLong(), most.toLong()).toInt()

/** Shows the list from its first card, with every column starting at the top. Only scrolling there keeps the columns where the cards before were. */
internal fun startOver(list: RecyclerView) { list.swapAdapter(list.adapter, true); list.scrollToPosition(0) }

/** What a list of clips can show. */
sealed interface Row {
    data class OfClip(val clip: Clip) : Row
    data class OfFolder(val folder: Folder, val count: Int) : Row
    /** A choice with an icon, such as a tag to pick. */
    data class Choice(val key: String?, val name: String, val icon: Int, val chosen: Boolean) : Row
}

/** Cards of one size, or each as high as it needs to be when [ownHeights]. Choices are always [cardHeight] high. [cardWidth] is in pixels. */
class RowAdapter(private val vault: Vault, private val colors: PanelColors, private val cardWidth: Int, private val cardHeight: Int, private val ownHeights: Boolean,
                 private val onTap: (Row) -> Unit, private val onHold: (Row) -> Unit, private val onPin: (Clip) -> Unit) : ListAdapter<Row, RowAdapter.Holder>(Diff) {
    sealed class Holder(val card: FrameLayout) : RecyclerView.ViewHolder(card)
    private class TextCard(card: FrameLayout, val text: TextView, val pin: ImageView) : Holder(card)
    private class PictureCard(card: FrameLayout, val picture: ImageView, val pin: ImageView) : Holder(card)
    private class LineCard(card: FrameLayout, val icon: ImageView, val name: TextView, val side: TextView, val end: ImageView) : Holder(card)

    override fun getItemViewType(position: Int) = getItem(position).let { if (it !is Row.OfClip) LINE else if (it.clip.isImage) PICTURE else TEXT }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val c = parent.context; val wrap = ViewGroup.LayoutParams.WRAP_CONTENT; val match = ViewGroup.LayoutParams.MATCH_PARENT
        val card = FrameLayout(c).apply {
            layoutParams = RecyclerView.LayoutParams(if (ownHeights) match else cardWidth, cardHeight).apply { setMargins(c.dp(2), c.dp(3), c.dp(2), c.dp(3)) }
            background = round(colors.card, c.dp(10).toFloat(), colors.text); clipToOutline = true
            isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
        }
        fun pin() = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER; card.addView(this, FrameLayout.LayoutParams(c.dp(44), c.dp(44), Gravity.TOP or Gravity.END)) }
        return when (viewType) {
            TEXT -> {
                val text = label(c, "", 13f, colors.text).apply { maxLines = if (ownHeights) 5 else 2; setLineSpacing(0f, 1.1f) }
                card.addView(text, FrameLayout.LayoutParams(match, wrap, Gravity.CENTER_VERTICAL).apply { setMargins(c.dp(12), c.dp(9), c.dp(40), c.dp(9)) })
                card.minimumHeight = c.dp(44)
                TextCard(card, text, pin().apply { setPaddingRelative(c.dp(18), c.dp(14), c.dp(10), c.dp(14)) })
            }
            PICTURE -> {
                val picture = ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_XY }
                card.addView(picture, FrameLayout.LayoutParams(match, match))
                card.foreground = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(colors.text, 40)), null, ColorDrawable(Color.WHITE)) // the picture covers the one of the card
                PictureCard(card, picture, pin().apply {
                    background = InsetDrawable(round(0x99000000.toInt(), c.dp(14).toFloat(), Color.WHITE), c.dp(8)); imageTintList = ColorStateList.valueOf(Color.WHITE)
                    c.dp(15).let { setPadding(it, it, it, it) }
                })
            }
            else -> {
                val icon = icon(c, 0, 0); val name = label(c, "", 14f, colors.text, true); val side = label(c, "", 12f, colors.muted); val end = icon(c, 0, colors.muted)
                card.addView(LinearLayout(c).apply {
                    gravity = Gravity.CENTER_VERTICAL; setPadding(c.dp(12), 0, c.dp(10), 0)
                    addView(icon, LinearLayout.LayoutParams(c.dp(20), c.dp(20)))
                    addView(name, LinearLayout.LayoutParams(0, wrap, 1f).apply { marginStart = c.dp(9); marginEnd = c.dp(6) })
                    addView(side, LinearLayout.LayoutParams(wrap, wrap).apply { marginEnd = c.dp(6) })
                    addView(end, LinearLayout.LayoutParams(c.dp(15), c.dp(15)))
                }, FrameLayout.LayoutParams(match, match))
                LineCard(card, icon, name, side, end)
            }
        }
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position); val card = holder.card; val c = card.context
        card.setOnClickListener { onTap(row) }
        card.setOnLongClickListener { onHold(row); true }
        val clip = (row as? Row.OfClip)?.clip
        val height = when {
            !ownHeights || row is Row.Choice -> cardHeight
            clip == null -> c.dp(44)
            clip.isImage -> pictureHeight(clip, cardWidth, c.dp(64), c.dp(136))
            else -> ViewGroup.LayoutParams.WRAP_CONTENT
        }
        card.layoutParams = card.layoutParams.apply { this.height = height }
        when (holder) {
            is TextCard -> {
                val text = clip!!.text!!.take(600).trim().replace(Regex("\\s*\\n\\s*"), "\n")
                card.contentDescription = text; holder.text.text = text
                pin(holder.pin, clip); holder.pin.imageTintList = ColorStateList.valueOf(if (clip.pinned) colors.accent else colors.muted)
            }
            is PictureCard -> { card.contentDescription = "Picture"; Thumbs.into(holder.picture, vault.fileOf(clip!!), cardWidth, height); pin(holder.pin, clip) }
            is LineCard -> when (row) {
                is Row.OfFolder -> line(holder, R.drawable.cv_folder, colors.accent, row.folder.name, if (row.count == 1) "1 pin" else "${row.count} pins", R.drawable.cv_next)
                is Row.Choice -> line(holder, row.icon, if (row.chosen) colors.accent else colors.muted, row.name, null, if (row.chosen) R.drawable.cv_check else 0)
                is Row.OfClip -> Unit
            }
        }
    }
    override fun onViewRecycled(holder: Holder) { if (holder is PictureCard) { holder.picture.tag = null; holder.picture.setImageBitmap(null) } }

    private fun pin(view: ImageView, clip: Clip) {
        view.setImageResource(if (clip.pinned) R.drawable.cv_pinned else R.drawable.cv_pin); view.contentDescription = if (clip.pinned) "Unpin" else "Pin"
        view.setOnClickListener { onPin(clip) }
    }

    private fun line(to: LineCard, icon: Int, tint: Int, name: String, side: String?, end: Int) {
        to.card.contentDescription = if (side == null) name else "$name, $side"
        to.icon.setImageResource(icon); to.icon.imageTintList = ColorStateList.valueOf(tint); to.name.text = name
        to.side.text = side; to.side.isVisible = side != null
        to.end.setImageResource(end); to.end.isVisible = end != 0
    }

    private companion object { const val TEXT = 0; const val PICTURE = 1; const val LINE = 2 }

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = when (a) {
            is Row.OfClip -> b is Row.OfClip && a.clip.id == b.clip.id
            is Row.OfFolder -> b is Row.OfFolder && a.folder.id == b.folder.id
            is Row.Choice -> b is Row.Choice && a.key == b.key && a.name == b.name
        }
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }
}
