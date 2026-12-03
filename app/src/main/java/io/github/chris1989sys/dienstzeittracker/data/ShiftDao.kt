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

    @Insert
    suspend fun insert(shift: Shift): Long

    /** Zähler ändern, nie unter 0. */
    @Query("UPDATE shifts SET pannen = MAX(0, pannen + :delta) WHERE id = :id AND endMillis IS NULL")
    suspend fun addPannen(id: Long, delta: Int)

    @Query("UPDATE shifts SET endMillis = :endMillis, autoEnded = :autoEnded WHERE id = :id AND endMillis IS NULL")
    suspend fun finish(id: Long, endMillis: Long, autoEnded: Boolean)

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
    @Query("UPDATE shifts SET backupUid = :mark WHERE id = :id AND endMillis = :endMillis AND pannen = :pannen")
    suspend fun markBackedUp(id: Long, endMillis: Long, pannen: Int, mark: String)

    @Query("UPDATE shifts SET backupUid = NULL WHERE id = :id")
    suspend fun clearBackupMark(id: Long)

    @Query("UPDATE shifts SET backupUid = NULL")
    suspend fun clearAllBackupMarks()

    /** Vom Server abgelehnte Einträge bekommen eine neue Chance. */
    @Query("UPDATE shifts SET backupUid = NULL WHERE backupUid LIKE 'x:%'")
    suspend fun clearRejectedMarks()

    /** Stand aus dem Konto übernehmen (nur für abgeschlossene Schichten). */
    @Query("UPDATE shifts SET endMillis = :endMillis, pannen = :pannen, autoEnded = :autoEnded WHERE id = :id AND endMillis IS NOT NULL")
    suspend fun replaceFinished(id: Long, endMillis: Long, pannen: Int, autoEnded: Boolean)
}
