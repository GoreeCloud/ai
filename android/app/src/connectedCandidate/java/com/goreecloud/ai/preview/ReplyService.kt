package com.goreecloud.ai.preview

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder

/**
 * Keeps the app awake only while one reply is being written after the person leaves. Android's short
 * service type limits this to about three minutes. Notifications never contain a message, reply or title.
 */
class ReplyService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires the notification first, even when the person has already come back.
        val notification = working(this)
        if (Build.VERSION.SDK_INT >= 34) startForeground(WORKING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        else startForeground(WORKING, notification)
        running = this
        if (intent?.action == STOP) intent.data?.schemeSpecificPart.let { which -> if (which == null) stopAll(true) else writing[which.removePrefix(":")]?.stop?.invoke(true) }
        if (writing.isEmpty()) finish()
        return START_NOT_STICKY
    }

    // Android's own time limit for this kind of work.
    override fun onTimeout(startId: Int) { stopAll(false); finish() }

    override fun onTaskRemoved(rootIntent: Intent?) { stopAll(true); finish() }

    override fun onDestroy() {
        if (running === this) running = null
        super.onDestroy()
    }

    private fun finish() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        private const val STOP = "com.goreecloud.ai.preview.STOP_REPLY"
        private const val WORKING = 1
        private const val READY = 2
        private const val TASK = 3
        const val CHAT = "chat"
        const val DRAFT = "draft"
        const val PROJECT = "project"
        const val TASKS = "tasks"
        private var running: ReplyService? = null
        // [stop] gets true when the person asked, false when Android ran out of time.
        private class Writing(val since: Long, val stop: (Boolean) -> Unit)
        /** By account. An answer goes on when the person changes to another account meanwhile. */
        private val writing = LinkedHashMap<String, Writing>()
        private fun stopAll(byPerson: Boolean) = writing.values.toList().forEach { it.stop(byPerson) }

        /** False when Android refuses, so the caller stops the reply instead of leaving it unattended. */
        fun begin(context: Context, elapsedMillis: Long, onStop: (Boolean) -> Unit): Boolean {
            val account = AccountSpace.id(context)
            writing[account] = Writing(System.currentTimeMillis() - elapsedMillis, onStop)
            return try {
                context.startForegroundService(Intent(context, ReplyService::class.java))
                true
            } catch (_: RuntimeException) { writing -= account; false }
        }

        /** Safe at any moment, including before Android has delivered the start. */
        fun end(context: Context) {
            writing -= AccountSpace.id(context)
            if (writing.isEmpty()) running?.finish()
        }

        /** For the widget. Does what Stop on the notification does. */
        fun stopping(context: Context): PendingIntent = PendingIntent.getService(context, WORKING, Intent(context, ReplyService::class.java).setAction(STOP)
            .setData(android.net.Uri.fromParts("account", ":" + AccountSpace.id(context), null)), PendingIntent.FLAG_IMMUTABLE)

        fun clearReady(context: Context) = manager(context).cancel(AccountSpace.id(context), READY)

        /** Opens the app in the account that this notification is about. */
        private fun screen(context: Context, about: String) = Intent(context, ConnectedChatActivity::class.java).setData(android.net.Uri.fromParts("task", AccountSpace.id(context) + ":" + about, null))
            .putExtra(Accounts.ACCOUNT, AccountSpace.id(context)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        fun ready(context: Context, finished: Boolean, chat: String?) {
            val open = PendingIntent.getActivity(context, READY, screen(context, "ready").putExtra(CHAT, chat),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager(context).notify(AccountSpace.id(context), READY, base(context, "ready")
                .setContentTitle(if (finished) "Reply ready" else "The reply did not finish")
                .setContentText(if (finished) "Tap to read it." else "Tap to see why.")
                .setContentIntent(open).setAutoCancel(true).build())
        }

        /** A tool needs an answer. Which tool and what for stays inside the app. */
        fun asking(context: Context, chat: String?) {
            val open = PendingIntent.getActivity(context, READY, screen(context, "ready").putExtra(CHAT, chat),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager(context).notify(AccountSpace.id(context), READY, base(context, "ready").setContentTitle("Your answer is needed")
                .setContentText("A tool wants to do something. Tap to decide.").setContentIntent(open).setAutoCancel(true).build())
        }

        /** A scheduled question is through. Which one, and what it says, stays inside the app. */
        fun told(context: Context, task: String, answered: Boolean, chat: String?) {
            val open = PendingIntent.getActivity(context, TASK, screen(context, task).putExtra(CHAT, chat).putExtra(TASKS, chat == null), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager(context).notify(task, TASK, base(context, "tasks").setContentTitle(if (answered) "A scheduled answer is ready" else "A scheduled task was not finished")
                .setContentText(if (answered) "Tap to read it." else "Tap to see why.").setContentIntent(open).setAutoCancel(true).build())
        }

        private fun working(context: Context): Notification {
            val open = PendingIntent.getActivity(context, WORKING, Intent(context, ConnectedChatActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(context, WORKING, Intent(context, ReplyService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
            val builder = base(context, "working").setContentTitle("Writing a reply").setContentIntent(open).setOngoing(true)
                .setWhen(writing.values.minOfOrNull { it.since } ?: System.currentTimeMillis()).setShowWhen(true).setUsesChronometer(true)
                .addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.gcai_glyph_stop), "Stop", stop).build())
            if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            return builder.build()
        }

        private fun base(context: Context, channel: String): Notification.Builder {
            manager(context).createNotificationChannels(listOf(
                NotificationChannel("working", "Reply in progress", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel("ready", "Reply finished", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel("tasks", "Scheduled answers", NotificationManager.IMPORTANCE_DEFAULT)))
            return Notification.Builder(context, channel).setSmallIcon(R.drawable.gcai_notification).setColor(0xFF0E5C40.toInt())
                .setVisibility(Notification.VISIBILITY_PUBLIC)
        }

        fun manager(context: Context): NotificationManager = context.getSystemService(NotificationManager::class.java)
    }
}
