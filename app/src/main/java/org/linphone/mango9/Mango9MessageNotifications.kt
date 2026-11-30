// Copyright (c) 2026 Mango9. SPDX-License-Identifier: GPL-3.0-or-later
package org.linphone.mango9

import android.app.NotificationManager
import android.content.Context
import android.app.Notification
import android.os.Bundle
import java.util.UUID

/** Separate from SDK call notifications, including across Core/process restart. */
internal object Mango9MessageNotifications {
    internal const val INSTANCE_KEY = "mango9.notification_instance"
    private val published = LinkedHashMap<Pair<String, Int>, String>()

    fun tag(login: String) = "mango9.message.$login"

    internal const val CONVERSATION = "mango9.notification_conversation"

    fun tag(login: String, notification: Notification): String = notification.extras.getString(CONVERSATION)
        ?.let { "${tag(login)}.$it" } ?: tag(login)

    @Synchronized fun isCurrent(login: String, id: Int, notification: Notification): Boolean =
        (published[tag(login, notification) to id] ?: notification.extras.getString(INSTANCE_KEY)) == notification.extras.getString(INSTANCE_KEY)

    fun current(context: Context, login: String, id: Int, conversation: String): Notification? =
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .firstOrNull { it.tag == "${tag(login)}.$conversation" && it.id == id }?.notification

    fun instanceExtras() = Bundle().apply { putString(INSTANCE_KEY, UUID.randomUUID().toString()) }

    @Synchronized fun publish(context: Context, login: String, id: Int, notification: Notification) {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val instance = requireNotNull(notification.extras.getString(INSTANCE_KEY))
        val notificationTag = tag(login, notification)
        context.getSystemService(NotificationManager::class.java).notify(notificationTag, id, notification)
        published[notificationTag to id] = instance
        // Fence queued updates synchronously; after a restart, callers also verify the active system notification.
        while (published.size > 256) published.remove(published.keys.first())
    }

    /** Caller serializes this check/cancel with publication through withNotificationLogin. */
    @Synchronized fun cancelIfUnchanged(context: Context, login: String, id: Int, sent: Notification) {
        val expected = sent.extras.getString(INSTANCE_KEY) ?: return
        // NotificationManager publication is queued: activeNotifications alone can still return
        // the OLD notice immediately after a new one was enqueued. Check our synchronous ledger.
        val notificationTag = tag(login, sent)
        if (published.containsKey(notificationTag to id) && published[notificationTag to id] != expected) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val current = manager.activeNotifications.firstOrNull { it.tag == notificationTag && it.id == id }
        if (current?.notification?.extras?.getString(INSTANCE_KEY) == expected) manager.cancel(notificationTag, id)
        published.remove(notificationTag to id)
    }

    @Synchronized fun cancelLogin(context: Context, login: String) {
        fun owned(value: String?) = value == tag(login) || value?.startsWith("${tag(login)}.") == true
        val queued = published.keys.filter { owned(it.first) }
        published.keys.removeAll { owned(it.first) }
        val manager = context.getSystemService(NotificationManager::class.java)
        runCatching {
            val active = manager.activeNotifications.filter { owned(it.tag) }.map { it.tag to it.id }
            (queued + active).distinct().forEach { (tag, id) -> manager.cancel(tag, id) }
        }
    }
}
