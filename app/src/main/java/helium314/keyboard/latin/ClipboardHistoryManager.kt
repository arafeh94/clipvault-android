// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.content.edit
import com.arafeh.clipvault.ClipPanel
import com.arafeh.clipvault.Downloader
import com.arafeh.clipvault.Screenshots
import com.arafeh.clipvault.StripClips
import com.arafeh.clipvault.Sync
import com.arafeh.clipvault.Vault
import helium314.keyboard.compat.ClipboardManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.prefs
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ClipboardHistoryManager(
        private val latinIME: LatinIME
) : ClipboardManager.OnPrimaryClipChangedListener {

    private lateinit var clipboardManager: ClipboardManager
    private var chips: View? = null
    private var chipClips = emptyList<Pair<String, String>>()
    private var chipVideos = emptyList<String>()
    private var chipsIn: ViewGroup? = null
    private val clipsChanged: () -> Unit = { latinIME.refreshStripClips() }
    private var tempPrimaryClip = false
    private var swappingUntil = 0L

    fun onCreate() {
        clipboardManager = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboardManager.addPrimaryClipChangedListener(this)
        if (latinIME.mSettings.current.mClipboardHistoryEnabled)
            fetchPrimaryClip()
        Screenshots.start(latinIME)
    }

    fun onDestroy() {
        clipboardManager.removePrimaryClipChangedListener(this)
    }

    override fun onPrimaryClipChanged() {
        // Make sure we read clipboard content only if history settings is set
        if (System.currentTimeMillis() < swappingUntil) { // a picture is being pasted through the clipboard: nobody copied anything
            clipboardManager.primaryClipDescription?.let { latinIME.prefs().edit { putLong(PREF_SEEN, it.timestampOrNow()) } }
            return
        }
        if (latinIME.mSettings.current.mClipboardHistoryEnabled) fetchPrimaryClip()
    }

    // todo for later
    //  setting whether to store sensitive clip data?
    //  care about other clip items than first?
    private fun fetchPrimaryClip() {
        if (tempPrimaryClip) return // avoid updating history
        val clipData = clipboardManager.primaryClip ?: return
        if (clipData.itemCount == 0) return
        val clipItem = clipData.getItemAt(0) ?: return
        val description = clipData.description ?: return
        if (isPrivate(description, if (latinIME.currentInputStarted) latinIME.currentInputEditorInfo?.inputType else null)) {
            latinIME.prefs().edit { putLong(PREF_SEEN, ClipboardManagerCompat.getClipTimestamp(clipData)) } // nor later, when another field has the focus
            return
        }
        val vault = Vault.open(latinIME) ?: return
        val timeStamp = ClipboardManagerCompat.getClipTimestamp(clipData)
        // the same copy is seen again each time the keyboard starts, and may have been deleted since
        val seen = latinIME.prefs().getLong(PREF_SEEN, 0)
        if (timeStamp == seen) return
        latinIME.prefs().edit { putLong(PREF_SEEN, timeStamp) }

        val image = (0 until description.mimeTypeCount).map { description.getMimeType(it) }.firstOrNull { it.startsWith("image/") }
            ?: clipItem.uri?.let { u -> try { latinIME.contentResolver.getType(u) } catch (_: Exception) { null } }?.takeIf { it.startsWith("image/") } // some phones only say it is a link
        val sync = Sync.open(latinIME)
        if (image != null && clipItem.uri != null) vault.addImage(clipItem.uri, image, timeStamp) { if (it != null) sync?.copied(it, timeStamp) }
        else if (description.hasMimeType("text/*")) vault.addText(clipItem.coerceToText(latinIME).toString(), timeStamp)?.let { sync?.copied(it, timeStamp) }
    }

    fun getPrimaryClipIfText(): String? {
        if (tempPrimaryClip) return null // avoid updating history
        val clipData = clipboardManager.primaryClip ?: return null
        if (clipData.itemCount == 0) return null
        val clipItem = clipData.getItemAt(0) ?: return null
        return if (clipData.description?.hasMimeType("text/*") == true)
            clipItem.coerceToText(latinIME).toString().takeIf { it.isNotEmpty() }
        else null
    }

    // fallback method because in some apps there is no supported mime type and commitContend does nothing,
    // but KeyEvent.KEYCODE_PASTE for pasting from primary clip works fine
    // (actually we do change the primary clip, but (try to) revert immediately)
    fun pasteWithoutChangingClips(content: InputContentInfoCompat) {
        Log.d(TAG, "trying fallback pasting with system clipboard")
        val primaryClip = clipboardManager.primaryClip
        val tempClip = ClipData(content.description, ClipData.Item(content.contentUri))
        tempPrimaryClip = true
        swappingUntil = System.currentTimeMillis() + 1500
        clipboardManager.setPrimaryClip(tempClip)
        latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.CLIPBOARD_PASTE, 0,
            Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false))
        tempPrimaryClip = false
        if (primaryClip == null)
            return
        // we need to wait a little before switching back to the original primary clip
        // a. it can happen that we switch back before the pasting has started, in that case we only past the primary clip
        // b. if we switch while the clip is pasted, it might crash the app (tested with joplin and logseq)
        // todo: replacing the current primary clip is far from ideal, try finding a different way
        GlobalScope.launch {
            delay(500)
            try {
                clipboardManager.setPrimaryClip(primaryClip)
            } catch (e: Exception) {
                Log.i(TAG, "could not go back to old primary clip", e)
                // happens wen the clip was a file
                // try to find it in out clipboard entries
                val vault = Vault.open(latinIME)
                val clip = vault?.all()?.firstOrNull { it.copied == ClipboardManagerCompat.getClipTimestamp(primaryClip) }
                if (clip?.file != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription("", arrayOf(clip.mime)),
                        ClipData.Item(vault.uri(clip))
                    ))
                else if (clip != null)
                    clipboardManager.setPrimaryClip(ClipData(
                        ClipDescription("", arrayOf("text/*")),
                        ClipData.Item(clip.text)
                    ))
            }
        }
    }

    fun clearHistory() {
        Vault.open(latinIME)?.clearRecent()
        ClipboardManagerCompat.clearPrimaryClip(clipboardManager)
    }

    /** While the keyboard is on the screen, what is copied or arrives shows up above the keys at once. */
    fun watchClips(on: Boolean) {
        if (on) Downloader.look(latinIME)
        Vault.open(latinIME)?.let { if (on) it.listen(clipsChanged) else it.unlisten(clipsChanged) }
        if (!on) chips = null // the next time they start at the newest again
    }

    /** Only empties the bar: the clips stay. */
    private fun clearBar() {
        latinIME.prefs().edit { putLong(PREF_CLEARED, System.currentTimeMillis()) }
        latinIME.removeExternalSuggestions()
    }

    /** The newest clips, or null when there is nothing to show in this field. It is the same view as long as they are the same. */
    fun getClipboardSuggestionView(editorInfo: EditorInfo?, parent: ViewGroup?): View? {
        val settings = latinIME.mSettings.current
        val vault = Vault.open(latinIME)
        val takes = editorInfo?.let { EditorInfoCompat.getContentMimeTypes(it) } ?: emptyArray()
        val now = System.currentTimeMillis()
        val cleared = latinIME.prefs().getLong(PREF_CLEARED, 0).takeIf { it <= now } ?: 0 // later than now: the clock was wrong
        val clips = StripClips.pick(vault, settings.mSuggestClipboardContent && !settings.mIsLocked, editorInfo?.inputType ?: InputType.TYPE_NULL, takes, cleared, now)
        if (vault == null || parent == null || clips.isEmpty()) return null
        val same = clips.map { it.id to it.hash }
        val videos = StripClips.videos(vault, clips, cleared, now)
        if (chips == null || same != chipClips || videos != chipVideos || parent !== chipsIn) {
            chipClips = same; chipVideos = videos; chipsIn = parent
            chips = StripClips.view(latinIME, vault, clips, { view, clip ->
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
                ClipPanel.insert(vault, clip, latinIME.mKeyboardActionListener)
            }, { clip ->
                if (latinIME.mSettings.current.mClipboardHistoryEnabled) { // otherwise the key for the clips pastes
                    AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(parent, HapticEvent.KEY_LONG_PRESS)
                    ClipPanel.startWithClip = clip.id
                    latinIME.onCodeInput(KeyCode.CLIPBOARD, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, false)
                }
            }, { view ->
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
                clearBar()
            }, videos, { view ->
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
                Downloader.open(latinIME, videos)
            })
        }
        return chips
    }

    private fun ClipDescription.timestampOrNow() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) timestamp else System.currentTimeMillis()

    companion object {
        private val TAG = "ClipboardHistoryManager"
        private const val PREF_SEEN = "clipvault_seen"
        private const val PREF_CLEARED = "clipvault_bar_cleared"

        /** Copied from a password field, also one that shows its text (Android doesn't mark that), or marked as private by the app. It is neither kept nor sent. */
        fun isPrivate(description: ClipDescription, field: Int?) =
            ClipboardManagerCompat.getClipSensitivity(description) == true || field != null && InputTypeUtils.isAnyPasswordInputType(field)
    }
}
