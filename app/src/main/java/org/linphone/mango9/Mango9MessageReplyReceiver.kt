/*
 * Copyright (c) 2026 Mango9.
 *
 * This file is part of the Mango9 Android client and is distributed under
 * the GNU General Public License version 3 or later.
 */
package org.linphone.mango9

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CancellationException
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.linphone.R
import org.linphone.core.tools.Log

internal object Mango9SmsNotificationReplyPolicy {
    fun text(value: CharSequence?): String? = value?.toString()?.trim()?.takeIf(String::isNotEmpty)

    fun canReply(activeIdentity: String?, pushedIdentity: String?): Boolean {
        val active = Mango9SessionStore.normalizedIdentity(activeIdentity)
        return active != null && active == Mango9SessionStore.normalizedIdentity(pushedIdentity)
    }
}

internal object Mango9MessageReplyAction {
    const val ACTION_REPLY = "com.mango9.phone.action.REPLY_MANGO9_SMS"
    const val ACTION_READ = "com.mango9.phone.action.READ_MANGO9_MESSAGE"
    const val EXTRA_INSTANCE = "com.mango9.phone.extra.MANGO9_NOTIFICATION_INSTANCE"
    const val EXTRA_NOTIFICATION_ID = "com.mango9.phone.extra.MANGO9_NOTIFICATION_ID"
    const val KEY_TEXT_REPLY = "mango9_sms_text_reply"

    fun conversation(push: Mango9MessagePush): String? = when (val target = push.target) {
        is Mango9MessagePushTarget.Sms -> target.phone.filter(Char::isDigit).takeIf { it.length in 3..20 }?.let { "sms:$it" }
        is Mango9MessagePushTarget.Chat -> target.roomId?.takeIf {
            it.toIntOrNull()?.let { id -> id > 0 } == true
        }?.let { "team:$it" }
        else -> null
    }

    private fun pending(context: Context, push: Mango9MessagePush, id: Int, instance: String, action: String): PendingIntent {
        val intent = Intent(context, Mango9MessageReplyReceiver::class.java).apply {
            this.action = action
            data = Uri.Builder().scheme("mango9-notification").authority("action")
                .appendPath(push.notificationLogin.orEmpty()).appendPath(conversation(push).orEmpty())
                .appendPath(instance).appendPath(action).build()
            putExtra(Mango9MessagePushCoordinator.EXTRA_PUSH, push.toJson())
            putExtra(EXTRA_NOTIFICATION_ID, id)
            putExtra(EXTRA_INSTANCE, instance)
        }
        return PendingIntent.getBroadcast(
            context, id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or
            if (action == ACTION_REPLY) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun markRead(context: Context, push: Mango9MessagePush, id: Int, instance: String): NotificationCompat.Action =
        NotificationCompat.Action.Builder(
            R.drawable.chat_teardrop_text,
            context.getString(R.string.notification_mark_message_as_read), pending(context, push, id, instance, ACTION_READ)
        )
            .setShowsUserInterface(false).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).build()

    fun create(
        context: Context,
        push: Mango9MessagePush,
        notificationId: Int,
        instance: String = java.util.UUID.randomUUID().toString(),
    ): NotificationCompat.Action {
        val pendingIntent = pending(context, push, notificationId, instance, ACTION_REPLY)
        val input = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel(context.getString(R.string.notification_reply_to_message))
            .build()
        return NotificationCompat.Action.Builder(
            R.drawable.paper_plane_right,
            context.getString(R.string.notification_reply_to_message),
            pendingIntent,
        )
            .addRemoteInput(input)
            .setAllowGeneratedReplies(true)
            .setShowsUserInterface(false)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .build()
    }

    fun replyText(intent: Intent): String? = Mango9SmsNotificationReplyPolicy.text(
        RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT_REPLY),
    )
}

class Mango9MessageReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val isRead = intent.action == Mango9MessageReplyAction.ACTION_READ
        if (!isRead && intent.action != Mango9MessageReplyAction.ACTION_REPLY) return
        val id = intent.getIntExtra(Mango9MessageReplyAction.EXTRA_NOTIFICATION_ID, -1)
        val instance = intent.getStringExtra(Mango9MessageReplyAction.EXTRA_INSTANCE) ?: return
        val push = Mango9MessagePush.fromJson(intent.getStringExtra(Mango9MessagePushCoordinator.EXTRA_PUSH)) ?: return
        val conversation = Mango9MessageReplyAction.conversation(push) ?: return
        val reply = Mango9MessageReplyAction.replyText(intent)
        if (id < 0 || (!isRead && reply == null)) return
        val appContext = context.applicationContext
        val sessions = Mango9SessionStore(appContext)
        val login = sessions.resolveNotificationLogin(push) ?: return
        val lease = sessions.captureSession()?.takeIf {
            it.session.sipIdentity == login.session.sipIdentity && it.loginGeneration == login.loginGeneration
        } ?: return
        if (Mango9MessagePushCoordinator.currentActionNotification(appContext, push, id, instance) == null) return
        val key = "${push.notificationLogin}:$conversation:$instance"
        synchronized(inFlight) { if (!inFlight.add(key)) return }
        val result = goAsync()
        scope.launch {
            fun finish() { synchronized(inFlight) { inFlight.remove(key) }; result.finish() }

            fun current() = sessions.resolveNotificationLogin(push) != null && sessions.currentSession(lease) != null &&
                Mango9SmsNotificationReplyPolicy.canReply(sessions.activeIdentity, push.sipIdentity)
            if (isRead) {
                try {
                    withTimeout(8_000) {
                        if (current() && Mango9ChatStore.get(appContext).readFromNotification(
                            conversation.substringBefore(':'), conversation.substringAfter(':'), lease,
                        )
                        ) {
                            Mango9MessagePushCoordinator.cancelActionNotification(appContext, push, id, instance)
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.e("$TAG Could not mark the notification as read; retaining it")
                } finally { finish() }
            } else {
                runMango9NotificationReply(
                finish = ::finish,
                publish = { state -> Mango9MessagePushCoordinator.updateSmsReplyNotification(appContext, push, id, state, instance) },
                onFailure = { Log.e("$TAG Failed to complete the notification reply") },
            ) {
                if (!current()) return@runMango9NotificationReply null
                Mango9MessagePushCoordinator.updateSmsReplyNotification(appContext, push, id, Mango9SmsReplyState.Sending, instance)
                val store = Mango9ChatStore.get(appContext)
                when (val target = push.target) {
                    is Mango9MessagePushTarget.Sms -> store.sendSmsFromNotification(target.phone, requireNotNull(reply), lease)
                    is Mango9MessagePushTarget.Chat -> store.sendTeamFromNotification(requireNotNull(target.roomId), requireNotNull(reply), lease)
                    else -> null
                }
            }
            }
        }
    }

    companion object {
        private const val TAG = "[Mango9 Message Action]"
        private val inFlight = mutableSetOf<String>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

internal enum class Mango9SmsReplyState {
    Sending,
    Sent,
    Failed,
    CheckDelivery,
}
