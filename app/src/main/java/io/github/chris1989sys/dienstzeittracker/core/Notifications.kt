package io.github.chris1989sys.dienstzeittracker.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.friends.Cloud
import io.github.chris1989sys.dienstzeittracker.friends.FriendsPrefs
import io.github.chris1989sys.dienstzeittracker.receiver.NotificationActionReceiver
import io.github.chris1989sys.dienstzeittracker.ui.CarBar
import io.github.chris1989sys.dienstzeittracker.ui.CountsActivity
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
    private const val ID_ENDED = 5
    private const val ID_SECOND_BREAK = 6
    private const val ID_EC_CLOSE = 7
    private const val ID_AUTO_START = 8

    /** So lange bleibt "Dienst beendet – Rückgängig" nach einem Dienstende aus der Benachrichtigung stehen. */
    private const val ENDED_TIMEOUT_MS = 2 * 60_000L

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

    /**
     * Dauerbenachrichtigung des Hintergrund-Dienstes: Fortschritt in Prozent, Balken mit Auto,
     * dazu (aufgeklappt) die Knöpfe "Panne +1" links und "Dienstende" rechts – ohne die App
     * öffnen zu müssen. Ist man für Freunde unsichtbar, steht dazwischen "Sichtbar".
     */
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
        val overtime = ShiftMath.isOvertime(elapsed)
        val title = if (overtime) {
            context.getString(R.string.notif_ongoing_title_over, percent)
        } else {
            context.getString(R.string.notif_ongoing_title, percent)
        }
        val startTime = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(shift.startMillis))
        val text = context.getString(
            R.string.notif_ongoing_text,
            startTime,
            ShiftMath.formatDuration(elapsed),
            shift.pannen,
        )

        // Der Balken mit dem Auto wird als Bild gezeichnet. So ist das Auto auf jeder
        // Android-Version zu sehen – auch in der zugeklappten Benachrichtigung.
        val fraction = ShiftMath.barFraction(elapsed)
        val collapsedTitle = context.getString(R.string.notif_ongoing_title_collapsed, percent, shift.pannen)
        val collapsed = carBarView(context, R.layout.notification_shift, collapsedTitle, null, fraction, overtime, barHeightDp = 22)
        val expanded = carBarView(context, R.layout.notification_shift_big, title, text, fraction, overtime, barHeightDp = 38)

        // Die Knöpfe liegen in der eigenen Ansicht statt in Androids Knopfzeile, weil Android
        // seine Knöpfe immer direkt nebeneinander setzt: "Panne +1" links, "Dienstende" rechts.
        if (CategoryPrefs.current(context).detailMode(Area.PANNEN)) {
            // Mit Unterkategorien öffnet der Knopf die Aufschlüsselung – dort wird die Panne
            // gleich der richtigen Unterkategorie zugeordnet.
            expanded.setTextViewText(R.id.notif_btn_panne, context.getString(R.string.notif_action_panne_detail))
            expanded.setOnClickPendingIntent(R.id.notif_btn_panne, countsIntent(context))
        } else {
            expanded.setOnClickPendingIntent(
                R.id.notif_btn_panne,
                actionIntent(context, NotificationActionReceiver.ACTION_ADD_PANNE, 201),
            )
        }
        expanded.setOnClickPendingIntent(
            R.id.notif_btn_end,
            actionIntent(context, NotificationActionReceiver.ACTION_END_SHIFT, 202),
        )
        if (hiddenFromFriends(context)) {
            // Drei Knöpfe: die äußeren etwas schmaler, damit "Sichtbar" in die Mitte passt.
            expanded.setViewVisibility(R.id.notif_btn_visible, View.VISIBLE)
            expanded.setOnClickPendingIntent(
                R.id.notif_btn_visible,
                actionIntent(context, NotificationActionReceiver.ACTION_SHOW_TO_FRIENDS, 204),
            )
            val dp = context.resources.displayMetrics.density
            val side = (12 * dp).toInt()
            expanded.setInt(R.id.notif_btn_panne, "setMinWidth", (96 * dp).toInt())
            expanded.setViewPadding(R.id.notif_btn_panne, side, 0, side, 0)
            expanded.setViewPadding(R.id.notif_btn_end, side, 0, side, 0)
        }

        return builder
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(collapsed)
            .setCustomBigContentView(expanded)
            .build()
    }

    /** Angemeldet, Freunde eingerichtet, aber "Für Freunde sichtbar" aus. */
    private fun hiddenFromFriends(context: Context): Boolean = friendsVisible(context) == false

    /** "Für Freunde sichtbar" – oder null, wenn Freunde nicht eingerichtet sind. */
    private fun friendsVisible(context: Context): Boolean? = try {
        val prefs = FriendsPrefs(context)
        if (prefs.registered && Cloud.uid != null) prefs.visible else null
    } catch (e: Exception) {
        null // darf die Benachrichtigung nie verhindern
    }

    /**
     * Nach dem automatischen Dienstbeginn (Bluetooth): Dienstbeginn, Sichtbarkeit für Freunde und
     * je ein Knopf für vorherige volle Stunde, jetzt und nächste volle Stunde.
     */
    fun showAutoStarted(context: Context, start: Long, choices: List<Long>) {
        val clock = SimpleDateFormat("HH:mm", Locale.GERMANY)
        var text = context.getString(R.string.notif_autostart_text, clock.format(Date(start)))
        friendsVisible(context)?.let {
            text += " · " + context.getString(if (it) R.string.notif_autostart_visible else R.string.notif_autostart_hidden)
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_HINTS)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setColor(ContextCompat.getColor(context, R.color.brand_yellow))
            .setContentTitle(context.getString(R.string.notif_autostart_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
        choices.forEachIndexed { index, time ->
            val intent = Intent(context, NotificationActionReceiver::class.java)
                .setAction(NotificationActionReceiver.ACTION_SET_START)
                .putExtra(NotificationActionReceiver.EXTRA_START, time)
            val pending = PendingIntent.getBroadcast(
                context,
                210 + index,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, clock.format(Date(time)), pending)
        }
        post(context, ID_AUTO_START, builder.build())
    }

    fun cancelAutoStarted(context: Context) = NotificationManagerCompat.from(context).cancel(ID_AUTO_START)

    fun showHalf(context: Context) =
        showHint(context, ID_HALF, context.getString(R.string.notif_half_title), context.getString(R.string.notif_half_text))

    fun showLastHour(context: Context) =
        showHint(context, ID_LAST_HOUR, context.getString(R.string.notif_last_hour_title), context.getString(R.string.notif_last_hour_text))

    /** 8:45 Stunden nach Dienstbeginn: Wer länger als 9 Stunden arbeitet, braucht 45 statt 30 Minuten Pause. */
    fun showSecondBreak(context: Context) =
        showHint(
            context,
            ID_SECOND_BREAK,
            context.getString(R.string.notif_second_break_title),
            context.getString(R.string.notif_second_break_text),
        )

    /** 7:30 Stunden nach Dienstbeginn, wenn eine Batterie verkauft wurde: Tagesabschluss am EC-Gerät. */
    fun showEcClose(context: Context, batterien: Int) =
        showHint(
            context,
            ID_EC_CLOSE,
            context.getString(R.string.notif_ec_close_title),
            context.resources.getQuantityString(R.plurals.notif_ec_close_text, batterien, batterien),
        )

    fun showAutoEnded(context: Context) =
        showHint(context, ID_AUTO_END, context.getString(R.string.notif_auto_end_title), context.getString(R.string.notif_auto_end_text))

    /**
     * Nach "Dienstende" aus der Benachrichtigung: stille Bestätigung mit "Rückgängig", falls man
     * sich vertippt hat (entspricht der Rückgängig-Leiste in der App). Verschwindet von selbst.
     */
    fun showEnded(context: Context, shift: Shift) {
        val duration = ShiftMath.formatDuration((shift.endMillis ?: shift.startMillis) - shift.startMillis)
        val text = context.getString(R.string.notif_ended_text, duration, shift.pannen)
        val undo = Intent(context, NotificationActionReceiver::class.java)
            .setAction(NotificationActionReceiver.ACTION_UNDO_END)
            .putExtra(NotificationActionReceiver.EXTRA_SHIFT_ID, shift.id)
        val notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setColor(ContextCompat.getColor(context, R.color.brand_yellow))
            .setContentTitle(context.getString(R.string.notif_ended_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setTimeoutAfter(ENDED_TIMEOUT_MS)
            .setContentIntent(openApp(context))
            .addAction(
                0,
                context.getString(R.string.undo),
                PendingIntent.getBroadcast(
                    context,
                    203,
                    undo,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        post(context, ID_ENDED, notification)
    }

    /** Alte Hinweise entfernen (bei Dienstbeginn und Dienstende von Hand). */
    fun cancelMilestones(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.cancel(ID_HALF)
        manager.cancel(ID_LAST_HOUR)
        manager.cancel(ID_SECOND_BREAK)
    }

    fun cancelAutoEnded(context: Context) = NotificationManagerCompat.from(context).cancel(ID_AUTO_END)

    fun cancelEnded(context: Context) = NotificationManagerCompat.from(context).cancel(ID_ENDED)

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
        post(context, id, notification)
    }

    private fun post(context: Context, id: Int, notification: Notification) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // Berechtigung wurde in genau diesem Moment entzogen – dann eben keine Meldung.
        }
    }

    /** Eigene Ansicht der Dauerbenachrichtigung mit gezeichnetem Balken samt Auto. */
    private fun carBarView(
        context: Context,
        layoutId: Int,
        title: String,
        text: String?,
        fraction: Float,
        overtime: Boolean,
        barHeightDp: Int,
    ): RemoteViews {
        val metrics = context.resources.displayMetrics
        // Ungefähre Breite des Inhalts einer Benachrichtigung (ab Android 12 ist er neben dem
        // App-Symbol eingerückt). Das Bild wird unverzerrt eingepasst, falls es nicht genau stimmt.
        val marginDp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 104 else 48
        val width = (minOf(metrics.widthPixels, metrics.heightPixels) - marginDp * metrics.density).toInt().coerceIn(240, 1400)
        val height = (barHeightDp * metrics.density).toInt().coerceAtLeast(24)
        return RemoteViews(context.packageName, layoutId).apply {
            setTextViewText(R.id.notif_title, title)
            if (text != null) setTextViewText(R.id.notif_text, text)
            setImageViewBitmap(R.id.notif_bar, CarBar.bitmap(context, width, height, fraction, overtime))
        }
    }

    private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /** Aufschlüsselung der Pannen des laufenden Dienstes – mit der Startseite dahinter. */
    private fun countsIntent(context: Context): PendingIntent =
        TaskStackBuilder.create(context)
            .addNextIntentWithParentStack(CountsActivity.intent(context, Area.PANNEN))
            .getPendingIntent(205, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)!!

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
