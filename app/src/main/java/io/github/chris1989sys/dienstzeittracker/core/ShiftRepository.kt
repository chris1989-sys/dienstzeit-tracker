package io.github.chris1989sys.dienstzeittracker.core

import android.content.Context
import io.github.chris1989sys.dienstzeittracker.backup.BackupSync
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.data.ShiftDao
import io.github.chris1989sys.dienstzeittracker.friends.PresenceSync
import io.github.chris1989sys.dienstzeittracker.service.ShiftService
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Einzige Stelle, die Schichten startet, beendet und prüft. Jede Änderung wird sofort in die
 * Room-Datenbank geschrieben. Alle Aufrufe sind gegeneinander gesperrt, damit Oberfläche,
 * Hintergrund-Dienst und Wecker sich nicht in die Quere kommen.
 *
 * Die ändernden Aufrufe laufen außerdem ununterbrechbar ([NonCancellable]): Sobald ein Schritt
 * in der Datenbank steht, folgen auch Meldung, Wecker, Status für Freunde und Sicherung. Grund:
 * Der Hintergrund-Dienst beobachtet die Datenbank und startet seine Prüfung bei jeder Änderung
 * neu (collectLatest). Ohne diesen Schutz brach er seine eigene Prüfung genau nach dem Vermerk
 * "Hinweis gezeigt" ab – dann war der Hinweis abgehakt, erschien aber nie (gemessen im Emulator
 * mit der Erinnerung "2. Pause" und dem automatischen Dienstende).
 */
class ShiftRepository(context: Context, private val dao: ShiftDao) {

    private val app = context.applicationContext
    private val mutex = Mutex()

    val active: Flow<Shift?> = dao.observeActive()
    val lastFinished: Flow<Shift?> = dao.observeLastFinished()
    val history: Flow<List<Shift>> = dao.observeHistory()

    /** Dienstbeginn. Liefert die neue Schicht oder null, wenn schon eine läuft. */
    suspend fun startShift(now: Long = System.currentTimeMillis()): Shift? = atomic {
        if (dao.getActive() != null) return@atomic null
        val id = dao.insert(Shift(startMillis = now)) // Pannen-Zähler beginnt bei 0
        Notifications.cancelMilestones(app)
        Notifications.cancelEnded(app)
        Alarms.schedule(app, now)
        ShiftService.start(app)
        PresenceSync.request(app) // Freunde im Dienst: Status setzen (nur wenn angemeldet und sichtbar)
        dao.getById(id)
    }

    /** Dienstende von Hand. Liefert die beendete Schicht oder null, wenn keine lief. */
    suspend fun endShift(now: Long = System.currentTimeMillis()): Shift? = atomic {
        val shift = dao.getActive() ?: return@atomic null
        val overdue = ShiftMath.elapsedMs(shift.startMillis, now) >= ShiftMath.AUTO_END_MS
        finish(shift, now, auto = overdue)
    }

    /** Nimmt ein gerade ausgelöstes Dienstende zurück (Schaltfläche "Rückgängig"). */
    suspend fun undoEnd(id: Long): Boolean = atomic {
        if (dao.getActive() != null) return@atomic false
        val shift = dao.getById(id) ?: return@atomic false
        if (shift.endMillis == null) return@atomic false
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

    /**
     * Der eben begonnene Dienst [newId] gehört doch zum vorherigen [previousId] („Dienstende“ war
     * ein Versehen): Die neue Schicht fällt weg, die vorherige läuft mit ihrem Beginn und ihren
     * Zählern weiter – wie nach „Rückgängig“. Liefert false, wenn das nicht (mehr) geht.
     */
    suspend fun continuePrevious(newId: Long, previousId: Long, now: Long = System.currentTimeMillis()): Boolean = atomic {
        val fresh = dao.getActive() ?: return@atomic false
        if (fresh.id != newId) return@atomic false
        val previous = dao.getById(previousId) ?: return@atomic false
        if (previous.endMillis == null || !ShiftMath.canContinue(previous.startMillis, previous.autoEnded, now)) return@atomic false
        dao.deleteActive(newId)
        dao.reopen(previousId)
        Notifications.cancelEnded(app)
        Alarms.schedule(app, previous.startMillis)
        ShiftService.start(app)
        PresenceSync.request(app) // Freunde im Dienst: Status mit dem Beginn des vorherigen Dienstes
        // Sicherung: Der Eintrag der vorherigen Schicht soll wieder aus dem Konto (sie läuft ja noch).
        BackupSync.noteUndone(app, previous.startMillis)
        BackupSync.request(app)
        true
    }

    /** Pannen-Zähler ohne Unterkategorie ändern (+1 / -1), nie unter 0. */
    suspend fun changePannen(delta: Int) = changeCount(Area.PANNEN, null, delta)

    /**
     * Einen Zähler der laufenden Schicht um +1 / −1 ändern ([key] = Unterkategorie oder null).
     * Die Regeln stehen in core/Tally; jede Unterkategorie zählt in ihre Gesamtzahl mit.
     */
    suspend fun changeCount(area: Area, key: String?, delta: Int): Boolean = atomic {
        val shift = dao.getActive() ?: return@atomic false
        val next = TallyMath.change(shift.tally(), area, key, delta) ?: return@atomic false
        val stored = shift.withTally(next)
        dao.setTally(shift.id, stored.pannen, stored.pannenDetail, stored.batterien, stored.mitglieder, stored.mitgliederDetail, stored.sepa)
        true
    }

    /**
     * Legt den offiziellen Dienstbeginn der laufenden Schicht fest (Schnellauswahl oder freie
     * Eingabe). Liefert null, wenn es geklappt hat, sonst den Grund. Prozent, Hinweise, Wecker,
     * automatisches Dienstende und der Status für Freunde richten sich danach. Hinweise, die zum
     * neuen Beginn noch nicht fällig sind, kommen später (wieder); was schon gezeigt wurde und
     * weiterhin fällig ist, wird nicht wiederholt.
     */
    suspend fun correctStart(start: Long, now: Long = System.currentTimeMillis()): ShiftMath.StartProblem? = atomic {
        val shift = dao.getActive() ?: return@atomic ShiftMath.StartProblem.KEIN_DIENST
        val problem = ShiftMath.checkStart(start, now, dao.getLastFinished()?.endMillis)
        if (problem != null) return@atomic problem
        if (start == shift.startMillis) return@atomic null
        val elapsed = ShiftMath.elapsedMs(start, now)
        dao.setStart(
            shift.id,
            start,
            half = shift.notifiedHalf && elapsed >= ShiftMath.HALF_MS,
            lastHour = shift.notifiedLastHour && elapsed >= ShiftMath.LAST_HOUR_MS,
            secondBreak = shift.notifiedSecondBreak && elapsed >= ShiftMath.SECOND_BREAK_MS,
        )
        Alarms.schedule(app, start)
        ShiftService.start(app)
        PresenceSync.request(app) // Freunde im Dienst: Status mit dem neuen Beginn
        null
    }

    /**
     * Prüft die laufende Schicht: zeigt fällige Hinweise (50 %, noch 1 Stunde, zweite Pause,
     * Tagesabschluss am EC-Gerät, wenn eine Batterie verkauft wurde) und
     * beendet sie 10:45 Stunden nach Beginn automatisch (10 Stunden Arbeitszeit + 45 Minuten
     * Pause). Darf beliebig oft aufgerufen werden.
     * Liefert die weiterhin laufende Schicht oder null.
     */
    suspend fun tick(now: Long = System.currentTimeMillis()): Shift? = atomic {
        val shift = dao.getActive() ?: return@atomic null
        val elapsed = ShiftMath.elapsedMs(shift.startMillis, now)
        val result = ShiftMath.evaluate(elapsed, shift.notifiedHalf, shift.notifiedLastHour, shift.notifiedSecondBreak)

        if (result.autoEnd) {
            finish(shift, shift.startMillis + ShiftMath.AUTO_END_MS, auto = true)
            Notifications.showAutoEnded(app)
            return@atomic null
        }
        val hints = HintPrefs(app)
        if (ShiftMath.ecCloseDue(elapsed, shift.batterien, hints.ecCloseShownFor == shift.id)) {
            hints.ecCloseShownFor = shift.id
            Notifications.showEcClose(app, shift.batterien)
        }
        if (!result.markHalf && !result.markLastHour && !result.markSecondBreak) return@atomic shift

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

    /** Gesperrt und ununterbrechbar ausführen (siehe Klassenbeschreibung). */
    private suspend fun <T> atomic(block: suspend () -> T): T =
        withContext(NonCancellable) { mutex.withLock { block() } }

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
