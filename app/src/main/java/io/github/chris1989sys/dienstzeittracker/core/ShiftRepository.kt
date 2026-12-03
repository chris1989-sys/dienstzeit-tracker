package io.github.chris1989sys.dienstzeittracker.core

import android.content.Context
import io.github.chris1989sys.dienstzeittracker.backup.BackupSync
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.data.ShiftDao
import io.github.chris1989sys.dienstzeittracker.friends.PresenceSync
import io.github.chris1989sys.dienstzeittracker.service.ShiftService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Einzige Stelle, die Schichten startet, beendet und prüft. Jede Änderung wird sofort in die
 * Room-Datenbank geschrieben. Alle Aufrufe sind gegeneinander gesperrt, damit Oberfläche,
 * Hintergrund-Dienst und Wecker sich nicht in die Quere kommen.
 */
class ShiftRepository(context: Context, private val dao: ShiftDao) {

    private val app = context.applicationContext
    private val mutex = Mutex()

    val active: Flow<Shift?> = dao.observeActive()
    val lastFinished: Flow<Shift?> = dao.observeLastFinished()
    val history: Flow<List<Shift>> = dao.observeHistory()

    /** Dienstbeginn. Liefert die neue Schicht oder null, wenn schon eine läuft. */
    suspend fun startShift(now: Long = System.currentTimeMillis()): Shift? = mutex.withLock {
        if (dao.getActive() != null) return@withLock null
        val id = dao.insert(Shift(startMillis = now)) // Pannen-Zähler beginnt bei 0
        Notifications.cancelMilestones(app)
        Notifications.cancelEnded(app)
        Alarms.schedule(app, now)
        ShiftService.start(app)
        PresenceSync.request(app) // Freunde im Dienst: Status setzen (nur wenn angemeldet und sichtbar)
        dao.getById(id)
    }

    /** Dienstende von Hand. Liefert die beendete Schicht oder null, wenn keine lief. */
    suspend fun endShift(now: Long = System.currentTimeMillis()): Shift? = mutex.withLock {
        val shift = dao.getActive() ?: return@withLock null
        val overdue = ShiftMath.elapsedMs(shift.startMillis, now) >= ShiftMath.AUTO_END_MS
        finish(shift, now, auto = overdue)
    }

    /** Nimmt ein gerade ausgelöstes Dienstende zurück (Schaltfläche "Rückgängig"). */
    suspend fun undoEnd(id: Long): Boolean = mutex.withLock {
        if (dao.getActive() != null) return@withLock false
        val shift = dao.getById(id) ?: return@withLock false
        if (shift.endMillis == null) return@withLock false
        dao.reopen(id)
        Notifications.cancelEnded(app)
        Alarms.schedule(app, shift.startMillis)
        ShiftService.start(app)
        PresenceSync.request(app) // Freunde im Dienst: Status wieder setzen
        // Sicherung: Der Eintrag dieser Schicht soll wieder aus dem Konto (sie läuft ja noch).
        BackupSync.noteUndone(app, shift.startMillis)
        BackupSync.request(app)
        true
    }

    /** Pannen-Zähler der laufenden Schicht ändern (+1 / -1), nie unter 0. */
    suspend fun changePannen(delta: Int) = mutex.withLock {
        val shift = dao.getActive() ?: return@withLock
        dao.addPannen(shift.id, delta)
    }

    /**
     * Prüft die laufende Schicht: zeigt fällige Hinweise (50 %, noch 1 Stunde, zweite Pause) und
     * beendet sie 10:45 Stunden nach Beginn automatisch (10 Stunden Arbeitszeit + 45 Minuten
     * Pause). Darf beliebig oft aufgerufen werden.
     * Liefert die weiterhin laufende Schicht oder null.
     */
    suspend fun tick(now: Long = System.currentTimeMillis()): Shift? = mutex.withLock {
        val shift = dao.getActive() ?: return@withLock null
        val elapsed = ShiftMath.elapsedMs(shift.startMillis, now)
        val result = ShiftMath.evaluate(elapsed, shift.notifiedHalf, shift.notifiedLastHour, shift.notifiedSecondBreak)

        if (result.autoEnd) {
            finish(shift, shift.startMillis + ShiftMath.AUTO_END_MS, auto = true)
            Notifications.showAutoEnded(app)
            return@withLock null
        }
        if (!result.markHalf && !result.markLastHour && !result.markSecondBreak) return@withLock shift

        dao.markNotified(
            shift.id,
            half = result.markHalf,
            lastHour = result.markLastHour,
            secondBreak = result.markSecondBreak,
        )
        if (result.sendHalf) Notifications.showHalf(app)
        if (result.sendLastHour) Notifications.showLastHour(app)
        if (result.sendSecondBreak) Notifications.showSecondBreak(app)
        dao.getById(shift.id)
    }

    private suspend fun finish(shift: Shift, now: Long, auto: Boolean): Shift? {
        // Nie vor dem Beginn und nie später als das automatische Dienstende (10:45 Stunden danach).
        val end = now.coerceIn(shift.startMillis, shift.startMillis + ShiftMath.AUTO_END_MS)
        dao.finish(shift.id, end, auto)
        Alarms.cancel(app)
        Notifications.cancelMilestones(app)
        PresenceSync.request(app) // Freunde im Dienst: Status entfernen (auch beim automatischen Ende)
        BackupSync.request(app) // Sicherung: abgeschlossene Schicht ins Konto (nur wenn angemeldet)
        // Der Hintergrund-Dienst beobachtet die Datenbank und beendet sich selbst.
        return dao.getById(shift.id)
    }
}
