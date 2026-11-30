package io.github.chris1989sys.dienstzeittracker.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.chris1989sys.dienstzeittracker.core.Alarms
import io.github.chris1989sys.dienstzeittracker.service.ShiftService
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Nach einem Neustart des Handys (oder nach einem App-Update) eine als "aktiv" gespeicherte
 * Schicht fortsetzen: Dienst wieder starten und Wecker neu stellen.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> resumeShift(context)
        }
    }
}

/** Wird von den System-Weckern bei 50 %, 420 Minuten und 10 Stunden ausgelöst. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TICK) resumeShift(context)
    }

    companion object {
        const val ACTION_TICK = "io.github.chris1989sys.dienstzeittracker.action.TICK"
    }
}

private fun BroadcastReceiver.resumeShift(context: Context) {
    val pending = goAsync()
    val app = context.applicationContext
    CoroutineScope(Dispatchers.Default).launch {
        try {
            // Erst prüfen (Hinweise / automatisches Ende), dann – falls die Schicht noch läuft –
            // Wecker neu stellen und den Dienst wieder starten.
            val shift = app.shiftRepository.tick()
            if (shift != null) {
                Alarms.schedule(app, shift.startMillis)
                ShiftService.start(app)
            }
        } catch (e: Exception) {
            Log.w("Receivers", "Fortsetzen der Schicht fehlgeschlagen", e)
        } finally {
            pending.finish()
        }
    }
}
