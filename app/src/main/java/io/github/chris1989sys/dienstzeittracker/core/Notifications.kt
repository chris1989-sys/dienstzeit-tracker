package io.github.chris1989sys.dienstzeittracker.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Alle Benachrichtigungen der App. Sie entstehen lokal, ohne Server oder Internet. */
object Notifications {

    private const val CHANNEL_PROGRESS = "dienst_laeuft"
    private const val CHANNEL_HINTS = "hinweise"

    const val ID_ONGOING = 1
    private const val ID_HALF = 2
    private const val ID_LAST_HOUR = 3
    private const val ID_AUTO_END = 4

    fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val progress = NotificationChannel(
            CHANNEL_PROGRESS,
            context.getString(R.string.channel_progress_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.channel_progress_desc)
            setShowBadge(false)
        }
        val hints = NotificationChannel(
            CHANNEL_HINTS,
            context.getString(R.string.channel_hints_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.channel_hints_desc)
            enableVibration(true)
        }
        manager.createNotificationChannels(listOf(progress, hints))
    }

    /** Dauerbenachrichtigung des Hintergrund-Dienstes mit dem aktuellen Fortschritt in Prozent. */
    fun ongoing(context: Context, shift: Shift?, now: Long = System.currentTimeMillis()): Notification {
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setColor(ContextCompat.getColor(context, R.color.brand_yellow))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp(context))

        if (shift == null) {
            return builder.setContentTitle(context.getString(R.string.notif_ongoing_title_plain)).build()
        }

        val elapsed = ShiftMath.elapsedMs(shift.startMillis, now)
        val percent = ShiftMath.percent(elapsed)
        val title = if (ShiftMath.isOvertime(elapsed)) {
            context.getString(R.string.notif_ongoing_title_over, percent)
        } else {
            context.getString(R.string.notif_ongoing_title, percent)
        }
        val startTime = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(shift.startMillis))
        val text = context.getString(R.string.notif_ongoing_text, startTime, ShiftMath.formatDuration(elapsed))
        return builder
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, percent.coerceAtMost(100), false)
            .build()
    }

    fun showHalf(context: Context) =
        showHint(context, ID_HALF, context.getString(R.string.notif_half_title), context.getString(R.string.notif_half_text))

    fun showLastHour(context: Context) =
        showHint(context, ID_LAST_HOUR, context.getString(R.string.notif_last_hour_title), context.getString(R.string.notif_last_hour_text))

    fun showAutoEnded(context: Context) =
        showHint(context, ID_AUTO_END, context.getString(R.string.notif_auto_end_title), context.getString(R.string.notif_auto_end_text))

    /** Alte Hinweise entfernen (bei Dienstbeginn und Dienstende von Hand). */
    fun cancelMilestones(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.cancel(ID_HALF)
        manager.cancel(ID_LAST_HOUR)
    }

    fun cancelAutoEnded(context: Context) = NotificationManagerCompat.from(context).cancel(ID_AUTO_END)

    fun areEnabled(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun showHint(context: Context, id: Int, title: String, text: String) {
        val notification = NotificationCompat.Builder(context, CHANNEL_HINTS)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setColor(ContextCompat.getColor(context, R.color.brand_yellow))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // Berechtigung wurde in genau diesem Moment entzogen – dann eben kein Hinweis.
        }
    }

    private fun openApp(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
