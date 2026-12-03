package io.github.chris1989sys.dienstzeittracker.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Lokale Datenbank. Bei späteren Änderungen an [Shift] die Version erhöhen und eine
 * Migration ergänzen, damit Updates die Historie behalten (Schema liegt in app/schemas).
 */
@Database(entities = [Shift::class], version = 3, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun shiftDao(): ShiftDao

    companion object {
        /** Version 2 (App 1.5): Merker „im Konto gesichert“ je Schicht. Die Historie bleibt erhalten. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shifts ADD COLUMN backupUid TEXT")
            }
        }

        /** Version 3 (App 1.6): Merker „an die zweite Pause erinnert“ je Schicht. Die Historie bleibt erhalten. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shifts ADD COLUMN notifiedSecondBreak INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
