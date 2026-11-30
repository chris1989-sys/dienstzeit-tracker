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

    @Query("UPDATE shifts SET endMillis = NULL, autoEnded = 0 WHERE id = :id")
    suspend fun reopen(id: Long)

    @Query(
        "UPDATE shifts SET notifiedHalf = MAX(notifiedHalf, :half), " +
            "notifiedLastHour = MAX(notifiedLastHour, :lastHour) WHERE id = :id"
    )
    suspend fun markNotified(id: Long, half: Boolean, lastHour: Boolean)
}
