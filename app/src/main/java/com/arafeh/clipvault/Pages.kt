// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.core.net.toUri
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.SubtypeLocaleUtils.displayName
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ---------------- parts ----------------

@Composable internal fun Say(text: String, size: Int = 14, color: Color = look.text, weight: FontWeight = FontWeight.Normal, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE, align: TextAlign? = null) =
    Text(text, modifier, color, fontSize = size.sp, fontWeight = weight, maxLines = lines, overflow = TextOverflow.Ellipsis, lineHeight = (size * 1.35).sp, textAlign = align)

@Composable internal fun Sign(icon: Int, size: Dp = 22.dp, color: Color = look.text, modifier: Modifier = Modifier) = Icon(painterResource(icon), null, modifier.size(size), color)

@Composable internal fun Tap(icon: Int, says: String, color: Color = look.text, run: () -> Unit) =
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = run).semantics { contentDescription = says }, Alignment.Center) { Sign(icon, 24.dp, color) }

internal fun Modifier.clickableButton(run: () -> Unit) = clickable(role = Role.Button, onClick = run)

@Composable internal fun Pill(text: String, main: Boolean = true, soft: Boolean = false, run: () -> Unit) =
    Box(Modifier.height(48.dp).clip(RoundedCornerShape(24.dp)).background(if (soft) look.soft else if (main) look.accent else Color.Transparent).clickable(role = Role.Button, onClick = run).padding(horizontal = if (main) 26.dp else 16.dp), Alignment.Center) {
        Say(text, 15, if (soft) look.onSoft else if (main) look.onAccent else look.accent, FontWeight.SemiBold)
    }

@Composable internal fun Hint(text: String) = Box(Modifier.fillMaxSize().padding(32.dp), Alignment.Center) { Say(text, 15, look.muted, align = TextAlign.Center) }

@Composable private fun Title(text: String, back: (() -> Unit)?, end: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (back == null) 20.dp else 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) Tap(R.drawable.cv_back, "Back", run = back)
        Say(text, 28, weight = FontWeight.Bold, modifier = Modifier.weight(1f), lines = 1)
        end()
    }

// ---------------- setup ----------------

/** [sync] is null while the keyboard itself isn't set up, because the clips may not be open yet. */
@Composable fun SetupPage(enabled: Boolean, sync: Sync?, go: () -> Unit, later: () -> Unit, signedIn: () -> Unit = {}) {
    val step = if (sync != null) 2 else if (enabled) 1 else 0
    val signIn = sync?.let { signIn(it, signedIn) }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Spacer(Modifier.height(44.dp))
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(look.soft), Alignment.Center) { Sign(R.drawable.cv_clip, 34.dp, look.onSoft) }
        Say("Set up ClipVault", 28, weight = FontWeight.Bold, modifier = Modifier.padding(top = 20.dp))
        Say("It keeps what you copy, right in your keyboard.", 15, look.quiet, modifier = Modifier.padding(top = 4.dp, bottom = 26.dp))
        listOf(Triple("Turn on the keyboard", "Android asks you to confirm it", "Turn on"), Triple("Make it your keyboard", "So it can see what you copy", "Choose"),
            Triple("Sync with your PC", "Your pins and what you copy. Optional", signIn?.first ?: "Sign in")).forEachIndexed { i, (name, about, button) ->
            val now = i == step; val done = i < step
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(18.dp)).background(look.card).padding(16.dp)) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(if (now || done) look.soft else look.page), Alignment.Center) {
                    if (done) Sign(R.drawable.cv_check, 18.dp, look.onSoft) else Say("${i + 1}", 14, if (now) look.onSoft else look.muted, FontWeight.SemiBold)
                }
                Column(Modifier.padding(start = 14.dp)) {
                    Say(name, 16, if (now || done) look.text else look.quiet, FontWeight.SemiBold)
                    Say(if (done) "Done" else about, 13, look.muted)
                    if (now) Row(Modifier.padding(top = 14.dp)) { Pill(button, run = signIn?.second ?: go); if (i == 2) Pill("Not now", false, run = later) }
                }
            }
        }
        if (step < 2) Pill("Not now", false, run = later)
        Say("The keyboard can't use the internet. My Apps does the syncing. What you type stays on this phone, unless you ask the AI about it.", 13, look.muted, modifier = Modifier.padding(vertical = 20.dp))
    }
}

// ---------------- clips ----------------

private const val RECENT = "recent"
private const val SYNCED = "synced"
private const val PINNED = "pinned"

/** All clips, or those of one folder. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun ClipsPage(vault: Vault, folderId: String?, back: () -> Unit, openFolder: (String) -> Unit, settings: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(RECENT) }
    var words by rememberSaveable { mutableStateOf("") }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<ClipVaultActivity.Ask?>(null) }
    val folder = vault.watch { folder(folderId) }
    val tags = vault.watch { tags.toList() }
    if (folderId != null && folder == null) { LaunchedEffect(Unit) { back() }; return }
    val tag = tags.firstOrNull { it.id == tab }
    if (tab != RECENT && tab != SYNCED && tab != PINNED && tag == null) tab = PINNED
    val folders = vault.watch { if (words.isNotBlank() || folderId != null || tab == RECENT || tab == SYNCED) emptyList() else foldersOf(tag?.id).map { it to inFolder(it.id).size } }
    val clips = vault.watch { if (words.isNotBlank()) search(words) else if (folderId != null) inFolder(folderId) else if (tab == RECENT) recent() else if (tab == SYNCED) synced() else pins(tag?.id) }
    val sync = if (tab == SYNCED && words.isBlank() && folderId == null) Sync.open(LocalContext.current) else null
    val signedOut = sync?.watch { !signedIn } == true
    val list = rememberLazyListState()
    LaunchedEffect(tab, words) { list.scrollToItem(0) }

    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
            Title(folder?.let(vault::title) ?: "ClipVault", if (folderId != null) back else null) {
                if (folder != null) Tap(R.drawable.cv_more, "Change folder") { ask = ClipVaultActivity.Ask("folder:edit", folder.id) }
                else {
                    if (tag != null) Tap(R.drawable.cv_tag, "Change tag") { ask = ClipVaultActivity.Ask("tag:edit", tag.id) }
                    Tap(R.drawable.cv_set, "Settings", run = settings)
                }
            }
            if (folderId == null) {
                Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().height(48.dp).clip(RoundedCornerShape(24.dp)).background(look.card).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Sign(R.drawable.cv_find, 20.dp, look.quiet)
                    Box(Modifier.weight(1f).padding(start = 10.dp)) {
                        if (words.isEmpty()) Say("Search", 16, look.muted)
                        BasicTextField(words, { words = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Search" }, textStyle = TextStyle(look.text, 16.sp), singleLine = true, cursorBrush = SolidColor(look.accent))
                    }
                    if (words.isNotEmpty()) Tap(R.drawable.cv_close, "Clear") { words = "" }
                }
                if (words.isBlank()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(7.dp)) {
                    Chip("Recent", null, tab == RECENT) { tab = RECENT }
                    Chip("Synced", R.drawable.cv_cloud, tab == SYNCED) { tab = SYNCED }
                    Chip("Pinned", R.drawable.cv_pin, tab == PINNED) { tab = PINNED }
                    tags.forEach { t -> Chip(t.name, R.drawable.cv_tag, tab == t.id) { tab = t.id } }
                    Chip("New tag", R.drawable.cv_plus, false) { ask = ClipVaultActivity.Ask("tag", null) }
                } else Spacer(Modifier.height(12.dp))
            }
            if (signedOut) Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { SyncCard(sync!!) }
            else if (folders.isEmpty() && clips.isEmpty()) Hint(when {
                words.isNotBlank() -> "Nothing found"
                folderId != null -> "Nothing in this folder yet. Open a clip and tap Folder to add it."
                tab == RECENT -> "What you copy shows up here."
                tab == SYNCED -> "What you copy on your other devices shows up here."
                tag != null -> "Open a clip and tap Tag to add it here."
                else -> "Open a clip and tap Pin to keep it."
            }) else LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(16.dp, 4.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(folders, key = { it.first.id }) { (f, count) ->
                    Card(Modifier.clickable { openFolder(f.id) }) {
                        Sign(R.drawable.cv_folder, 24.dp, look.accent)
                        Column(Modifier.weight(1f).padding(start = 14.dp)) { Say(vault.title(f), 16, weight = FontWeight.SemiBold, lines = 1); Say(if (count == 1) "1 pin" else "$count pins", 13, look.muted) }
                        Sign(R.drawable.cv_next, 18.dp, look.muted)
                    }
                }
                items(clips, key = { it.id }) { c -> ClipCard(vault, c) { open = c.id } }
            }
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(20.dp).size(64.dp).clip(RoundedCornerShape(20.dp)).background(look.accent)
            .clickable(role = Role.Button) { ask = ClipVaultActivity.Ask("new", folderId ?: tag?.id) }.semantics { contentDescription = "New pin" }, Alignment.Center) { Sign(R.drawable.cv_plus, 26.dp, look.onAccent) }
    }
    open?.let { id ->
        val c = vault.watch { clip(id) }
        if (c == null) open = null
        else ModalBottomSheet({ open = null }, sheetState = rememberModalBottomSheetState(true), containerColor = look.page, dragHandle = { Box(Modifier.padding(top = 12.dp, bottom = 8.dp).size(36.dp, 4.dp).clip(CircleShape).background(look.line)) }) {
            ClipSheet(vault, c, { ask = it }) { open = null }
        }
    }
    ask?.let { q -> Question(vault, q) { ask = null } }
}

@Composable private fun Chip(name: String, icon: Int?, on: Boolean, run: () -> Unit) =
    Row(Modifier.minimumInteractiveComponentSize().height(34.dp).clip(RoundedCornerShape(17.dp)).background(if (on) look.soft else look.card).clickable(role = Role.Tab, onClick = run).padding(horizontal = 13.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        val c = if (on) look.onSoft else look.quiet
        if (icon != null) Sign(icon, 15.dp, c)
        Say(name, 13, c, if (on) FontWeight.SemiBold else FontWeight.Medium, lines = 1)
    }

@Composable private fun Card(modifier: Modifier, content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 70.dp).clip(RoundedCornerShape(16.dp)).background(look.card).then(modifier).padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, content = content)

@Composable private fun ClipCard(vault: Vault, c: Clip, open: () -> Unit) = Card(Modifier.clickable(onClick = open)) {
    val context = LocalContext.current
    val from = listOfNotNull(c.note, vault.folder(c.folder)?.let(vault::title) ?: vault.tag(c.tag)?.name, whenCopied(context, c.copied)).joinToString(" · ")
    Column(Modifier.weight(1f).padding(end = 8.dp)) {
        if (c.isImage) Picture(vault, c, Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(8.dp)), ContentScale.Crop)
        else Say(c.text!!.take(300).trim(), 15, lines = 2)
        Say(from, 13, look.muted, lines = 1, modifier = Modifier.padding(top = if (c.isImage) 6.dp else 1.dp))
    }
    Tap(if (c.pinned) R.drawable.cv_pinned else R.drawable.cv_pin, if (c.pinned) "Unpin" else "Pin", if (c.pinned) look.accent else look.muted) {
        if (c.pinned && (c.tag != null || c.folder != null || c.note != null)) open() else vault.pin(c.id, !c.pinned)
    }
}

@Composable private fun Picture(vault: Vault, c: Clip, modifier: Modifier, scale: ContentScale, max: Int = 900) {
    val image by produceState<ImageBitmap?>(null, c.id) { value = withContext(Dispatchers.IO) { Thumbs.load(vault.fileOf(c), max)?.asImageBitmap() } }
    image?.let { Image(it, "Picture", modifier, contentScale = scale) } ?: Box(modifier.background(look.page))
}

@Composable private fun ClipSheet(vault: Vault, c: Clip, ask: (ClipVaultActivity.Ask) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var sure by remember(c.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(look.card).heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(18.dp)) {
            if (c.isImage) Picture(vault, c, Modifier.fillMaxWidth(), ContentScale.FillWidth) else SelectionContainer { Say(c.text!!, 15) }
        }
        Say(listOfNotNull(c.note, "Copied " + whenCopied(context, c.copied)).joinToString(" · "), 13, look.muted, modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 10.dp))
        val tiles = listOfNotNull(
            Tile(if (c.pinned) "Unpin" else "Pin", if (c.pinned) R.drawable.cv_pinned else R.drawable.cv_pin) { vault.pin(c.id, !c.pinned) },
            Tile(vault.tag(c.tag)?.name ?: "Tag", R.drawable.cv_tag) { ask(ClipVaultActivity.Ask("tag:pick", c.id)) },
            Tile(vault.folder(c.folder)?.name ?: "Folder", R.drawable.cv_folder) { ask(ClipVaultActivity.Ask("folder:pick", c.id)) },
            if (synced(c)) null else Tile("Note", R.drawable.cv_note) { ask(ClipVaultActivity.Ask("note", c.id)) },
            Tile("Copy", R.drawable.cv_copy) { copyToSystem(context, vault, c); close() },
            Tile(if (sure) "Tap to delete" else "Delete", R.drawable.cv_bin, true) { if (!c.pinned || sure) { close(); vault.delete(c.id) } else sure = true },
        )
        tiles.chunked(3).forEach { three ->
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.spacedBy(6.dp)) {
                three.forEach { t ->
                    val color = if (t.alert) look.alert else look.text
                    Column(Modifier.weight(1f).height(80.dp).clip(RoundedCornerShape(12.dp)).background(look.card).clickable(role = Role.Button, onClick = t.run).padding(6.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                        Sign(t.icon, 22.dp, color); Spacer(Modifier.height(7.dp)); Say(t.name, 13, color, FontWeight.Medium, lines = 1)
                    }
                }
                repeat(3 - three.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
private class Tile(val name: String, val icon: Int, val alert: Boolean = false, val run: () -> Unit)

// ---------------- questions ----------------

/** Everything that needs a word typed or something picked: also what the keyboard hands over, because it can't type into itself. */
@Composable fun Question(vault: Vault, q: ClipVaultActivity.Ask, close: () -> Unit) {
    val clip = q.clip?.let { vault.clip(it) }
    var newOne by remember(q) { mutableStateOf(false) }
    when (q.page) {
        "new" -> Write("New pin", "", "Pin", true, close) { text ->
            val c = vault.addText(text, pinned = true)
            if (c != null && q.clip != null) { if (vault.folder(q.clip) != null) vault.setFolder(c.id, q.clip) else vault.setTag(c.id, q.clip) }
        }
        "note" -> if (clip == null) close() else Write("Note", clip.note ?: "", "Save", true, close, true) { vault.setNote(clip.id, it) }
        "edit" -> if (clip == null || clip.isImage) close() else {
            val before = remember(q) { clip.text!! } // it can change on another device meanwhile
            Write("Edit", before, "Save", true, close) { if (it != before) vault.setText(clip.id, it) }
        }
        "tag" -> Write("New tag", "", "Add", false, close) { name -> vault.addTag(name)?.let { t -> if (clip != null) vault.setTag(clip.id, t.id) } }
        "folder" -> Write("New folder", "", "Add", false, close) { name -> vault.addFolder(name, clip?.tag)?.let { f -> if (clip != null) vault.setFolder(clip.id, f.id) } }
        "tag:edit" -> vault.tag(q.clip)?.let { t -> Write("Tag", t.name, "Save", false, close, delete = { vault.deleteTag(t.id) }) { vault.renameTag(t.id, it) } } ?: close()
        "folder:edit" -> vault.folder(q.clip)?.let { f -> Write("Folder", f.name, "Save", false, close, delete = { vault.deleteFolder(f.id) }) { vault.renameFolder(f.id, it) } } ?: close()
        "tag:pick" -> if (clip == null) close() else if (newOne) Question(vault, ClipVaultActivity.Ask("tag", clip.id), close)
            else Pick("Tag", listOf(null to "No tag") + vault.tags.map { it.id to it.name }, clip.tag, "New tag", { newOne = true }, close) { vault.setTag(clip.id, it) }
        "folder:pick" -> if (clip == null) close() else if (newOne) Question(vault, ClipVaultActivity.Ask("folder", clip.id), close)
            else Pick("Folder", listOf(null to "No folder") + vault.folders.map { it.id to vault.title(it) }, clip.folder, "New folder", { newOne = true }, close) { vault.setFolder(clip.id, it) }
        else -> close()
    }
}

@Composable private fun Write(title: String, start: String, button: String, long: Boolean, close: () -> Unit, mayBeEmpty: Boolean = false, delete: (() -> Unit)? = null, done: (String) -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue(start, TextRange(start.length))) } // not saved: a long text would be too much for Android to keep
    var sure by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    AlertDialog(close, containerColor = look.card, title = { Say(title, 20, weight = FontWeight.SemiBold) },
        text = {
            Column {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = title }, singleLine = !long, maxLines = if (long) 6 else 1, shape = RoundedCornerShape(12.dp))
                if (sure) Say("Your clips stay pinned.", 13, look.muted, modifier = Modifier.padding(top = 10.dp))
            }
            LaunchedEffect(Unit) { focus.requestFocus() }
        },
        dismissButton = {
            if (delete != null) TextButton({ if (sure) { delete(); close() } else sure = true }) { Text(if (sure) "Tap to delete" else "Delete", color = look.alert) }
            TextButton(close) { Text("Cancel") }
        },
        confirmButton = { TextButton({ done(text.text); close() }, enabled = (mayBeEmpty || text.text.isNotBlank()) && text.text.length <= Vault.MAX_TEXT) { Text(button) } })
}

@Composable private fun <T> Pick(title: String, choices: List<Pair<T, String>>, now: T, extra: String?, onExtra: () -> Unit, close: () -> Unit, done: (T) -> Unit) =
    AlertDialog(close, containerColor = look.card, title = { Say(title, 20, weight = FontWeight.SemiBold) }, confirmButton = {}, dismissButton = { TextButton(close) { Text("Cancel") } }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            choices.forEach { (key, name) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).clickable { done(key); close() }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Say(name, 16, modifier = Modifier.weight(1f), lines = 1)
                    if (key == now) Sign(R.drawable.cv_check, 20.dp, look.accent)
                }
            }
            if (extra != null) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp)).clickable(onClick = onExtra).padding(horizontal = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Sign(R.drawable.cv_plus, 20.dp, look.accent); Say(extra, 16, look.accent, FontWeight.Medium)
            }
        }
    })

// ---------------- settings ----------------

@Composable fun SettingsPage(vault: Vault, ready: Boolean, back: () -> Unit, keyboard: (String?) -> Unit, setUp: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.prefs() }
    var save by remember { mutableStateOf(prefs.getBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, Defaults.PREF_ENABLE_CLIPBOARD_HISTORY)) }
    var show by remember { mutableStateOf(prefs.getBoolean(Settings.PREF_SUGGEST_CLIPBOARD_CONTENT, Defaults.PREF_SUGGEST_CLIPBOARD_CONTENT)) }
    var keep by remember { mutableIntStateOf(prefs.getInt(Vault.PREF_KEEP, Vault.KEEP)) }
    var picking by remember { mutableStateOf(false) }
    val shots = remember { mutableStateMapOf<Shots, Boolean>().apply { Shots.entries.forEach { put(it, Screenshots.on(context, it)) } } }
    var asking by rememberSaveable { mutableStateOf(Shots.Screen) }
    var refused by remember { mutableStateOf(false) }
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> if (yes) { shots[asking] = true; Screenshots.turn(context, asking, true) } else refused = true }
    val turn = { what: Shots, on: Boolean -> if (on && !Screenshots.allowed(context)) { asking = what; allow.launch(Screenshots.permission) } else { shots[what] = on; Screenshots.turn(context, what, on) } }
    if (refused) AlertDialog({ refused = false }, containerColor = look.card, title = { Say("Photos aren't allowed", 20, weight = FontWeight.SemiBold) },
        text = { Say("In the phone's settings, open Permissions, then Photos, and choose to always allow all.", 15, look.quiet) },
        dismissButton = { TextButton({ refused = false }) { Text("Cancel") } },
        confirmButton = { TextButton({ refused = false; context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())) }) { Text("Open") } })
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Spacer(Modifier.height(8.dp))
        Title("Settings", back)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Sync.open(context)?.let { sync ->
                SyncCard(sync)
                if (sync.watch { signedIn }) Group(null) { Line("Sync what I copy", "Your last 10 copies show up on your other devices", sync.watch { sendsCopies }) { sync.sendsCopies = !sync.sendsCopies } }
            }
            if (!ready) Group(null) { Line("Finish setting up", "ClipVault isn't your keyboard yet", run = setUp) }
            Group("Clips") {
                Line("Save what I copy", "Passwords marked as private are skipped", save) { save = !save; prefs.edit { putBoolean(Settings.PREF_ENABLE_CLIPBOARD_HISTORY, save) } }
                Divide()
                Line("Keep", "The newest $keep. Pins always stay") { picking = true }
                Divide()
                Line("Save screenshots", "Needs to be allowed to see all your photos", shots[Shots.Screen]) { turn(Shots.Screen, shots[Shots.Screen] != true) }
                Divide()
                Line("Save new photos", "A smaller copy, without the place. Needs to be allowed to see all your photos", shots[Shots.Camera]) { turn(Shots.Camera, shots[Shots.Camera] != true) }
                Divide()
                Line("Show a new copy above the keys", "Tap it to paste", show) { show = !show; prefs.edit { putBoolean(Settings.PREF_SUGGEST_CLIPBOARD_CONTENT, show) } }
            }
            Group("Keyboard") {
                Line("Languages and layouts", SubtypeSettings.getEnabledSubtypes(true).joinToString(", ") { it.displayName() }) { keyboard(SettingsDestination.Languages) }
                Divide(); Line("Look", "Colors, key shapes, size") { keyboard(SettingsDestination.Appearance) }
                Divide(); Line("Typing", "Number row, sounds, vibration") { keyboard(SettingsDestination.Preferences) }
                Divide(); Line("Suggestions", "Autocorrect and words") { keyboard(SettingsDestination.TextCorrection) }
                Divide(); Line("More", "Toolbar, dictionaries, backup") { keyboard(null) }
            }
            Say("ClipVault ${BuildConfig.VERSION_NAME}. Built on HeliBoard, GPL-3.0.", 13, look.muted, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
            Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable { context.startActivity(Intent(Intent.ACTION_VIEW, SOURCE.toUri())) }.padding(horizontal = 4.dp, vertical = 12.dp)) { Say("Source code", 13, look.accent, FontWeight.SemiBold) }
        }
    }
    if (picking) Pick("Keep", listOf(100, 250, 500, 1000).map { it to "The newest $it" }, keep, null, {}, { picking = false }) { keep = it; prefs.edit { putInt(Vault.PREF_KEEP, it) }; vault.trimAndTell() }
}
private const val SOURCE = "https://github.com/arafeh94/clipvault-android"

@Composable private fun Group(name: String?, content: @Composable ColumnScope.() -> Unit) {
    if (name != null) Say(name, 14, look.accent, FontWeight.SemiBold, Modifier.padding(start = 4.dp, top = 14.dp, bottom = 8.dp))
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(18.dp)).background(look.card), content = content)
}
@Composable private fun Divide() = Box(Modifier.padding(horizontal = 18.dp).fillMaxWidth().height(1.dp).background(look.line))

@Composable private fun Line(name: String, about: String, on: Boolean? = null, run: () -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 66.dp).clickable(role = if (on == null) Role.Button else Role.Switch, onClick = run).padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) { Say(name, 16, weight = FontWeight.Medium); Say(about, 13, look.muted, lines = 2) }
        if (on == null) Sign(R.drawable.cv_next, 18.dp, look.muted)
        else Switch(on, null, colors = SwitchDefaults.colors(checkedThumbColor = look.onAccent, checkedTrackColor = look.accent, uncheckedTrackColor = look.line, uncheckedThumbColor = look.quiet, uncheckedBorderColor = Color.Transparent))
    }
