// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
    private val cache = LruCache<String, Bitmap>(24)
    private val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
    fun load(file: File, max: Int = 480): Bitmap? = cache.get(file.name) ?: run {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        o.inSampleSize = 1
        while (minOf(o.outWidth, o.outHeight) / (o.inSampleSize * 2) >= max / 2 || maxOf(o.outWidth, o.outHeight) / o.inSampleSize > 4096) o.inSampleSize *= 2
        o.inJustDecodeBounds = false
        BitmapFactory.decodeFile(file.path, o)?.also { cache.put(file.name, it) }
    }
    fun into(view: ImageView, file: File) {
        view.tag = file.name; view.setImageBitmap(cache.get(file.name))
        if (view.drawable != null && cache.get(file.name) != null) return
        pool.execute { val b = load(file); view.post { if (view.tag == file.name) view.setImageBitmap(b) } }
    }
}

/** What a list of clips can show. */
sealed interface Row {
    data class OfClip(val clip: Clip) : Row
    data class OfFolder(val folder: Folder, val count: Int) : Row
    /** A choice with an icon, such as a tag to pick. */
    data class Choice(val key: String?, val name: String, val icon: Int, val chosen: Boolean) : Row
}

class RowAdapter(private val vault: Vault, private val colors: PanelColors, private val cardWidth: Int, private val cardHeight: Int,
                 private val onTap: (Row) -> Unit, private val onHold: (Row) -> Unit, private val onPin: (Clip) -> Unit) : ListAdapter<Row, RowAdapter.Holder>(Diff) {
    class Holder(val card: FrameLayout) : RecyclerView.ViewHolder(card)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val c = parent.context
        return Holder(FrameLayout(c).apply {
            layoutParams = RecyclerView.LayoutParams(cardWidth, cardHeight).apply { setMargins(c.dp(2), c.dp(3), c.dp(2), c.dp(3)) }
            background = round(colors.card, c.dp(10).toFloat(), colors.text); clipToOutline = true
            isHapticFeedbackEnabled = false; isSoundEffectsEnabled = false
        })
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = getItem(position); val card = holder.card; val c = card.context
        card.removeAllViews()
        card.setOnClickListener { onTap(row) }
        card.setOnLongClickListener { onHold(row); true }
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT; val match = ViewGroup.LayoutParams.MATCH_PARENT
        when (row) {
            is Row.OfClip -> {
                val clip = row.clip
                if (clip.isImage) {
                    card.contentDescription = "Picture"
                    card.addView(ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = round(colors.background, c.dp(6).toFloat(), 0); clipToOutline = true; Thumbs.into(this, vault.fileOf(clip)) },
                        FrameLayout.LayoutParams(match, match).apply { setMargins(c.dp(7), c.dp(6), c.dp(38), c.dp(6)) })
                } else {
                    val text = clip.text!!.take(300).trim().replace(Regex("\\s*\\n\\s*"), "\n")
                    card.contentDescription = text
                    card.addView(label(c, text, 13f, colors.text).apply { maxLines = 2; setLineSpacing(0f, 1.1f) },
                        FrameLayout.LayoutParams(match, wrap, Gravity.CENTER_VERTICAL).apply { setMargins(c.dp(12), 0, c.dp(36), 0) })
                }
                card.addView(icon(c, if (clip.pinned) R.drawable.cv_pinned else R.drawable.cv_pin, if (clip.pinned) colors.accent else colors.muted, if (clip.pinned) "Unpin" else "Pin").apply {
                    val p = c.dp(11); setPadding(p, c.dp(9), c.dp(10), c.dp(24).coerceAtMost(cardHeight / 2)); scaleType = ImageView.ScaleType.FIT_CENTER
                    setOnClickListener { onPin(clip) }
                }, FrameLayout.LayoutParams(c.dp(38), match, Gravity.END))
            }
            is Row.OfFolder -> line(card, R.drawable.cv_folder, colors.accent, row.folder.name, if (row.count == 1) "1 pin" else "${row.count} pins", R.drawable.cv_next)
            is Row.Choice -> line(card, row.icon, if (row.chosen) colors.accent else colors.muted, row.name, null, if (row.chosen) R.drawable.cv_check else 0)
        }
    }

    private fun line(card: FrameLayout, icon: Int, tint: Int, name: String, sub: String?, end: Int) {
        val c = card.context; card.contentDescription = if (sub == null) name else "$name, $sub"
        card.addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(c.dp(12), 0, c.dp(10), 0)
            addView(icon(c, icon, tint), LinearLayout.LayoutParams(c.dp(20), c.dp(20)))
            addView(LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL; setPadding(c.dp(9), 0, c.dp(4), 0)
                addView(label(c, name, 14f, colors.text, true))
                if (sub != null) addView(label(c, sub, 12f, colors.muted).apply { setPadding(0, c.dp(3), 0, 0) })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (end != 0) addView(icon(c, end, colors.muted), LinearLayout.LayoutParams(c.dp(15), c.dp(15)))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private object Diff : DiffUtil.ItemCallback<Row>() {
        override fun areItemsTheSame(a: Row, b: Row) = when (a) {
            is Row.OfClip -> b is Row.OfClip && a.clip.id == b.clip.id
            is Row.OfFolder -> b is Row.OfFolder && a.folder.id == b.folder.id
            is Row.Choice -> b is Row.Choice && a.key == b.key && a.name == b.name
        }
        override fun areContentsTheSame(a: Row, b: Row) = a == b
    }
}
