package io.github.chris1989sys.dienstzeittracker.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ShiftDao {

    @Query("SELECT * FROM shifts WHERE endMillis IS NULL ORDER BY startMillis DESC LIMIT 1")
    fun observeActive(): Flow<Shift?>

    @Query("SELECT * FROM shifts WHERE endMillis IS NULL ORDER BY startMillis DESC LIMIT 1")
    suspend fun getActive(): Shift?

    @Query("SELECT * FROM shifts WHERE endMillis IS NOT NULL ORDER BY startMillis DESC LIMIT 1")
    fun observeLastFinished(): Flow<Shift?>

    @Query("SELECT * FROM shifts WHERE endMillis IS NOT NULL ORDER BY startMillis DESC")
    fun observeHistory(): Flow<List<Shift>>

    @Query("SELECT * FROM shifts WHERE id = :id")
    suspend fun getById(id: Long): Shift?

    @Query("SELECT * FROM shifts WHERE id = :id")
    fun observeById(id: Long): Flow<Shift?>

    @Query("SELECT * FROM shifts WHERE endMillis IS NOT NULL ORDER BY startMillis DESC LIMIT 1")
    suspend fun getLastFinished(): Shift?

    @Insert
    suspend fun insert(shift: Shift): Long

    /** Alle Zähler des laufenden Dienstes auf einmal setzen (Regeln in core/Tally). */
    @Query(
        "UPDATE shifts SET pannen = :pannen, pannenDetail = :pannenDetail, batterien = :batterien, " +
            "mitglieder = :mitglieder, mitgliederDetail = :mitgliederDetail, sepa = :sepa WHERE id = :id AND endMillis IS NULL"
    )
    suspend fun setTally(id: Long, pannen: Int, pannenDetail: String?, batterien: Int, mitglieder: Int, mitgliederDetail: String?, sepa: Int)

    /** Offiziellen Dienstbeginn des laufenden Dienstes festlegen – samt neu bewerteter Hinweise. */
    @Query(
        "UPDATE shifts SET startMillis = :start, notifiedHalf = :half, notifiedLastHour = :lastHour, " +
            "notifiedSecondBreak = :secondBreak WHERE id = :id AND endMillis IS NULL"
    )
    suspend fun setStart(id: Long, start: Long, half: Boolean, lastHour: Boolean, secondBreak: Boolean)

    @Query("UPDATE shifts SET endMillis = :endMillis, autoEnded = :autoEnded WHERE id = :id AND endMillis IS NULL")
    suspend fun finish(id: Long, endMillis: Long, autoEnded: Boolean)

    /** Eben begonnene Schicht wieder entfernen – sie gehört doch zum vorherigen Dienst. */
    @Query("DELETE FROM shifts WHERE id = :id AND endMillis IS NULL")
    suspend fun deleteActive(id: Long)

    /** Dienstende zurücknehmen – damit gilt die Schicht auch nicht mehr als gesichert. */
    @Query("UPDATE shifts SET endMillis = NULL, autoEnded = 0, backupUid = NULL WHERE id = :id")
    suspend fun reopen(id: Long)

    @Query(
        "UPDATE shifts SET notifiedHalf = MAX(notifiedHalf, :half), " +
            "notifiedLastHour = MAX(notifiedLastHour, :lastHour), " +
            "notifiedSecondBreak = MAX(notifiedSecondBreak, :secondBreak) WHERE id = :id"
    )
    suspend fun markNotified(id: Long, half: Boolean, lastHour: Boolean, secondBreak: Boolean)

    // ------------------------------------------------------------ Sicherung im Konto

    @Query("SELECT * FROM shifts ORDER BY startMillis")
    suspend fun getAll(): List<Shift>

    @Query("SELECT * FROM shifts WHERE endMillis IS NOT NULL ORDER BY startMillis")
    suspend fun getFinished(): List<Shift>

    /** Anzahl abgeschlossener Schichten, die noch nicht im Konto [uid] gesichert sind. */
    @Query(
        "SELECT COUNT(*) FROM shifts WHERE endMillis IS NOT NULL " +
            "AND (backupUid IS NULL OR (backupUid != :uid AND backupUid != :rejected))"
    )
    fun observeUnsaved(uid: String, rejected: String): Flow<Int>

    /** Sicherung vermerken – nur wenn die Schicht noch so dasteht, wie sie hochgeladen wurde. */
    @Query(
        "UPDATE shifts SET backupUid = :mark WHERE id = :id AND endMillis = :endMillis AND pannen = :pannen " +
            "AND IFNULL(pannenDetail, '') = IFNULL(:pannenDetail, '') AND batterien = :batterien AND mitglieder = :mitglieder " +
            "AND IFNULL(mitgliederDetail, '') = IFNULL(:mitgliederDetail, '') AND sepa = :sepa"
    )
    suspend fun markBackedUp(
        id: Long,
        endMillis: Long,
        pannen: Int,
        pannenDetail: String?,
        batterien: Int,
        mitglieder: Int,
        mitgliederDetail: String?,
        sepa: Int,
        mark: String,
    )

    @Query("UPDATE shifts SET backupUid = NULL WHERE id = :id")
    suspend fun clearBackupMark(id: Long)

    @Query("UPDATE shifts SET backupUid = NULL")
    suspend fun clearAllBackupMarks()

    /** Vom Server abgelehnte Einträge bekommen eine neue Chance. */
    @Query("UPDATE shifts SET backupUid = NULL WHERE backupUid LIKE 'x:%'")
    suspend fun clearRejectedMarks()

    /** Stand aus dem Konto übernehmen (nur für abgeschlossene Schichten). */
    @Query(
        "UPDATE shifts SET endMillis = :endMillis, pannen = :pannen, pannenDetail = :pannenDetail, batterien = :batterien, " +
            "mitglieder = :mitglieder, mitgliederDetail = :mitgliederDetail, sepa = :sepa, autoEnded = :autoEnded " +
            "WHERE id = :id AND endMillis IS NOT NULL"
    )
    suspend fun replaceFinished(
        id: Long,
        endMillis: Long,
        pannen: Int,
        pannenDetail: String?,
        batterien: Int,
        mitglieder: Int,
        mitgliederDetail: String?,
        sepa: Int,
        autoEnded: Boolean,
    )
}
