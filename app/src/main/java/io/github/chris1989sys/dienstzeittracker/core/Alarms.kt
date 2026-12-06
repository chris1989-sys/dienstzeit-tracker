package io.github.chris1989sys.dienstzeittracker.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import io.github.chris1989sys.dienstzeittracker.receiver.AlarmReceiver

/**
 * System-Wecker für die festen Zeitpunkte einer Schicht: 50 %, 420 Minuten, zweite Pause
 * (8:45 Stunden), automatisches Dienstende (10:45 Stunden nach Beginn) und Tagesabschluss am
 * EC-Gerät (7:45 Stunden; zeigt nur etwas, wenn eine Batterie verkauft wurde).
 * Sie feuern auch bei gesperrtem Display und im Stromsparmodus und sind das Sicherheitsnetz,
 * falls der Hintergrund-Dienst gerade schläft.
 */
object Alarms {

    private val offsetsMs = longArrayOf(
        ShiftMath.HALF_MS,
        ShiftMath.LAST_HOUR_MS,
        ShiftMath.SECOND_BREAK_MS,
        ShiftMath.AUTO_END_MS,
        ShiftMath.EC_CLOSE_MS, // hinten angehängt: die Nummern der übrigen Wecker bleiben gleich
    )

    fun schedule(context: Context, startMillis: Long) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        offsetsMs.forEachIndexed { index, offset ->
            val pending = pendingIntent(context, index)
            val at = startMillis + offset
            if (at <= now) {
                alarmManager.cancel(pending)
            } else {
                set(alarmManager, at + 1_000L, pending)
            }
        }
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        offsetsMs.indices.forEach { alarmManager.cancel(pendingIntent(context, it)) }
    }

    private fun set(alarmManager: AlarmManager, at: Long, pending: PendingIntent) {
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        try {
            if (exactAllowed) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    private fun pendingIntent(context: Context, index: Int): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_TICK)
        return PendingIntent.getBroadcast(
            context,
            100 + index,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
