package io.github.chris1989sys.dienstzeittracker.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import io.github.chris1989sys.dienstzeittracker.core.Categories
import io.github.chris1989sys.dienstzeittracker.core.Tally
import io.github.chris1989sys.dienstzeittracker.core.TallyMath

/**
 * Eine Schicht. Solange [endMillis] leer ist, läuft der Dienst noch ("aktiv").
 * Alle Zeiten sind Millisekunden seit 1970 (Systemuhr), damit sie einen Neustart überstehen.
 * [startMillis] ist der offizielle Dienstbeginn – auf Wunsch korrigiert (aufgerundet, abgerundet
 * oder frei eingegeben), unabhängig vom Moment des Tipps auf „Dienstbeginn“.
 */
@Entity(tableName = "shifts")
data class Shift(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startMillis: Long,
    val endMillis: Long? = null,
    /** Zähler "Pannen heute" dieser Schicht (Gesamtzahl, Unterkategorien eingeschlossen). */
    val pannen: Int = 0,
    /** Davon je Unterkategorie, als Text "weiterfahrt:2,fehlfahrt:1" (siehe core/Tally). */
    val pannenDetail: String? = null,
    /** Batterien – eigene Zahl, keine Pannen (seit 1.7.1; vorher eine Unterkategorie der Pannen). */
    @ColumnInfo(defaultValue = "0") val batterien: Int = 0,
    /** Zähler "Mitgliedschaften heute" (Gesamtzahl, Unterkategorien eingeschlossen). */
    @ColumnInfo(defaultValue = "0") val mitglieder: Int = 0,
    /** Davon je Unterkategorie. */
    val mitgliederDetail: String? = null,
    /** SEPA-Lastschriften – eigene Zahl, nicht Teil der Mitgliedschaften. */
    @ColumnInfo(defaultValue = "0") val sepa: Int = 0,
    /** true, wenn die Schicht automatisch beendet wurde (10 Stunden Arbeitszeit erreicht). */
    val autoEnded: Boolean = false,
    /** Hinweis bei 50 % wurde schon verarbeitet. */
    val notifiedHalf: Boolean = false,
    /** Hinweis bei 420 Minuten wurde schon verarbeitet. */
    val notifiedLastHour: Boolean = false,
    /** Erinnerung an die zweite Pause (8:45 Stunden nach Dienstbeginn) wurde schon verarbeitet. */
    @ColumnInfo(defaultValue = "0") val notifiedSecondBreak: Boolean = false,
    /**
     * Sicherung im Konto: die Kennung des Kontos, in dem diese (abgeschlossene) Schicht gesichert
     * ist. Leer = noch nicht gesichert bzw. niemand angemeldet (siehe backup/BackupSync).
     */
    val backupUid: String? = null,
) {
    /** Alle Zähler dieser Schicht. */
    fun tally(): Tally = TallyMath.normalize(
        Tally(
            pannen = pannen,
            pannenDetail = TallyMath.decode(pannenDetail, Categories.PANNEN + Categories.LEGACY_BATTERIEN),
            batterien = batterien,
            mitglieder = mitglieder,
            mitgliederDetail = TallyMath.decode(mitgliederDetail, Categories.MITGLIEDER),
            sepa = sepa,
        )
    )

    /** Dieselbe Schicht mit anderen Zählern. */
    fun withTally(value: Tally): Shift {
        val t = TallyMath.normalize(value)
        return copy(
            pannen = t.pannen,
            pannenDetail = TallyMath.encode(t.pannenDetail),
            batterien = t.batterien,
            mitglieder = t.mitglieder,
            mitgliederDetail = TallyMath.encode(t.mitgliederDetail),
            sepa = t.sepa,
        )
    }
}
