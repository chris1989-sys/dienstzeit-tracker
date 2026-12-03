package io.github.chris1989sys.dienstzeittracker.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Eine Schicht. Solange [endMillis] leer ist, läuft der Dienst noch ("aktiv").
 * Alle Zeiten sind Millisekunden seit 1970 (Systemuhr), damit sie einen Neustart überstehen.
 */
@Entity(tableName = "shifts")
data class Shift(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startMillis: Long,
    val endMillis: Long? = null,
    /** Zähler "Pannen heute" dieser Schicht. */
    val pannen: Int = 0,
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
)
