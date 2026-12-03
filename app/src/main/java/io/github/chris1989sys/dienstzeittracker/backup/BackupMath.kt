package io.github.chris1989sys.dienstzeittracker.backup

import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.core.Tally
import io.github.chris1989sys.dienstzeittracker.core.TallyMath

/** Eine gesicherte Schicht, wie sie im Konto steht ([tally]: alle Zähler, siehe core/Tally). */
data class RemoteShift(
    val start: Long,
    val end: Long,
    val pannen: Int,
    val auto: Boolean,
    val tally: Tally = Tally(pannen = pannen),
)

/** Was der Abgleich von einer Schicht auf dem Handy wissen muss ([end] leer = läuft noch). */
data class LocalShift(
    val id: Long,
    val start: Long,
    val end: Long?,
    val pannen: Int,
    val auto: Boolean,
    val backupUid: String?,
    val tally: Tally = Tally(pannen = pannen),
)

/** Ergebnis des Vergleichs „Handy gegen Konto“. */
data class RestorePlan(
    /** Fehlen auf dem Handy: einfügen. */
    val insert: List<RemoteShift>,
    /** Hier als gesichert vermerkt, im Konto inzwischen anders: Stand des Kontos übernehmen (id, Stand). */
    val update: List<Pair<Long, RemoteShift>>,
    /** Hier als gesichert vermerkt, fehlen aber im Konto: noch einmal hochladen (ids). */
    val reupload: List<Long>,
)

/**
 * Reine Rechen- und Entscheidungsregeln der Sicherung – ohne Android, damit sie sich prüfen
 * lassen (BackupMathTest). Der Aufbau der Daten steht in docs/FREUNDE-BACKEND.md.
 */
object BackupMath {

    const val PANNEN_MAX = 999

    /** So weit darf die Uhr des Handys vorgehen, bevor der Server einen Eintrag ablehnt. */
    const val CLOCK_SKEW_MS = 15 * 60 * 1000L

    /** Schlüssel einer Schicht im Konto: der Dienstbeginn als 13 Ziffern. */
    fun key(start: Long): String = start.toString().padStart(13, '0')

    /** Merker „vom Server abgelehnt“ – so ein Eintrag wird nicht ständig neu versucht. */
    fun rejectedMark(uid: String): String = "x:$uid"

    /** Muss eine abgeschlossene Schicht mit diesem Merker (noch) ins Konto [uid]? */
    fun needsUpload(backupUid: String?, uid: String): Boolean =
        backupUid != uid && backupUid != rejectedMark(uid)

    /** Zählerstand, wie er ins Konto geschrieben wird. */
    fun pannenForBackup(pannen: Int): Int = pannen.coerceIn(0, PANNEN_MAX)

    /**
     * Ist das ein Eintrag, wie ihn auch der Server annimmt? (Gleiche Grenzen wie die Regeln.) Ein
     * aufgerundeter Dienstbeginn kann bis zu 30 Minuten nach dem Tipp liegen – und eine sofort
     * wieder beendete Schicht damit auch ihr Ende.
     */
    fun isValid(start: Long, end: Long, pannen: Int, now: Long): Boolean =
        start in 1_000_000_000_000L..9_999_999_999_999L &&
            end >= start &&
            end - start <= ShiftMath.AUTO_END_MS &&
            end <= now + ShiftMath.START_FUTURE_MS + CLOCK_SKEW_MS &&
            pannen in 0..PANNEN_MAX

    /**
     * Vergleicht die Schichten auf dem Handy mit der Sicherung im Konto [uid].
     *
     *  - Was nur im Konto steht, kommt aufs Handy (neues Handy, Neuinstallation, Web-App).
     *  - Eine Schicht, die hier noch auf ihre Sicherung wartet, gewinnt gegen das Konto.
     *  - Eine Schicht, die hier gerade (wieder) läuft, wird nicht angefasst.
     *  - Was hier als gesichert gilt, im Konto aber fehlt, wird noch einmal hochgeladen – so
     *    heilt sich die Sicherung selbst, etwa nachdem das Konto gelöscht und neu angelegt wurde.
     */
    fun plan(local: List<LocalShift>, remote: List<RemoteShift>, uid: String): RestorePlan {
        val byStart = local.associateBy { it.start }
        val remoteStarts = HashSet<Long>()
        val insert = ArrayList<RemoteShift>()
        val update = ArrayList<Pair<Long, RemoteShift>>()
        for (entry in remote) {
            if (!remoteStarts.add(entry.start)) continue
            val mine = byStart[entry.start]
            when {
                mine == null -> insert += entry
                mine.end == null -> Unit
                mine.backupUid != uid -> Unit
                mine.end != entry.end || mine.pannen != entry.pannen || mine.auto != entry.auto ||
                    TallyMath.normalize(mine.tally) != TallyMath.normalize(entry.tally) -> update += mine.id to entry
            }
        }
        val reupload = local
            .filter { it.end != null && it.backupUid == uid && it.start !in remoteStarts }
            .map { it.id }
        return RestorePlan(insert.sortedBy { it.start }, update, reupload)
    }
}
