// Copyright (c) 2026 Mango9. SPDX-License-Identifier: GPL-3.0-or-later
package org.linphone.mango9

import android.app.NotificationManager
import android.content.Intent
import android.os.SystemClock
import android.view.WindowManager
import android.widget.CompoundButton
import androidx.navigation.fragment.NavHostFragment
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.linphone.R
import org.linphone.LinphoneApplication.Companion.coreContext
import org.linphone.LinphoneApplication.Companion.corePreferences
import org.linphone.core.Account
import org.linphone.core.Core
import org.linphone.core.Factory
import org.linphone.ui.main.MainActivity

/** Opt-in review evidence, offline fixture only; never changes a real signed-in installation. */
@RunWith(AndroidJUnit4::class)
class Mango9KeepAliveReviewInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun core(block: (Core) -> Unit) {
        val done = CountDownLatch(1)
        var failure: Throwable? = null
        coreContext.postOnCoreThread { sdk ->
            try {
            block(sdk)
        } catch (e: Throwable) { failure = e } finally { done.countDown() }
        }
        check(done.await(15, TimeUnit.SECONDS)); failure?.let { throw it }
    }

    private fun await(check: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!check()) { assertTrue("Expected service state", SystemClock.elapsedRealtime() < end); SystemClock.sleep(100) }
    }

    @Test fun keepAliveCanBeEnabledAndStoppedFromSettings() {
        assumeTrue(context.packageName.endsWith(".debug"))
        assumeTrue(InstrumentationRegistry.getArguments().getString("keepAliveReview") == "true")
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        var account: Account? = null
        var oldKeepAlive = false
        core { sdk ->
            check(sdk.accountList.isEmpty()); oldKeepAlive = corePreferences.keepServiceAlive
            val params = sdk.createAccountParams().apply {
                identityAddress = Factory.instance().createAddress("sip:review@fixture.example.invalid")
                serverAddress = Factory.instance().createAddress("sip:fixture.example.invalid")
                isRegisterEnabled = false; pushNotificationAllowed = false
            }
            account = sdk.createAccount(params); sdk.addAccount(account); sdk.defaultAccount = account
            corePreferences.keepServiceAlive = false; coreContext.stopKeepAliveService()
        }
        try {
            ActivityScenario.launch<MainActivity>(Intent(context, MainActivity::class.java)).use { scenario ->
                SystemClock.sleep(1500)
                scenario.onActivity { activity ->
                    activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    val host = activity.supportFragmentManager.findFragmentById(R.id.main_nav_container) as NavHostFragment
                    host.navController.navigate(R.id.settingsAdvancedFragment)
                }
                SystemClock.sleep(1500)
                val manager = context.getSystemService(NotificationManager::class.java)

                fun toggle(expected: Boolean) {
                    scenario.onActivity { activity ->
                        val button = activity.findViewById<CompoundButton>(R.id.keep_alive_service_switch)
                        assertNotNull(button); assertEquals(!expected, button.isChecked); assertTrue(button.performClick())
                    }
                    await { manager.activeNotifications.any { it.id == 5 && it.tag == null } == expected }
                }
                SystemClock.sleep(5000)
                toggle(true)
                SystemClock.sleep(5000)
                instrumentation.uiAutomation.executeShellCommand("cmd statusbar expand-notifications").close()
                SystemClock.sleep(6000)
                instrumentation.uiAutomation.executeShellCommand("cmd statusbar collapse").close()
                SystemClock.sleep(3000)
                toggle(false)
                SystemClock.sleep(5000)
            }
        } finally {
            core { sdk ->
                account?.let { sdk.removeAccount(it) }
                corePreferences.keepServiceAlive = oldKeepAlive
                if (oldKeepAlive) coreContext.startKeepAliveService() else coreContext.stopKeepAliveService()
            }
        }
    }
}
