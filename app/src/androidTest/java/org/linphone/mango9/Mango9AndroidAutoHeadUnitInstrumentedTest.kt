// Copyright (c) 2026 Mango9. SPDX-License-Identifier: GPL-3.0-or-later
package org.linphone.mango9

import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in DHU fixture. Uses the production notification builder and actions, never real recipients. */
@RunWith(AndroidJUnit4::class)
class Mango9AndroidAutoHeadUnitInstrumentedTest {
    @Test fun syntheticMessagesForHeadUnitInspection() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("headUnitReview") == "true")
        val context = instrumentation.targetContext
        assertTrue("Use only the isolated debug app", context.packageName.endsWith(".debug"))
        val sessions = Mango9SessionStore(context) { }
        assertTrue("The fixture must not replace a real account", sessions.captureLogins().isEmpty())
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = context.getString(org.linphone.R.string.notification_channel_chat_id)
        manager.createNotificationChannel(NotificationChannel(channel, "Synthetic car messages", NotificationManager.IMPORTANCE_HIGH))
        val stop = File(context.filesDir, "head-unit-stop")
        val events = File(context.filesDir, "head-unit-events.txt")
        stop.delete()
        events.writeText("Synthetic fixture only. Backend deliberately unavailable; no real messages are sent.\n")
        val session = Mango9Session(
            "head-unit-fixture", "https://crm.example.invalid", "https://crm.example.invalid/api/v2",
            "fixture-user", "fixture-tenant", "agent", "fixture@example.invalid", "Fixture", "fixture-access", "fixture-refresh",
            "https://chat.example.invalid/api", "wss://chat.example.invalid/socket", 1_900_000_000,
            "sip:head-unit-fixture@crm.example.invalid"
        )
        sessions.save(session, persist = false)
        sessions.activate(session.sipIdentity)

        fun publish(target: Mango9MessagePushTarget, text: String, id: Int = 3900) {
            val push = sessions.bindNotification(
                Mango9MessagePush(target, session.sipIdentity, session.crmId, previewBody = text),
                sessions.captureLogin(session.sipIdentity!!)!!
            )!!
            val notification = Mango9MessagePushCoordinator.buildNotification(context, push, id)
            Mango9MessageNotifications.publish(context, push.notificationLogin!!, id, notification)
            val deadline = SystemClock.elapsedRealtime() + 10_000
            while (manager.activeNotifications.none {
                it.tag == Mango9MessageNotifications.tag(push.notificationLogin!!, notification) &&
                    it.notification.extras.getString(Mango9MessageNotifications.INSTANCE_KEY) == notification.extras.getString(Mango9MessageNotifications.INSTANCE_KEY)
            } && SystemClock.elapsedRealtime() < deadline
            ) SystemClock.sleep(50)
            assertTrue(
                "Synthetic notification must reach Android before the next inspection",
                manager.activeNotifications.any {
                it.tag == Mango9MessageNotifications.tag(push.notificationLogin!!, notification)
            }
            )
        }
        try {
            publish(Mango9MessagePushTarget.Sms("12025550123", "Car Test Alice"), "First synthetic car test message.")
            publish(Mango9MessagePushTarget.Sms("12025550123", "Car Test Alice"), "Second synthetic car test message.")
            publish(Mango9MessagePushTarget.Sms("12025550124", "Car Test Bob"), "Separate synthetic conversation.")
            publish(Mango9MessagePushTarget.Chat(12, "Car Test Team", "12"), "Synthetic team message.")
            publish(Mango9MessagePushTarget.Lead(1), "Phone-only synthetic CRM notice.", 3901)
            val messages = manager.activeNotifications.filter {
                it.notification.extras.getString(Mango9MessageNotifications.CONVERSATION) != null
            }
            assertEquals(3, messages.size)
            assertEquals(
                2,
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(
                messages.single {
                    it.notification.extras.getString(Mango9MessageNotifications.CONVERSATION) == "sms:12025550123"
                }.notification
            )!!.messages.size
            )
            events.appendText("READY: 3 distinct conversations, 2 grouped Alice messages, 1 phone-only notice.\n")
            var previous = ""
            val deadline = SystemClock.elapsedRealtime() + 900_000
            while (!stop.exists() && SystemClock.elapsedRealtime() < deadline) {
                val state = manager.activeNotifications.filter { it.tag?.startsWith("mango9.message.") == true }.map {
                    val e = it.notification.extras
                    "${e.getString(Mango9MessageNotifications.CONVERSATION)} | ${e.getCharSequence(android.app.Notification.EXTRA_SUB_TEXT)} | actions=${it.notification.actions?.size ?: 0}"
                }.sorted().joinToString("\n")
                if (state != previous) { events.appendText("${SystemClock.elapsedRealtime()}: $state\n"); previous = state }
                SystemClock.sleep(250)
            }
        } finally {
            sessions.remove(session.sipIdentity!!)
            stop.delete()
            events.appendText("CLEANED: fixture login and notifications removed.\n")
        }
    }
}
