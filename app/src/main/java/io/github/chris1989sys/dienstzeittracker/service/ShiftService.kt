package io.github.chris1989sys.dienstzeittracker.service

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.chris1989sys.dienstzeittracker.core.Notifications
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.friends.FriendsPrefs
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Vordergrund-Dienst mit Dauerbenachrichtigung. Er hält die App während einer Schicht am
 * Leben, zeigt den Fortschritt in Prozent und prüft laufend Hinweise und das automatische
 * Dienstende. Endet die Schicht (egal wodurch), beendet er sich selbst.
 */
class ShiftService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val refresh = MutableStateFlow(0)
    private var lastShift: Shift? = null
    private val power: PowerManager? by lazy { getSystemService(PowerManager::class.java) }

    /** Beim Einschalten des Displays sofort aktualisieren, statt bis zur nächsten Minute zu warten. */
    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refresh.value += 1
        }
    }

    override fun onCreate() {
        super.onCreate()
        goForeground(Notifications.ongoing(this, null))
        ContextCompat.registerReceiver(
            this,
            screenOnReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val repository = shiftRepository
        scope.launch {
            // Neu zeichnen auch, wenn sich "Für Freunde sichtbar" ändert (Knopf "Sichtbar").
            combine(repository.active, refresh, FriendsPrefs.changes) { shift, _, _ -> shift }.collectLatest { shift ->
                if (shift == null) {
                    lastShift = null
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collectLatest
                }
                while (true) {
                    // tick() zeigt fällige Hinweise und beendet die Schicht 10:45 Stunden nach Beginn.
                    val current = repository.tick() ?: break
                    lastShift = current
                    // Bei ausgeschaltetem Display sieht niemand den Balken – dann nicht jede Minute neu
                    // zeichnen (jedes Neuzeichnen weckt das System kurz). Beim Einschalten des Displays
                    // zeichnet screenOnReceiver sofort neu.
                    if (power?.isInteractive != false) updateNotification(Notifications.ongoing(this@ShiftService, current))
                    val elapsed = ShiftMath.elapsedMs(current.startMillis, System.currentTimeMillis())
                    // Bis zur nächsten vollen Minute der Schicht warten.
                    delay(ShiftMath.MINUTE_MS - (elapsed % ShiftMath.MINUTE_MS) + 200L)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Muss nach jedem startForegroundService() erneut aufgerufen werden.
        goForeground(Notifications.ongoing(this, lastShift))
        refresh.value += 1
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(screenOnReceiver)
        } catch (e: IllegalArgumentException) {
            // war nicht angemeldet
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun goForeground(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(Notifications.ID_ONGOING, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(Notifications.ID_ONGOING, notification)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Vordergrund-Dienst konnte nicht starten", e)
            stopSelf()
        }
    }

    private fun updateNotification(notification: Notification) {
        getSystemService(NotificationManager::class.java)?.notify(Notifications.ID_ONGOING, notification)
    }

    companion object {
        private const val TAG = "ShiftService"

        /** Startet den Dienst (gefahrlos mehrfach aufrufbar). */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ShiftService::class.java))
            } catch (e: RuntimeException) {
                // Android erlaubt den Start aus dem Hintergrund nicht immer; die System-Wecker
                // übernehmen dann Hinweise und automatisches Dienstende.
                Log.w(TAG, "Dienst-Start nicht erlaubt", e)
            }
        }
    }
}
