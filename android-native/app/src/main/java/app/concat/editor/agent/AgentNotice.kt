// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.agent

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.concat.editor.MainActivity
import app.concat.editor.R
import app.concat.editor.linux.Agent

/** Says that an agent is done, to a person who went to do something else meanwhile. */
object AgentNotice {
    private const val CHANNEL = "agent-done"
    private const val ID = 4733

    /** Whether a notification would be seen: before Android 13 nobody has to allow it. */
    fun allowed(context: Context) = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Corte is what is on screen; the door's service alone does not make it so. */
    private fun seen(): Boolean {
        val now = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(now)
        return now.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    fun tell(context: Context, agent: Agent, well: Boolean, words: String) {
        if (seen() || !allowed(context)) return
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.phoneNotice_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context, 2, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Its words as they are read, without the marks they are written with.
        val said = words.replace(Regex("[*`#]+"), "").trim()
        val text = if (well && said.isNotEmpty()) said else context.getString(if (well) R.string.phoneNotice_look else R.string.phoneNotice_trouble)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(context.getString(if (well) R.string.phoneNotice_done else R.string.phoneNotice_stopped, agent.title))
            .setContentText(text.lineSequence().first().take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(400)))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID, notification) }
        Log.i("corte-linux", "notice: ${agent.id}: ${if (well) "done" else "stopped"}")
    }

    /** Back in Corte: nothing left to say. */
    fun clear(context: Context) = NotificationManagerCompat.from(context).cancel(ID)
}
