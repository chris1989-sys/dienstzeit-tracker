package io.github.chris1989sys.dienstzeittracker

import android.app.Application
import android.content.Context
import androidx.room.Room
import io.github.chris1989sys.dienstzeittracker.core.Notifications
import io.github.chris1989sys.dienstzeittracker.core.ShiftRepository
import io.github.chris1989sys.dienstzeittracker.data.AppDatabase

class App : Application() {

    val database: AppDatabase by lazy {
        Room.databaseBuilder(this, AppDatabase::class.java, "dienstzeit.db")
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5)
            .build()
    }

    val repository: ShiftRepository by lazy { ShiftRepository(this, database.shiftDao()) }

    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
    }
}

/** Zugriff auf die eine gemeinsame Schicht-Verwaltung der App. */
val Context.shiftRepository: ShiftRepository
    get() = (applicationContext as App).repository
