// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.concat.editor.MainActivity
import app.concat.editor.R
import app.concat.editor.concat

/**
 * Keeps Corte awake while the door for AI agents is open. Android freezes
 * an app in the background within seconds, and a frozen app answers no one:
 * an agent in Termux, with Corte behind it, would wait forever. A service in
 * the foreground is never frozen. Its notification says the door is open and
 * closes it.
 */
class AgentService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) {
            if (concat.linux.busy) concat.linux.cancel() else concat.agents.set(false)
            return START_NOT_STICKY
        }
        channel()
        val notification = notification()
        when {
            Build.VERSION.SDK_INT >= 34 ->
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else -> startForeground(ID, notification)
        }
        if (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            NotificationManagerCompat.from(this).notify(ID, notification)
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val close = PendingIntent.getService(
            this, 1,
            Intent(this, AgentService::class.java).setAction(ACTION_CLOSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val installing = concat.linux.busy
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle(getString(if (installing) R.string.phoneAgents_installNotice else R.string.phoneAgent_notice))
            .setContentText(getString(if (installing) R.string.phoneAgents_installNoticeText else R.string.phoneAgent_noticeText))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(if (installing) R.string.common_cancel else R.string.phoneAgent_close), close)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun channel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.phoneAgent_title), NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    companion object {
        private const val CHANNEL = "agents"
        private const val ID = 4732
        private const val ACTION_CLOSE = "app.concat.editor.agent.CLOSE"

        fun start(context: Context) = runCatching {
            ContextCompat.startForegroundService(context, Intent(context, AgentService::class.java))
        }

        fun stop(context: Context) = runCatching {
            context.stopService(Intent(context, AgentService::class.java))
        }
    }
}
