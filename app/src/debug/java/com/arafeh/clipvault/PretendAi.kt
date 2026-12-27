// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import com.arafeh.myapps.sdk.Cloud
import helium314.keyboard.latin.utils.prefs
import org.json.JSONObject

/**
 * Only in debug builds: an AI that isn't there, to look at Rewrite without a PC, an account or My Apps. It never touches the real
 * clips or what is still to be sent: its own are empty, and only in memory. After it, open the keyboard again:
 *
 *     adb shell am broadcast -n com.arafeh.clipvault.debug/com.arafeh.clipvault.PretendAi [--es state off] [--es error expired] [--ei wait 5000] [--ez first true] [--ez stop true]
 *
 * [state] is what the AI says about itself, [error] how each question ends, [wait] the time for one in ms, "first" asks again at the
 * first use, and "stop" goes back to the real AI. It lasts until the keyboard's process ends.
 */
class PretendAi : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        if (intent.getBooleanExtra("first", false)) app.prefs().edit { remove(Rewrite.ACCEPTED) }
        old?.cloud?.close(); old = null
        if (intent.getBooleanExtra("stop", false)) { Rewrite.source = { Sync.open(it) }; return }
        val sync = Pretend(app, Door(intent.getStringExtra("state") ?: "ready", intent.getStringExtra("error"), intent.getIntExtra("wait", 3500).toLong()))
        sync.cloud.start(); sync.signedIn(null); old = sync
        Rewrite.source = { sync }
    }

    private class Pretend(context: Context, door: Cloud.Door) : Sync(context, Vault(context, null), door, null) { override val hasMyApps get() = true }

    private class Door(@Volatile var state: String, val error: String?, val wait: Long) : Cloud.Door {
        override fun ask(what: String, body: String?) = Cloud.Answer(200, 0, """{"epoch":"1","changes":[],"last":0,"more":false}""".byteInputStream())
        override fun ai(method: String, id: String?, body: String?): Cloud.AiAnswer {
            if (method == "ai-allow") state = "ready"
            if (method != "ai-ask") return Cloud.AiAnswer(state)
            Thread.sleep(wait)
            val q = JSONObject(body!!); val text = q.getString("text"); val order = q.optString("instructions"); val parts = q.optJSONArray("parts")
            val e = error ?: state.takeIf { it != "ready" }
            val said = if (e != null) JSONObject().put("error", e).put("message", "Pretend: $e")
                else if (parts != null) JSONObject().put("parts", JSONObject().apply { for (i in 0 until parts.length()) parts.getString(i).let { put(it, PARTS[it] ?: "Pretend, $it: $text") } })
                else JSONObject().put("answer", if ("into Arabic" in order) ARABIC else if ("into English" in order) "Hi Maya, sorry, I can't come at 3 today." else fixed(text))
            return Cloud.AiAnswer(body = said.toString().byteInputStream())
        }
        private fun fixed(text: String) = FIXES.entries.fold(text) { t, (wrong, right) -> t.replace(Regex("\\b$wrong\\b"), right) }.replaceFirstChar { it.uppercase() }
    }

    private companion object {
        var old: Sync? = null
        val FIXES = mapOf("cant" to "can't", "dont" to "don't", "tomorow" to "tomorrow", "insted" to "instead", "teh" to "the", "i" to "I", "maya" to "Maya")
        const val ARABIC = "\u0645\u0631\u062D\u0628\u064B\u0627 \u0645\u0627\u064A\u0627\u060C \u0623\u0639\u062A\u0630\u0631\u060C \u0644\u0646 \u0623\u062A\u0645\u0643\u0646 \u0645\u0646 \u0627\u0644\u062D\u0636\u0648\u0631 \u0627\u0644\u064A\u0648\u0645 \u0627\u0644\u0633\u0627\u0639\u0629 3."
        val PARTS = mapOf(
            "formal" to "Hi Maya, I need to reschedule our 3 pm meeting today due to a work matter. Would the same time tomorrow suit you?", "casual" to "Hey Maya, can't make 3 today, work stuff came up. Same time tomorrow? Sorry!",
            "polite" to "Hi Maya, I'm so sorry, but something came up at work and I can't make it at 3 today. Would tomorrow at the same time be all right for you?", "shorter" to "Can't make 3 today, sorry. Tomorrow, same time?",
            "one" to "Yes, see you at 3!", "two" to "Could we make it 3:30 instead?", "three" to "Sorry, not today. Tomorrow at 3?")
    }
}
