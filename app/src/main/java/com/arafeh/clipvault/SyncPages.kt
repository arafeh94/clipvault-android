// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.app.Activity
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.arafeh.myapps.sdk.CloudStatus
import helium314.keyboard.latin.R

/** Runs again whenever something about syncing changes, and when the person comes back, perhaps with My Apps. */
@Composable internal fun <T> Sync.watch(read: Sync.() -> T): T {
    var turn by remember(this) { mutableIntStateOf(0) }
    DisposableEffect(this) { val l = { turn++; Unit }; listen(l); onDispose { unlisten(l) } }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { turn++ }
    return turn.let { read() }
}

/** What the button of signing in says and does: My Apps asks the person, or has to be there first. */
@Composable internal fun signIn(sync: Sync, done: () -> Unit = {}): Pair<String, () -> Unit> {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { if (it.resultCode == Activity.RESULT_OK) { sync.signedIn(it.data); done() } }
    val open = { try { context.startActivity(sync.openMyApps()) } catch (_: ActivityNotFoundException) { } }
    return when {
        !sync.watch { hasMyApps } -> "Get My Apps" to open
        sync.watch { oldMyApps } -> "Open My Apps" to open
        else -> "Sign in" to { sync.signInIntent()?.let(ask::launch); Unit }
    }
}

@Composable private fun Person(sync: Sync, end: @Composable RowScope.() -> Unit = {}) {
    val (name, email) = sync.watch { name to email }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(look.soft), Alignment.Center) { Say(name.take(1).uppercase(), 16, look.onSoft, FontWeight.SemiBold) }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) { Say(name, 16, weight = FontWeight.SemiBold, lines = 1); if (email != name) Say(email, 13, look.muted, lines = 1) }
        end()
    }
}

/** At the top of the settings. */
@Composable internal fun SyncCard(sync: Sync) = Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(18.dp)).background(look.card).padding(18.dp)) {
    val context = LocalContext.current
    val (button, go) = signIn(sync)
    if (sync.watch { signedIn }) {
        var sure by remember { mutableStateOf(false) }
        val (status, left) = sync.watch { status to toSend }
        val says = when {
            status == CloudStatus.Full -> "Your account is full"
            left > 0 -> "$left to send"
            status == CloudStatus.UpToDate -> "Up to date"
            status == CloudStatus.Offline -> "No internet"
            else -> "Syncing"
        }
        Person(sync) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(if (says == "Up to date") look.good else look.muted))
            Say(says, 13, look.quiet, modifier = Modifier.padding(start = 8.dp), lines = 1)
        }
        Row(Modifier.padding(top = 14.dp), Arrangement.spacedBy(8.dp)) {
            Pill("My Apps", soft = true) { try { context.startActivity(sync.openMyApps()) } catch (_: ActivityNotFoundException) { } }
            Pill(if (sure) "Tap to sign out" else "Sign out", false) { if (sure) { sure = false; sync.signOut() } else sure = true }
        }
    } else {
        val old = sync.watch { oldMyApps }; val here = sync.watch { hasMyApps }
        Say(if (old) "Sync needs a newer My Apps" else if (here) "Sync with your PC" else "Sync needs My Apps", 16, weight = FontWeight.SemiBold)
        Say(if (old) "Update My Apps, then sign in here." else if (here) "Your pins and your last copies, on all your devices." else "It keeps you signed in and moves your pins and copies, because this keyboard is offline.", 14, look.muted, modifier = Modifier.padding(top = 4.dp, bottom = 14.dp))
        Pill(button, run = go)
    }
}

/** After signing in for the first time. */
@Composable internal fun ArrivingPage(sync: Sync, start: () -> Unit) = Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp)) {
    val (arriving, count) = sync.watch { arriving to arrived }
    val offline = sync.watch { status == CloudStatus.Offline }
    val pins = if (count == 1) "1 pin" else "$count pins"
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(44.dp))
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(18.dp)).background(look.soft), Alignment.Center) { Sign(R.drawable.cv_check, 34.dp, look.onSoft) }
        Say("ClipVault is ready", 28, weight = FontWeight.Bold, modifier = Modifier.padding(top = 20.dp))
        Say(if (arriving) "Your pins from your other devices are arriving." else "Your pins are the same on all your devices.", 15, look.quiet, modifier = Modifier.padding(top = 4.dp, bottom = 26.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(look.card).padding(18.dp)) {
            Person(sync)
            Say(when { !arriving -> if (count == 0) "Nothing new arrived" else "$pins arrived"; offline -> "Waiting for the internet"; else -> "$pins so far" }, 15, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 20.dp, bottom = 12.dp))
            // How many there are isn't known until the last one is here.
            if (arriving) LinearProgressIndicator(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape), look.accent, look.line)
            else Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(look.accent))
        }
        Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(18.dp)).background(look.card).padding(18.dp)) {
            Say("The keyboard can't use the internet.", 15, weight = FontWeight.SemiBold)
            Say("My Apps sends and gets your pins and copies, and the screenshots and photos you save. What you type stays on this phone, unless you ask the AI about it.", 13, look.muted, modifier = Modifier.padding(top = 4.dp))
        }
    }
    Box(Modifier.fillMaxWidth().padding(vertical = 20.dp).height(52.dp).clip(RoundedCornerShape(26.dp)).background(look.accent).clickableButton(start), Alignment.Center) { Say("Start", 15, look.onAccent, FontWeight.SemiBold, align = TextAlign.Center) }
}
