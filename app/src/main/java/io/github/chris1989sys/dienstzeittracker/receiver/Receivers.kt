package io.github.chris1989sys.dienstzeittracker.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.bluetooth.BluetoothDevice
import android.os.Build
import io.github.chris1989sys.dienstzeittracker.core.Alarms
import io.github.chris1989sys.dienstzeittracker.core.AutoStart
import io.github.chris1989sys.dienstzeittracker.core.Notifications
import io.github.chris1989sys.dienstzeittracker.friends.FriendsPrefs
import io.github.chris1989sys.dienstzeittracker.friends.PresenceSync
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

/** Wird von den System-Weckern ausgelöst (50 %, 420 Minuten, zweite Pause, automatisches Dienstende). */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TICK) resumeShift(context)
    }

    companion object {
        const val ACTION_TICK = "io.github.chris1989sys.dienstzeittracker.action.TICK"
    }
}

/**
 * Knöpfe der Dauerbenachrichtigung: "Panne +1", "Dienstende" und "Sichtbar" (für Freunde) wirken
 * genau wie in der App, ohne dass sie geöffnet werden muss. Dazu "Rückgängig" nach einem Dienstende.
 */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val repository = app.shiftRepository
                when (intent.action) {
                    // Der Dienst beobachtet die Datenbank und zeigt den neuen Stand sofort an.
                    ACTION_ADD_PANNE -> repository.changePannen(+1)
                    ACTION_END_SHIFT -> repository.endShift()?.let { Notifications.showEnded(app, it) }
                    // Wie der Schalter "Für Freunde sichtbar"; die Benachrichtigung zeichnet sofort neu.
                    ACTION_SHOW_TO_FRIENDS -> {
                        FriendsPrefs(app).visible = true
                        PresenceSync.request(app)
                    }
                    // Knöpfe nach dem automatischen Dienstbeginn: Uhrzeit übernehmen
                    ACTION_SET_START -> {
                        val time = intent.getLongExtra(EXTRA_START, -1L)
                        if (time > 0 && repository.correctStart(time) == null) Notifications.cancelAutoStarted(app)
                    }
                    ACTION_UNDO_END -> {
                        val id = intent.getLongExtra(EXTRA_SHIFT_ID, -1L)
                        if (id > 0) repository.undoEnd(id)
                        Notifications.cancelEnded(app)
                    }
                }
            } catch (e: Exception) {
                Log.w("Receivers", "Aktion aus der Benachrichtigung fehlgeschlagen", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_ADD_PANNE = "io.github.chris1989sys.dienstzeittracker.action.ADD_PANNE"
        const val ACTION_END_SHIFT = "io.github.chris1989sys.dienstzeittracker.action.END_SHIFT"
        const val ACTION_UNDO_END = "io.github.chris1989sys.dienstzeittracker.action.UNDO_END"
        const val ACTION_SHOW_TO_FRIENDS = "io.github.chris1989sys.dienstzeittracker.action.SHOW_TO_FRIENDS"
        const val EXTRA_SHIFT_ID = "shift_id"
        const val ACTION_SET_START = "io.github.chris1989sys.dienstzeittracker.action.SET_START"
        const val EXTRA_START = "start"
    }
}

/**
 * Bluetooth-Verbindung aufgebaut: Ist es das in den Einstellungen gewählte Gerät, beginnt der
 * Dienst automatisch (siehe AutoStart). Android schickt die Meldung nur mit der Erlaubnis
 * "Geräte in der Nähe" – die fragt die Einstellungsseite bei der Auswahl des Geräts ab.
 */
class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
        val address = try {
            device?.address
        } catch (e: SecurityException) {
            null
        }
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.Default).launch {
            try {
                AutoStart.onConnected(app, address)
            } catch (e: Exception) {
                Log.w("Receivers", "Automatischer Dienstbeginn fehlgeschlagen", e)
            } finally {
                pending.finish()
            }
        }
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
