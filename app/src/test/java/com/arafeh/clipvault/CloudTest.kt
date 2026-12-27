// SPDX-License-Identifier: GPL-3.0-only
package com.arafeh.clipvault

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.arafeh.myapps.sdk.Cloud
import com.arafeh.myapps.sdk.CloudChange
import com.arafeh.myapps.sdk.CloudListener
import com.arafeh.myapps.sdk.CloudStatus
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** An account that has nothing for this app yet: the server says so with an epoch that is null, and resets whoever asks with one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CloudTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    private var everything = 0

    private val door = object : Cloud.Door {
        override fun ask(what: String, body: String?): Cloud.Answer {
            if (!what.startsWith("GET /v1/sync")) throw IOException("not in this test")
            if ("after=9007199254740991" !in what) asked.add(what) // that one only asks how big an item may be
            val reset = if ("epoch=" in what || "after=0" !in what) ""","reset":true""" else ""
            return Cloud.Answer(200, 0, """{"epoch":null,"last":0,"changes":[],"more":false$reset}""".byteInputStream())
        }
    }
    private val listener = object : CloudListener {
        override fun changed(changes: List<CloudChange>) = Unit
        override fun sendEverything() { everything++ }
    }
    private fun Cloud.untilAsked(times: Int) {
        repeat(300) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10); if (asked.size >= times && status == CloudStatus.UpToDate && !firstTime) return }
        error("asked ${asked.size} times, $status")
    }
    /** Turning it on asks what is new. */
    private fun Cloud.askAgain() { live = false; live = true }

    @Test fun `an account without anything is asked again without starting over`() {
        val cloud = Cloud(context, listener, null, door)
        cloud.start(); cloud.signedIn(null); cloud.untilAsked(1)
        cloud.askAgain(); cloud.untilAsked(2); cloud.close()
        assertEquals(1, everything); assertTrue(asked.all { it == "GET /v1/sync?after=0" }, "$asked")
    }

    @Test fun `an epoch that was kept as the word null is none`() {
        Cloud(context, listener, "null.db", door).close()
        context.openOrCreateDatabase("null.db", Context.MODE_PRIVATE, null).use { db ->
            for ((k, v) in listOf("signedIn" to "1", "epoch" to "null", "fresh" to "0", "last" to "0")) db.execSQL("INSERT OR REPLACE INTO state VALUES ('$k', '$v')")
        }
        val cloud = Cloud(context, listener, "null.db", door)
        cloud.start(); cloud.untilAsked(1); cloud.close()
        assertEquals(0, everything); assertEquals(listOf("GET /v1/sync?after=0"), asked)
    }
}
