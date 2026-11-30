package io.github.chris1989sys.dienstzeittracker.data

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Lokale Datenbank. Bei späteren Änderungen an [Shift] die Version erhöhen und eine
 * Migration ergänzen, damit Updates die Historie behalten (Schema liegt in app/schemas).
 */
@Database(entities = [Shift::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun shiftDao(): ShiftDao
}
