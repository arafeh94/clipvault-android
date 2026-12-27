// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.keyboard.PointerTracker
import helium314.keyboard.keyboard.clipboard.ClipboardLayoutParams
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ResourceUtils

/** Where the panel is: what its header and its middle show. */
private sealed interface Page {
    data object Recent : Page
    data object Synced : Page
    data class Pins(val tag: String?) : Page
    data class InFolder(val folder: String, val from: Page) : Page
    data class One(val clip: String, val from: Page) : Page
    data class PickTag(val clip: String, val from: Page) : Page
    data class PickFolder(val clip: String, val from: Page) : Page
    /** Opened from the keys when there is no [from]. */
    data class More(val from: Page?) : Page
    val isTab get() = this is Recent || this is Synced || this is Pins
}

/**
 * ClipVault inside the keyboard. It takes the place of the keys, with the same height, and its header takes the place of the
 * suggestions. The keyboard decides when it is shown, see KeyboardSwitcher.
 */
class ClipPanel @JvmOverloads constructor(context: Context, attrs: AttributeSet?, defStyle: Int = R.attr.clipboardHistoryViewStyle) : LinearLayout(context, attrs, defStyle) {
    lateinit var keyboardActionListener: KeyboardActionListener
    private lateinit var list: RecyclerView
    private lateinit var tiles: LinearLayout
    private lateinit var empty: LinearLayout
    private lateinit var colors: PanelColors
    private var adapter: RowAdapter? = null
    private var vault: Vault? = null
    private var page: Page = Page.Recent
    private var sureToDelete = false
    private var listHeight = 0
    private var uneven = false
    private val changed: () -> Unit = { show(page) }

    init { fitsSystemWindows = true }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = ResourceUtils.getKeyboardWidth(context, Settings.getValues()) + paddingLeft + paddingRight
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec) // narrower than the screen in one-hand mode
        val height = ResourceUtils.getSecondaryKeyboardHeight(resources, Settings.getValues()) + paddingTop + paddingBottom
        setMeasuredDimension(width, height)
    }

    fun setHardwareAcceleratedDrawingEnabled(enabled: Boolean) { if (enabled) setLayerType(LAYER_TYPE_HARDWARE, null) }

    @SuppressLint("NotifyDataSetChanged")
    fun start(editorInfo: EditorInfo, listener: KeyboardActionListener) {
        vault?.unlisten(changed)
        val rewrite = KeyboardSwitcher.getInstance().rewrite
        val rewriting = rewrite.isOpen && rewrite.editing == null
        getChildAt(0).isVisible = !rewriting; findViewById<View>(R.id.bottom_row_keyboard).isVisible = !rewriting
        if (rewriting) return findViewById<RewritePanel>(R.id.rewrite_panel).start(rewrite)
        colors = PanelColors()
        list = findViewById(R.id.clip_list); tiles = findViewById(R.id.clip_tiles); empty = findViewById(R.id.clip_empty)
        val sizes = ClipboardLayoutParams(context)
        sizes.setListProperties(list)
        listHeight = (list.layoutParams as FrameLayout.LayoutParams).height
        tiles.layoutParams.height = listHeight; empty.layoutParams.height = listHeight

        val keys = findViewById<MainKeyboardView>(R.id.bottom_row_keyboard)
        keys.setKeyboardActionListener(listener)
        PointerTracker.switchTo(keys)
        keys.setKeyboard(KeyboardLayoutSet.Builder.buildEmojiClipBottomRow(context, editorInfo).getKeyboard(KeyboardElement.CLIPBOARD_BOTTOM_ROW))

        val v = Vault.open(context); vault = v
        if (v != null) {
            v.listen(changed)
            val count = resources.getInteger(R.integer.config_clipboard_keyboard_col_count).coerceAtLeast(2)
            val rows = ((listHeight + context.dp(4)) / context.dp(56)).coerceAtLeast(1) // of choices, as many whole ones as fit
            val width = (ResourceUtils.getKeyboardWidth(context, Settings.getValues()) - context.dp(10)) / count - context.dp(4)
            adapter = RowAdapter(v, colors, width, (listHeight / rows - context.dp(6)).coerceAtMost(context.dp(64)), true, ::tap, ::hold, ::pin)
            list.itemAnimator = null
            list.layoutManager = StaggeredGridLayoutManager(count, RecyclerView.VERTICAL).apply { gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_NONE } // cards stay in their column
            uneven = false
            list.clearOnScrollListeners()
            list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(view: RecyclerView, state: Int) { if (uneven && state == RecyclerView.SCROLL_STATE_IDLE && !view.canScrollVertically(-1)) toTop() }
            })
            list.adapter = adapter
            list.setPadding(context.dp(5), 0, context.dp(5), 0)
        }
        show(if (startWithMore) Page.More(null) else startWithClip?.let { Page.One(it, Page.Recent) } ?: Page.Recent)
        startWithMore = false; startWithClip = null
    }

    fun stop() {
        findViewById<RewritePanel>(R.id.rewrite_panel).stop()
        vault?.unlisten(changed); vault = null
        if (::list.isInitialized) list.adapter = null
        adapter = null
    }

    // ---------------- what is shown ----------------

    private fun show(next: Page) {
        val moved = next != page
        if (moved) sureToDelete = false
        page = next
        val v = vault
        if (v == null) { tiles.isVisible = false; list.isVisible = false; say("Unlock your phone to see your clips", null); header(null); return }
        when (val p = next) {
            Page.Recent -> rows(v.recent().map { Row.OfClip(it) }, moved, "What you copy shows up here")
            Page.Synced -> if (Sync.open(context)?.signedIn == true) rows(v.synced().map { Row.OfClip(it) }, moved, "What you copy on your other devices shows up here", R.drawable.cv_cloud) else signIn()
            is Page.Pins -> {
                if (p.tag != null && v.tag(p.tag) == null) return show(Page.Pins(null))
                rows(v.foldersOf(p.tag).map { Row.OfFolder(it, v.inFolder(it.id).size) } + v.pins(p.tag).map { Row.OfClip(it) }, moved,
                    if (p.tag == null) "Tap the pin on a clip to keep it" else "Hold a clip and tap Tag to add it here")
            }
            is Page.InFolder -> {
                if (v.folder(p.folder) == null) return show(p.from)
                rows(v.inFolder(p.folder).map { Row.OfClip(it) }, moved, "Hold a clip and tap Folder to add it here")
            }
            is Page.One -> { if (v.clip(p.clip) == null) return show(p.from); actions(v.clip(p.clip)!!, p) }
            is Page.PickTag -> {
                val c = v.clip(p.clip) ?: return show(Page.Recent)
                rows(listOf(Row.Choice(null, "No tag", R.drawable.cv_close, c.tag == null)) + v.tags.map { Row.Choice(it.id, it.name, R.drawable.cv_tag, it.id == c.tag) } +
                    Row.Choice(NEW, "New tag", R.drawable.cv_plus, false), moved, "")
            }
            is Page.PickFolder -> {
                val c = v.clip(p.clip) ?: return show(Page.Recent)
                rows(listOf(Row.Choice(null, "No folder", R.drawable.cv_close, c.folder == null)) + v.folders.map { Row.Choice(it.id, v.title(it), R.drawable.cv_folder, it.id == c.folder) } +
                    Row.Choice(NEW, "New folder", R.drawable.cv_plus, false), moved, "")
            }
            is Page.More -> showTiles(listOf(
                Tile("Emoji", R.drawable.cv_smile) { type(KeyCode.EMOJI) },
                Tile("One hand", R.drawable.cv_hand) { type(KeyCode.ALPHA); type(KeyCode.TOGGLE_ONE_HANDED_MODE) },
                Tile("Open ClipVault", R.drawable.cv_clip) { openApp(null, null) },
                Tile("Settings", R.drawable.cv_set) { openApp("settings", null) },
                Tile(if (sureToDelete) "Tap to clear" else "Clear recent", R.drawable.cv_bin, true) { if (sureToDelete) { v.clearRecent(); show(p.from ?: Page.Recent) } else { sureToDelete = true; show(p) } },
            ))
        }
        header(v)
    }

    private fun rows(rows: List<Row>, moved: Boolean, hint: String, image: Int = R.drawable.cv_clip) {
        tiles.isVisible = false; list.isVisible = rows.isNotEmpty(); empty.isVisible = rows.isEmpty()
        if (rows.isEmpty()) say(hint, image)
        val top = !list.canScrollVertically(-1) // then stay there: something new goes above
        adapter?.submitList(rows) { if (moved || top) toTop() else uneven = true }
    }
    private fun toTop() { uneven = false; startOver(list) }

    private fun say(text: String, image: Int?) {
        empty.removeAllViews(); empty.isVisible = true
        if (image != null) empty.addView(icon(context, image, colors.muted), LayoutParams(context.dp(28), context.dp(28)).apply { bottomMargin = context.dp(10) })
        empty.addView(label(context, text, 14f, colors.muted).apply { gravity = Gravity.CENTER; maxLines = 2 })
    }

    /** My Apps asks the person, which only the app can start. */
    private fun signIn() {
        tiles.isVisible = false; list.isVisible = false
        say("Sync with your PC", R.drawable.cv_cloud)
        empty.addView(label(context, "Sign in", 14f, colors.onSoft, true).apply {
            gravity = Gravity.CENTER; background = round(colors.soft, context.dp(22).toFloat(), colors.text); setPadding(context.dp(22), 0, context.dp(22), 0)
            setOnClickListener { feedback(); openApp("settings", null) }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(44)).apply { topMargin = context.dp(12) })
    }

    private class Tile(val name: String, val icon: Int, val alert: Boolean = false, val main: Boolean = false, val run: () -> Unit)

    private fun actions(c: Clip, p: Page.One) { val videos = Downloader.links(c); showTiles(listOfNotNull(
        if (videos.isEmpty()) null else Tile("Download", R.drawable.cv_down, main = true) { Downloader.open(context, videos) },
        Tile(if (c.pinned) "Unpin" else "Pin", if (c.pinned) R.drawable.cv_pinned else R.drawable.cv_pin) { vault?.pin(c.id, !c.pinned) },
        Tile(vault?.tag(c.tag)?.name ?: "Tag", R.drawable.cv_tag) { show(Page.PickTag(c.id, p)) },
        Tile(vault?.folder(c.folder)?.name ?: "Folder", R.drawable.cv_folder) { show(Page.PickFolder(c.id, p)) },
        if (synced(c)) null else Tile("Note", R.drawable.cv_note) { openApp("note", c.id) },
        if (c.isImage || synced(c)) Tile("Copy", R.drawable.cv_copy) { copyToSystem(context, vault!!, c); show(p.from) } else if (videos.isNotEmpty()) null else Tile("Edit", R.drawable.cv_edit) { openApp("edit", c.id) },
        Tile(if (sureToDelete) "Tap to delete" else "Delete", R.drawable.cv_bin, true) { if (!c.pinned || sureToDelete) vault?.delete(c.id) else { sureToDelete = true; show(p) } },
    )) }

    private fun showTiles(all: List<Tile>) {
        list.isVisible = false; empty.isVisible = false; tiles.isVisible = true
        tiles.removeAllViews(); tiles.setPadding(context.dp(5), 0, context.dp(5), 0)
        all.chunked(3).forEach { three ->
            val row = LinearLayout(context)
            three.forEach { t ->
                row.addView(LinearLayout(context).apply {
                    orientation = VERTICAL; gravity = Gravity.CENTER; background = round(colors.card, context.dp(12).toFloat(), colors.text)
                    val tint = if (t.alert) colors.alert else colors.text
                    addView(icon(context, t.icon, if (t.main) colors.accent else tint), LayoutParams(context.dp(22), context.dp(22)).apply { bottomMargin = context.dp(8) })
                    addView(label(context, t.name, 13f, tint).apply { gravity = Gravity.CENTER; setPadding(context.dp(6), 0, context.dp(6), 0) })
                    contentDescription = t.name
                    setOnClickListener { feedback(); t.run() }
                }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { setMargins(context.dp(2), context.dp(3), context.dp(2), context.dp(3)) })
            }
            tiles.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, minOf(listHeight / 2, context.dp(96))))
        }
    }

    // ---------------- the header, where the suggestions are otherwise ----------------

    private fun header(v: Vault?) {
        val bar = KeyboardSwitcher.getInstance().clipHeader
        val p = page
        val key = if (v == null) "locked" else if (p.isTab) "tabs" + v.tags.joinToString { it.id + it.name } else "title"
        if (key == "tabs" + bar.getTag(R.id.clip_header) && bar.childCount > 0) return
        val scroll = (bar.findViewWithTag<View>("chips") as? HorizontalScrollView)?.scrollX ?: 0
        bar.removeAllViews()
        bar.setBackgroundColor(colors.background); bar.setPadding(context.dp(7), 0, context.dp(4), 0)
        if (v == null) return
        if (p.isTab) {
            bar.addView(button(R.drawable.cv_find, "Search") { KeyboardSwitcher.getInstance().openClipSearch() }, LayoutParams(context.dp(40), LayoutParams.MATCH_PARENT))
            val chips = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            fun chip(name: String, icon: Int?, to: Page) {
                val on = to == p; val tint = if (on) colors.chosen else ColorBlend.quiet(colors)
                chips.addView(LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL; background = round(0, context.dp(16).toFloat(), colors.text)
                    setPadding(context.dp(if (icon == null) 13 else 10), 0, context.dp(13), 0); isSelected = on; contentDescription = name
                    if (icon != null) addView(icon(context, icon, tint), LayoutParams(context.dp(15), context.dp(15)).apply { marginEnd = context.dp(5) })
                    addView(label(context, name, 13f, tint, on))
                    setOnClickListener { feedback(); show(to) }
                }, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(32)).apply { marginEnd = context.dp(7) })
            }
            chip("Recent", null, Page.Recent); chip("Synced", R.drawable.cv_cloud, Page.Synced); chip("Pinned", R.drawable.cv_pin, Page.Pins(null))
            v.tags.forEach { chip(it.name, R.drawable.cv_tag, Page.Pins(it.id)) }
            bar.addView(HorizontalScrollView(context).apply {
                tag = "chips"; isHorizontalScrollBarEnabled = false; isFillViewport = true; addView(chips, ViewGroup.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
                post { scrollTo(scroll, 0) }
            }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { marginStart = context.dp(7) })
            bar.addView(button(R.drawable.cv_more, "More") { show(Page.More(p)) }, LayoutParams(context.dp(40), LayoutParams.MATCH_PARENT))
        } else {
            val (title, side, back) = when (p) {
                is Page.InFolder -> Triple(v.title(v.folder(p.folder)!!), v.inFolder(p.folder).size.let { if (it == 1) "1 pin" else "$it pins" }, p.from)
                is Page.One -> v.clip(p.clip)!!.let { Triple(it.text?.trim()?.lineSequence()?.first() ?: "Picture", "Copied " + whenCopied(context, it.copied), p.from) }
                is Page.PickTag -> Triple("Tag", "", p.from)
                is Page.PickFolder -> Triple("Folder", "", p.from)
                is Page.More -> Triple("ClipVault", "", p.from)
                else -> Triple("", "", Page.Recent)
            }
            bar.addView(button(R.drawable.cv_back, "Back") { if (back == null) type(KeyCode.ALPHA) else show(back) }, LayoutParams(context.dp(40), LayoutParams.MATCH_PARENT))
            bar.addView(label(context, title, 16f, colors.text, true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { gravity = Gravity.CENTER_VERTICAL })
            bar.addView(label(context, side, 13f, colors.muted), LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_VERTICAL; marginStart = context.dp(10); marginEnd = context.dp(10) })
        }
    }

    private fun button(icon: Int, says: String, run: () -> Unit) = icon(context, icon, colors.text, says).apply {
        val i = context.dp(9); setPadding(i, i, i, i); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER; background = round(0, context.dp(10).toFloat(), colors.text)
        setOnClickListener { feedback(); run() }
    }

    // ---------------- taps ----------------

    private fun type(code: Int) = keyboardActionListener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)

    private fun tap(row: Row) {
        feedback()
        when (row) {
            is Row.OfClip -> paste(context, vault ?: return, row.clip, keyboardActionListener)
            is Row.OfFolder -> show(Page.InFolder(row.folder.id, page))
            is Row.Choice -> when (val p = page) {
                is Page.PickTag -> if (row.key == NEW) openApp("tag", p.clip) else { page = p.from; vault?.setTag(p.clip, row.key); show(p.from) }
                is Page.PickFolder -> if (row.key == NEW) openApp("folder", p.clip) else { page = p.from; vault?.setFolder(p.clip, row.key); show(p.from) }
                else -> Unit
            }
        }
    }
    private fun hold(row: Row) { if (row is Row.OfClip) { feedback(HapticEvent.KEY_LONG_PRESS); show(Page.One(row.clip.id, page)) } }
    private fun pin(c: Clip) {
        feedback()
        if (c.pinned && (c.tag != null || c.folder != null || c.note != null)) show(Page.One(c.id, page)) // unpinning would lose where it was: ask there
        else vault?.pin(c.id, !c.pinned)
    }
    private fun feedback(event: HapticEvent = HapticEvent.KEY_PRESS) { keyboardActionListener.onPressKey(KeyCode.NOT_SPECIFIED, 0, 1, event); keyboardActionListener.onReleaseKey(KeyCode.NOT_SPECIFIED, false) }
    private fun openApp(page: String?, clip: String?) = ClipVaultActivity.open(context, page, clip)

    companion object {
        /** The next time the panel opens it shows its menu: the "…" above the keys. */
        var startWithMore = false
        /** The next time the panel opens it shows this clip: one above the keys was held. */
        var startWithClip: String? = null
        private const val NEW = "\u0000new"

        fun paste(context: Context, vault: Vault, c: Clip, to: KeyboardActionListener) {
            insert(vault, c, to)
            if (Settings.getValues().mAlphaAfterClipHistoryEntry) to.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
        }
        /** Puts it into the field, whatever the keyboard shows. */
        fun insert(vault: Vault, c: Clip, to: KeyboardActionListener) {
            if (c.isImage) to.onContent(InputContentInfoCompat(vault.uri(c), android.content.ClipDescription("Picture", arrayOf(c.mime ?: "image/*")), null))
            else to.onTextInput(c.text)
        }
    }
}

/** Copied on another device and not kept here: it can be used, or made a pin. */
internal fun synced(c: Clip) = SyncedCopies.isSynced(c.id)

internal object ColorBlend { fun quiet(c: PanelColors) = androidx.core.graphics.ColorUtils.blendARGB(c.text, c.card, .18f) }

internal fun whenCopied(context: Context, at: Long): String =
    if (android.text.format.DateUtils.isToday(at)) android.text.format.DateFormat.getTimeFormat(context).format(at)
    else android.text.format.DateUtils.formatDateTime(context, at, android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_ABBREV_MONTH)

internal fun copyToSystem(context: Context, vault: Vault, c: Clip) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    cm.setPrimaryClip(if (c.isImage) android.content.ClipData.newUri(context.contentResolver, "Picture", vault.uri(c)) else android.content.ClipData.newPlainText("", c.text))
}
