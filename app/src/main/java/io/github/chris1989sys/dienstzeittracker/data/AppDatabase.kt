package io.github.chris1989sys.dienstzeittracker.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.chris1989sys.dienstzeittracker.core.Categories
import io.github.chris1989sys.dienstzeittracker.core.Tally
import io.github.chris1989sys.dienstzeittracker.core.TallyMath

/**
 * Lokale Datenbank. Bei späteren Änderungen an [Shift] die Version erhöhen und eine
 * Migration ergänzen, damit Updates die Historie behalten (Schema liegt in app/schemas).
 */
@Database(entities = [Shift::class], version = 5, exportSchema = true)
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

        /**
         * Version 4 (App 1.7): Unterkategorien der Pannen, Mitgliedschaften (mit Unterkategorien)
         * und SEPA-Lastschriften je Schicht. Die Historie bleibt erhalten; alte Schichten zählen
         * 0 Mitgliedschaften.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shifts ADD COLUMN pannenDetail TEXT")
                db.execSQL("ALTER TABLE shifts ADD COLUMN mitglieder INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE shifts ADD COLUMN mitgliederDetail TEXT")
                db.execSQL("ALTER TABLE shifts ADD COLUMN sepa INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Version 5 (App 1.7.1): Batterien als eigene Zahl je Schicht. Version 1.7.0 hat sie als
         * Unterkategorie der Pannen gezählt (in der Summe enthalten) – solche Schichten werden
         * umgerechnet: Die Batterien wandern in die neue Spalte, die Pannen werden um sie kleiner.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE shifts ADD COLUMN batterien INTEGER NOT NULL DEFAULT 0")
                val old = ArrayList<Triple<Long, Int, String>>()
                db.query("SELECT id, pannen, pannenDetail FROM shifts WHERE pannenDetail LIKE '%batterien:%'").use { cursor ->
                    while (cursor.moveToNext()) old += Triple(cursor.getLong(0), cursor.getInt(1), cursor.getString(2))
                }
                for ((id, pannen, text) in old) {
                    val t = TallyMath.normalize(
                        Tally(pannen = pannen, pannenDetail = TallyMath.decode(text, Categories.PANNEN + Categories.LEGACY_BATTERIEN))
                    )
                    db.execSQL(
                        "UPDATE shifts SET pannen = ?, pannenDetail = ?, batterien = ? WHERE id = ?",
                        arrayOf<Any?>(t.pannen, TallyMath.encode(t.pannenDetail), t.batterien, id),
                    )
                }
            }
        }
    }
}
