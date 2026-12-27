// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowProcess
import kotlin.test.Test
import kotlin.test.assertFalse

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SystemBroadcastReceiverTest {
    @Test fun `the app stays open when another keyboard is chosen`() {
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_USER_INITIALIZE, Intent.ACTION_LOCALE_CHANGED))
            SystemBroadcastReceiver().onReceive(ApplicationProvider.getApplicationContext<Context>(), Intent(action))
        assertFalse(ShadowProcess.wasKilled(Process.myPid()))
    }
}
