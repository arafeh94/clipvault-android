// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Modifier
import androidx.core.content.edit
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.UncachedInputMethodManagerUtils
import helium314.keyboard.settings.SettingsActivity

/** ClipVault outside the keyboard: setting it up, all clips, and settings. */
class ClipVaultActivity : ComponentActivity() {
    private var asked by mutableStateOf<Ask?>(null)
    private var enabled by mutableStateOf(false)
    private var current by mutableStateOf(false)

    /** What the keyboard wants the app to open: a page, or a question about a clip. */
    data class Ask(val page: String, val clip: String?)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) read(intent)
        check()
        setContent {
            Theme {
                Box(Modifier.fillMaxSize().background(look.page)) { App() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); read(intent) }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); check() } // also after the list of keyboards closes
    override fun onResume() { super.onResume(); check() }
    override fun onStart() { super.onStart(); Sync.open(this)?.seen(this, true) }
    override fun onStop() { super.onStop(); Sync.open(this)?.seen(this, false) }

    private fun read(i: Intent) { i.getStringExtra(PAGE)?.let { asked = Ask(it, i.getStringExtra(CLIP)) } }
    private fun check() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        enabled = UncachedInputMethodManagerUtils.isThisImeEnabled(this, imm)
        current = enabled && UncachedInputMethodManagerUtils.isThisImeCurrent(this, imm)
    }

    fun keyboardSettings(screen: String? = null) = startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.SCREEN, screen))
    fun turnOn() = startActivity(Intent(ACTION_INPUT_METHOD_SETTINGS))
    fun choose() = (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()

    @Composable private fun App() {
        val ready = enabled && current
        var later by rememberSaveable { mutableStateOf(false) }
        val pages = rememberSaveable(saver = listSaver({ it.toList() }, { it.toMutableStateList() })) { mutableStateListOf("clips") }
        var question by remember { mutableStateOf<Ask?>(null) }
        asked?.let { a -> asked = null; if (a.page == "settings") { if (pages.last() != "settings") pages.add("settings") } else question = a }
        BackHandler(pages.size > 1) { pages.removeAt(pages.lastIndex) }
        val back = { if (pages.size > 1) pages.removeAt(pages.lastIndex); Unit }

        if (!ready && !later) return SetupPage(enabled, null, { if (enabled) choose() else turnOn() }, { later = true })
        val vault = Vault.open(this) ?: return Hint("Your clips couldn't be opened. Close ClipVault and try again.")
        val sync = Sync.open(this)
        if (sync != null) {
            var arriving by rememberSaveable { mutableStateOf(false) }
            var offered by remember { mutableStateOf(prefs().getBoolean(OFFERED, false)) }
            val answered = { offered = true; prefs().edit { putBoolean(OFFERED, true) } }
            if (arriving) return ArrivingPage(sync) { arriving = false }
            if (ready && !offered && !sync.watch { signedIn } && question == null) return SetupPage(true, sync, {}, answered) { answered(); arriving = true }
        }
        val page = pages.last()
        val allow = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> if (yes) Screenshots.turn(this, Shots.Screen, true) }
        LaunchedEffect(ready, page, question) {
            if (!ready || page != "clips" || question != null || !Screenshots.shouldAsk(this@ClipVaultActivity)) return@LaunchedEffect
            Screenshots.asked(this@ClipVaultActivity)
            allow.launch(Screenshots.permission) // answers yes by itself when it is already allowed
        }
        when {
            page == "settings" -> SettingsPage(vault, ready, back, ::keyboardSettings) { later = false }
            page.startsWith("folder:") -> ClipsPage(vault, page.substringAfter(':'), back, {}, {})
            else -> ClipsPage(vault, null, back, { pages.add("folder:$it") }, { pages.add("settings") })
        }
        question?.let { q -> Question(vault, q) { question = null } }
    }

    companion object {
        const val PAGE = "page"
        private const val OFFERED = "clipvault_sync_offered"
        private const val CLIP = "clip"
        fun open(context: Context, page: String?, clip: String?) = context.startActivity(Intent(context, ClipVaultActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(PAGE, page).putExtra(CLIP, clip))
    }
}

/** Runs again whenever something in the vault changes. */
@Composable internal fun <T> Vault.watch(read: Vault.() -> T): T {
    var turn by remember(this) { mutableIntStateOf(0) }
    DisposableEffect(this) { val l = { turn++; Unit }; listen(l); onDispose { unlisten(l) } }
    return turn.let { read() }
}
