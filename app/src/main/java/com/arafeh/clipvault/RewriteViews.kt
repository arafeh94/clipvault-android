// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.text.InputType
import android.text.method.Touch
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils
import kotlin.math.PI
import kotlin.math.cos

private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

private fun View.onTap(run: () -> Unit) = setOnClickListener { AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, it, HapticEvent.KEY_PRESS); run() }

/** A small text button. All of its 48 dp take taps, and half of the gap to the next one. */
private fun button(c: Context, colors: PanelColors, name: String, run: (TextView) -> Unit) = label(c, name, 15f, colors.chosen).apply {
    gravity = Gravity.CENTER; setPadding(c.dp(13), 0, c.dp(13), 0); background = round(0, c.dp(16).toFloat(), colors.text); minimumWidth = c.dp(48); minHeight = c.dp(48)
    medium(this); onTap { run(this) }
}
private fun medium(v: TextView) { if (android.os.Build.VERSION.SDK_INT >= 28) v.typeface = android.graphics.Typeface.create(v.typeface, 500, false) }
private fun copyButton(c: Context, colors: PanelColors, rewrite: Rewrite, text: () -> String) = button(c, colors, "Copy") { b ->
    rewrite.copy(text()); b.minWidth = b.width; b.text = "Copied"; b.postDelayed({ b.text = "Copy" }, 1500)
}
private fun buttons(c: Context, all: List<View>) = LinearLayout(c).apply {
    gravity = Gravity.END; layoutDirection = View.LAYOUT_DIRECTION_LTR; setPadding(0, 0, c.dp(11), 0); all.forEach { addView(it, LinearLayout.LayoutParams(WRAP, c.dp(48))) }
}
/** One rewrite: the style, its text and what can be done with it. The same card when it is edited. */
private fun card(c: Context, colors: PanelColors, title: String, body: TextView, does: List<View>) = LinearLayout(c).apply {
    orientation = LinearLayout.VERTICAL; background = round(colors.card, c.dp(26).toFloat(), 0)
    addView(label(c, title, 14f, colors.chosen).apply { medium(this) }, LinearLayout.LayoutParams(WRAP, WRAP).apply { setMargins(c.dp(20), c.dp(15), c.dp(20), c.dp(4)) })
    addView(body, LinearLayout.LayoutParams(MATCH, WRAP).apply { setMargins(c.dp(20), 0, c.dp(20), 0) })
    addView(buttons(c, does), LinearLayout.LayoutParams(MATCH, WRAP))
}
private fun reading(v: TextView, colors: PanelColors, size: Float = 15f, line: Float = 20f) {
    v.textSize = size; v.setTextColor(colors.text); v.includeFontPadding = false; v.setPadding(0, 0, 0, 0); KeyboardTypeface.applyToTextView(v)
    TextViewCompat.setLineHeight(v, android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, line, v.resources.displayMetrics).toInt())
}

/** Rewriting in the place of the keys, with the same height: the menu, the wait, the rewrites. See KeyboardSwitcher and [ClipPanel]. */
class RewritePanel(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private lateinit var colors: PanelColors
    private var rewrite: Rewrite? = null
    private var choices: View? = null

    fun start(with: Rewrite) {
        rewrite = with; colors = PanelColors(); isVisible = true
        layoutParams = layoutParams.apply { height = ResourceUtils.getSecondaryKeyboardHeight(resources, Settings.getValues()) }
        with.onChange = ::draw; draw()
    }
    fun stop() {
        val r = rewrite ?: return; rewrite = null
        r.onChange = null; isVisible = false; removeAllViews(); choices = null
        if (r.editing == null) r.close()
    }

    private fun draw() {
        val r = rewrite ?: return
        val old = getChildAt(0)
        removeAllViews(); choices = null; header(r)
        addView(when (val s = r.step) {
            Rewrite.Step.Menu -> menu(r)
            Rewrite.Step.First -> notice(null, "Your text goes to the AI you chose,\nthrough your PC, only when you tap.", listOf(button(context, colors, "Not now") { r.leave() }, button(context, colors, "Continue") { r.accept() }))
            Rewrite.Step.Waiting -> Glow(context, colors, true).apply {
                addView(label(context, r.task?.wait.orEmpty(), 16f, colors.text).apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }, LayoutParams(WRAP, WRAP, Gravity.CENTER).apply { topMargin = context.dp(38) })
            }
            is Rewrite.Step.Problem -> notice(if (s == Rewrite.problem("off")) R.drawable.cv_no_pc else null, s.text, listOf(button(context, colors, s.way.label) { r.solve(s.way) }))
            Rewrite.Step.Results -> when (r.task) { Task.Styles -> results(r); Task.Reply -> replies(r); else -> result(r) }
        }, LayoutParams(MATCH, MATCH).apply { if (!styles(r)) setMargins(context.dp(10), 0, context.dp(10), context.dp(4)) })
        if (old is ScrollView && styles(r) && old.tag == r.only) old.scrollY.let { y -> getChildAt(0).apply { post { scrollTo(0, y) } } } // only a button changed
    }

    private fun styles(r: Rewrite) = r.step == Rewrite.Step.Results && r.task == Task.Styles

    // ---------------- the header, where the suggestions are otherwise ----------------

    private fun header(r: Rewrite) {
        val bar = KeyboardSwitcher.getInstance().clipHeader ?: return
        bar.removeAllViews(); bar.setBackgroundColor(colors.background); bar.setPadding(context.dp(7), 0, context.dp(4), 0)
        bar.addView(icon(context, R.drawable.cv_back, colors.text, "Back").apply {
            val i = context.dp(9); setPadding(i, i, i, i); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; background = round(0, context.dp(10).toFloat(), colors.text); onTap { r.back() }
        }, LinearLayout.LayoutParams(context.dp(40), MATCH))
        bar.addView(View(context).apply { setBackgroundColor(line()) }, LinearLayout.LayoutParams(context.dp(1), context.dp(16)).apply { marginStart = context.dp(8) })
        bar.addView(icon(context, R.drawable.cv_stars_filled, colors.accent), LinearLayout.LayoutParams(context.dp(24), context.dp(24)).apply { marginStart = context.dp(15) })
        bar.addView(label(context, r.task?.title.takeIf { r.step != Rewrite.Step.Menu } ?: "Rewrite", 16f, colors.text, true), LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = context.dp(5) })
        val shows = r.step == Rewrite.Step.Waiting || r.step == Rewrite.Step.Results
        if (r.task == Task.Translate && r.step != Rewrite.Step.Menu) Language.entries.forEach { l ->
            val on = l == r.language
            bar.addView(FrameLayout(context).apply {
                addView(label(context, l.name, 15f, if (on) colors.chosen else colors.muted).apply { gravity = Gravity.CENTER; background = round(if (on) colors.card else 0, context.dp(16).toFloat(), colors.text); setPadding(context.dp(10), 0, context.dp(10), 0) }, LayoutParams(WRAP, context.dp(32), Gravity.CENTER))
                isSelected = on; contentDescription = l.name; onTap { r.choose(l) }
            }, LinearLayout.LayoutParams(WRAP, MATCH).apply { if (l == Language.entries.last()) marginEnd = context.dp(6) })
        }
        if (r.task == Task.Styles && shows) bar.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; background = round(0, context.dp(16).toFloat(), colors.text); setPadding(context.dp(10), 0, context.dp(13), 0)
            addView(label(context, r.only?.name ?: "Show all", 15f, colors.muted)); addView(icon(context, R.drawable.cv_open, colors.muted), LinearLayout.LayoutParams(context.dp(16), context.dp(16)).apply { marginStart = context.dp(4) })
            contentDescription = "Style: ${r.only?.name ?: "all"}"; onTap { choose(r) }
        }, LinearLayout.LayoutParams(WRAP, MATCH))
    }
    private fun line() = ColorUtils.blendARGB(colors.background, colors.text, .2f)

    /** The styles to pick from, over the right half of the panel, so it never gets higher than the keys. */
    private fun choose(r: Rewrite) {
        choices?.let { removeView(it); choices = null; return }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; background = round(ColorUtils.blendARGB(colors.card, colors.text, .09f), context.dp(16).toFloat(), 0); clipToOutline = true }
        val high = minOf(context.dp(48), (height - context.dp(8)) / (Style.entries.size + 1))
        (listOf<Style?>(null) + Style.entries).forEach { s ->
            list.addView(label(context, s?.name ?: "Show all", 15f, if (s == r.only) colors.chosen else colors.text, s == r.only).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(context.dp(18), 0, context.dp(18), 0); background = round(0, 0f, colors.text); isSelected = s == r.only; onTap { r.choose(s) }
            }, LinearLayout.LayoutParams(MATCH, high))
        }
        choices = FrameLayout(context).apply { onTap { choose(r) }; addView(list, LayoutParams(context.dp(150), WRAP, Gravity.TOP or Gravity.END).apply { marginEnd = context.dp(10) }) }
        addView(choices, LayoutParams(MATCH, MATCH))
    }

    // ---------------- what is below it ----------------

    private fun menu(r: Rewrite) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        /** What there is nothing for is grey. */
        fun View.only(on: Boolean) { if (!on) { isEnabled = false; alpha = .38f } }
        fun pill(task: Task, icon: Int, on: Boolean) = LinearLayout(context).apply {
            gravity = Gravity.CENTER; background = round(colors.card, context.dp(25).toFloat(), colors.text); contentDescription = task.title; onTap { r.start(task) }; only(on)
            addView(icon(context, icon, colors.text), LinearLayout.LayoutParams(context.dp(21), context.dp(21)).apply { marginEnd = context.dp(11) }); addView(label(context, task.title, 15f, colors.text))
        }
        fun half(task: Task, icon: Int) = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; background = round(0, context.dp(26).toFloat(), colors.text); contentDescription = task.title; onTap { r.start(task) }; only(r.hasText)
            addView(icon(context, icon, colors.text), LinearLayout.LayoutParams(context.dp(23), context.dp(23)).apply { bottomMargin = context.dp(9) }); addView(label(context, task.title, 15f, colors.text), LinearLayout.LayoutParams(WRAP, WRAP))
        }
        val gap = context.dp(8)
        addView(pill(Task.Translate, R.drawable.cv_translate, r.hasText), LinearLayout.LayoutParams(MATCH, 0, 50f))
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; background = round(colors.card, context.dp(26).toFloat(), 0)
            addView(half(Task.Spelling, R.drawable.cv_spelling), LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(View(context).apply { setBackgroundColor(ColorUtils.blendARGB(colors.card, colors.text, .13f)) }, LinearLayout.LayoutParams(context.dp(1), context.dp(54)))
            addView(half(Task.Styles, R.drawable.cv_style), LinearLayout.LayoutParams(0, MATCH, 1f))
        }, LinearLayout.LayoutParams(MATCH, 0, 94f).apply { topMargin = gap; bottomMargin = gap })
        addView(pill(Task.Reply, R.drawable.cv_reply, r.message != null), LinearLayout.LayoutParams(MATCH, 0, 50f))
    }

    private fun results(r: Rewrite) = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false; tag = r.only
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(context.dp(10), 0, context.dp(10), context.dp(4))
            r.answers.filterKeys { r.only == null || it == r.only?.name }.forEach { (style, text) ->
                val body = TextView(context).apply { reading(this, colors); this.text = text }
                addView(card(context, colors, style, body, listOfNotNull(button(context, colors, "Edit") { r.edit(style) }, copyButton(context, colors, r) { text },
                    if (r.canReplace) button(context, colors, "Replace") { r.replace(text) } else null)), LinearLayout.LayoutParams(MATCH, WRAP).apply { if (childCount > 0) topMargin = context.dp(10) })
            }
        }, LayoutParams(MATCH, WRAP))
    }

    /** One text in the place of the card that was there while the AI wrote: corrected, with what is new underlined, or translated. */
    private fun result(r: Rewrite) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; background = round(colors.card, context.dp(26).toFloat(), 0)
        val translated = r.task == Task.Translate; val title = if (translated) r.language.name else Task.Spelling.title
        val text = r.answers[title].orEmpty(); val arabic = translated && r.language == Language.Arabic
        val body = TextView(context).apply {
            if (arabic) reading(this, colors, 18f, 30f) else reading(this, colors, 17f, 25f)
            this.text = if (translated) text else android.text.SpannableString(text).apply { Words.changed(r.original, text).forEach { setSpan(android.text.style.UnderlineSpan(), it.first, it.last + 1, 0) } }
            setPadding(context.dp(20), context.dp(17), context.dp(20), context.dp(4)); gravity = Gravity.START; textDirection = if (arabic) TEXT_DIRECTION_RTL else TEXT_DIRECTION_FIRST_STRONG
        }
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; addView(body, LayoutParams(MATCH, WRAP)) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        addView(buttons(context, listOfNotNull(button(context, colors, "Edit") { r.edit(title) }, copyButton(context, colors, r) { text }, if (r.canReplace) button(context, colors, "Replace") { r.replace(text) } else null)))
    }

    /** The message, and answers to it. A tap puts one into the field, and the person sends it. */
    private fun replies(r: Rewrite) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(context.dp(8), 0, context.dp(8), context.dp(8))
            addView(icon(context, R.drawable.cv_clip, colors.muted), LinearLayout.LayoutParams(context.dp(16), context.dp(16)).apply { marginEnd = context.dp(7) })
            addView(label(context, r.message.orEmpty().replace(Regex("\\s+"), " "), 14f, colors.muted))
        }, LinearLayout.LayoutParams(MATCH, context.dp(30)))
        r.answers.values.forEachIndexed { i, text ->
            addView(TextView(context).apply {
                reading(this, colors, 16f); this.text = text; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(20), 0, context.dp(20), 0); background = round(colors.card, context.dp(26).toFloat(), colors.text); onTap { r.reply(text) }
            }, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { if (i > 0) topMargin = context.dp(9) })
        }
    }

    /** One card with a few words, and what can be done as text buttons. */
    private fun notice(image: Int?, text: String, does: List<View>) = Glow(context, colors, false).apply {
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            addView(if (image == null) Stars(context, colors) else icon(context, image, colors.accent).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(context.dp(42), context.dp(34)).apply { bottomMargin = context.dp(14) })
            addView(TextView(context).apply { reading(this, colors, 16f, 23f); this.text = text; gravity = Gravity.CENTER; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }, LinearLayout.LayoutParams(WRAP, WRAP).apply { marginStart = context.dp(24); marginEnd = context.dp(24) })
        }, LayoutParams(MATCH, MATCH).apply { bottomMargin = context.dp(48) })
        addView(buttons(context, does), LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
    }
}

/** The card while the AI writes: a light goes across it, and three stars light up one after the other. */
@SuppressLint("ViewConstructor")
internal class Glow(context: Context, private val colors: PanelColors, private val moving: Boolean) : FrameLayout(context) {
    private val dark = isDark(colors)
    private fun tone(strong: Float, light: Float) = tone(colors, strong, light)
    private val card = colors.card
    private val ground = Paint(Paint.ANTI_ALIAS_FLAG); private val light = Paint(Paint.ANTI_ALIAS_FLAG); private val stars = Drawn(colors)
    private val since = SystemClock.uptimeMillis()
    private val animates = moving && (android.os.Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())

    init {
        setWillNotDraw(false); clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() { override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, context.dp(26).toFloat()) }
        val shine = tone(.51f, .657f)
        light.shader = RadialGradient(0f, 0f, context.dp(140).toFloat(), ColorUtils.setAlphaComponent(shine, if (dark) 107 else 77), ColorUtils.setAlphaComponent(shine, 0), Shader.TileMode.CLAMP)
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        ground.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), if (dark) intArrayOf(tone(.25f, .282f), tone(.09f, .194f), card) else intArrayOf(tone(.45f, .88f), tone(.35f, .95f), card), floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP)
    }
    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), ground)
        if (!moving) return
        val at = SystemClock.uptimeMillis() - since; val far = context.dp(140).toFloat()
        val x = if (animates) -far + (width + 2 * far) * (at % CROSS) / CROSS else width / 2f
        canvas.save(); canvas.translate(x, height / 2f); canvas.drawCircle(0f, 0f, far, light); canvas.restore()
        stars.draw(canvas, width / 2f, height / 2f - context.dp(20), resources.displayMetrics.density) { if (animates) shines(at, it) else 1f }
        if (animates) postInvalidateOnAnimation()
    }
    /** The three stars around a point, each as bright as it is told. */
    class Drawn(colors: PanelColors) {
        private val star = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tints = intArrayOf(colors.accent, if (isDark(colors)) tone(colors, .47f, .87f) else tone(colors, .3f, .72f), colors.accent)
        fun draw(canvas: Canvas, x: Float, y: Float, density: Float, bright: (Int) -> Float) {
            canvas.save(); canvas.translate(x, y); canvas.scale(density, density)
            PLACES.forEachIndexed { i, (px, py, r) ->
                star.color = tints[i]; star.alpha = (255 * bright(i)).toInt()
                canvas.save(); canvas.translate(px, py); canvas.scale(r, r); canvas.drawPath(STAR, star); canvas.restore()
            }
            canvas.restore()
        }
    }
    internal companion object {
        private fun isDark(colors: PanelColors) = ColorUtils.calculateLuminance(colors.card) < .4
        /** The accent's own colour, so it fits every theme, and grey stays grey. */
        private fun tone(colors: PanelColors, strong: Float, light: Float): Int {
            val hsl = FloatArray(3).also { ColorUtils.colorToHSL(colors.accent, it) }
            return ColorUtils.HSLToColor(floatArrayOf(hsl[0], if (hsl[1] < .08f) 0f else strong, light))
        }
        const val CROSS = 3200L; private const val PULSE = 750L; private const val APART = 400L; private const val EVERY = 1600L
        private val PLACES = listOf(Triple(3f, 0f, 14.5f), Triple(-12f, 7f, 8.5f), Triple(-8f, -13f, 5f))
        private val STAR = Path().apply {
            moveTo(0f, -1f); rCubicTo(.129f, .657f, .343f, .871f, 1f, 1f); rCubicTo(-.657f, .129f, -.871f, .343f, -1f, 1f)
            rCubicTo(-.129f, -.657f, -.343f, -.871f, -1f, -1f); rCubicTo(.657f, -.129f, .871f, -.343f, 1f, -1f); close()
        }
        /** How bright star [i] is after [at] ms: from 45 to 100 % and back, one star after the other. */
        fun shines(at: Long, i: Int): Float {
            val t = at - i * APART; val now = if (t < 0) PULSE else t % EVERY
            return if (now >= PULSE) .45f else (.725 - .275 * cos(2 * PI * now / PULSE)).toFloat()
        }
    }
}

@SuppressLint("ViewConstructor")
private class Stars(context: Context, colors: PanelColors) : View(context) {
    private val stars = Glow.Drawn(colors)
    override fun onDraw(canvas: Canvas) = stars.draw(canvas, width / 2f, height / 2f + context.dp(1), resources.displayMetrics.density) { 1f }
}

/** A rewrite that is being edited, above the bar with the suggestions. The keys type into it, see LatinIME. */
class RewriteCard(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private var field: Field? = null
    val isOpen get() = field != null

    /** [moved] hears where the cursor was and is, and which part is still being typed, like an app tells it to the keyboard. */
    fun open(rewrite: Rewrite, edited: Rewrite.Edited, moved: Moved): InputConnection {
        val colors = PanelColors()
        val f = Field(context, colors, edited, moved); field = f
        fun draw() {
            removeAllViews(); (f.parent as? android.view.ViewGroup)?.removeView(f)
            addView(card(context, colors, edited.title, f, listOfNotNull(copyButton(context, colors, rewrite) { edited.text }, if (rewrite.canReplace) button(context, colors, "Replace") { rewrite.replace(edited.text) } else null)), LayoutParams(MATCH, WRAP))
        }
        rewrite.onChange = ::draw
        setBackgroundColor(colors.background); setPadding(context.dp(10), context.dp(8), context.dp(10), 0); draw(); isVisible = true
        return f.connection
    }
    fun close() { field = null; isVisible = false; removeAllViews() }
    /** Out of the way while something else stands above the bar. */
    fun aside(on: Boolean) { if (isOpen) isVisible = !on }

    fun interface Moved { fun to(oldStart: Int, oldEnd: Int, start: Int, end: Int, typedFrom: Int, typedTo: Int) }

    /** A text field that never gets the focus, which stays in the app. So it draws its own cursor. */
    @SuppressLint("ViewConstructor")
    private class Field(context: Context, private val colors: PanelColors, edited: Rewrite.Edited, private val moved: Moved) : EditText(context) {
        val connection: InputConnection
        private val ink = Paint().apply { color = colors.accent }
        private val chosen = Paint().apply { color = ColorUtils.setAlphaComponent(colors.accent, 90) }
        private var last = intArrayOf(0, 0, -1, -1); private var telling = false; private var ready = false

        init {
            background = null; isFocusable = false; isLongClickable = false; isSaveEnabled = false; contentDescription = null
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            reading(this, colors); minLines = 2; maxLines = 2; gravity = Gravity.TOP or Gravity.START
            setText(edited.text); setSelection(text.length); last = now(); ready = true
            connection = Own(super.onCreateInputConnection(EditorInfo()) ?: BaseInputConnection(this, true))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable) { edited.text = s.toString(); tellSoon() }
            })
        }
        private fun now() = text.let { intArrayOf(selectionStart, selectionEnd, BaseInputConnection.getComposingSpanStart(it), BaseInputConnection.getComposingSpanEnd(it)) }
        /** Once for all that one key does. */
        private fun tellSoon() {
            if (telling) return
            telling = true
            post {
                telling = false; val was = last; last = now(); bringPointIntoView(selectionEnd); invalidate()
                if (!was.contentEquals(last) && isAttachedToWindow) moved.to(was[0], was[1], last[0], last[1], last[2], last[3])
            }
        }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { super.onSizeChanged(w, h, oldw, oldh); post { bringPointIntoView(selectionEnd) } } // it opens at the cursor
        override fun onSelectionChanged(start: Int, end: Int) { if (ready) tellSoon() }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val scrolled = Touch.onTouchEvent(this, text, e)
            if (e.actionMasked == MotionEvent.ACTION_UP && !scrolled) setSelection(getOffsetForPosition(e.x, e.y))
            return true
        }
        override fun onDraw(canvas: Canvas) {
            val l = layout
            if (l != null) {
                canvas.save(); canvas.translate(totalPaddingLeft.toFloat(), totalPaddingTop.toFloat())
                if (selectionStart != selectionEnd) canvas.drawPath(Path().also { l.getSelectionPath(minOf(selectionStart, selectionEnd), maxOf(selectionStart, selectionEnd), it) }, chosen)
                else {
                    val line = l.getLineForOffset(selectionEnd); val w = context.dp(2).toFloat(); val x = l.getPrimaryHorizontal(selectionEnd).coerceIn(0f, (width - w).coerceAtLeast(0f))
                    canvas.drawRect(x, l.getLineTop(line).toFloat(), x + w, l.getLineTop(line) + 19 * resources.displayMetrics.scaledDensity, ink)
                }
                canvas.restore()
            }
            super.onDraw(canvas)
        }

        /** Keys go to this field and not to whatever has the focus, and there is nothing to send. */
        private inner class Own(to: InputConnection) : InputConnectionWrapper(to, true) {
            override fun sendKeyEvent(event: KeyEvent): Boolean { if (event.action == KeyEvent.ACTION_DOWN) onKeyDown(event.keyCode, event) else onKeyUp(event.keyCode, event); return true }
            override fun performEditorAction(editorAction: Int) = commitText("\n", 1)
            override fun requestCursorUpdates(cursorUpdateMode: Int) = false
            override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: android.os.Bundle?) = false
        }
    }
}
