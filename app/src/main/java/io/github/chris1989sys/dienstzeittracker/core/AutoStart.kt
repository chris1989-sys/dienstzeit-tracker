package io.github.chris1989sys.dienstzeittracker.core

import android.content.Context
import android.util.Log
import io.github.chris1989sys.dienstzeittracker.shiftRepository
import kotlinx.coroutines.flow.first

/** Gewähltes Bluetooth-Gerät für den automatischen Dienstbeginn (nur auf diesem Handy). */
class AutoStartPrefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("autostart", Context.MODE_PRIVATE)

    /** Adresse des Geräts oder null = aus. */
    val address: String? get() = prefs.getString(KEY_ADDRESS, null)

    /** Name des Geräts, wie er bei der Auswahl hieß. */
    val name: String? get() = prefs.getString(KEY_NAME, null)

    fun set(address: String, name: String) = prefs.edit().putString(KEY_ADDRESS, address).putString(KEY_NAME, name).apply()

    fun clear() = prefs.edit().clear().apply()

    private companion object {
        const val KEY_ADDRESS = "address"
        const val KEY_NAME = "name"
    }
}

/**
 * Automatischer Dienstbeginn: Verbindet sich das Handy mit dem gewählten Bluetooth-Gerät und läuft
 * kein Dienst, beginnt einer – mit der nächstgelegenen vollen Stunde als Dienstbeginn. Eine
 * Benachrichtigung sagt es (samt „für Freunde sichtbar“ oder nicht) und bietet drei Uhrzeiten an.
 */
object AutoStart {

    private const val TAG = "AutoStart"

    /** Liefert true, wenn dadurch ein Dienst begonnen hat. */
    suspend fun onConnected(context: Context, address: String?, now: Long = System.currentTimeMillis()): Boolean {
        val app = context.applicationContext
        val chosen = AutoStartPrefs(app).address ?: return false
        if (address == null || !address.equals(chosen, ignoreCase = true)) return false
        val repository = app.shiftRepository
        if (repository.active.first() != null) return false
        if (!ShiftMath.autoStartAllowed(repository.lastFinished.first()?.endMillis, now)) {
            Log.i(TAG, "Letztes Dienstende keine 8 Stunden her – kein automatischer Dienstbeginn")
            return false
        }
        val shift = repository.startShift(now) ?: return false
        val hour = ShiftMath.roundToHour(now)
        val start = if (repository.correctStart(hour, now) == null) hour else shift.startMillis
        val lastEnd = repository.lastFinished.first()?.endMillis
        val choices = ShiftMath.autoStartChoices(now).filter { ShiftMath.checkStart(it, now, lastEnd) == null }
        Notifications.showAutoStarted(app, start, choices)
        Log.i(TAG, "Automatischer Dienstbeginn")
        return true
    }
}
