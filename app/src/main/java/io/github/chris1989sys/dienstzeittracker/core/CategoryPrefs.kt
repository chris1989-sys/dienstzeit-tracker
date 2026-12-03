package io.github.chris1989sys.dienstzeittracker.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Einstellungen: welche Pannen-Unterkategorien gezählt werden, ob die Startseite Batterien und
 * Mitgliedschaften zeigt und ob Mitgliedschaften nach Unterkategorien gezählt werden. Liegen auf
 * dem Handy und – angemeldet – im Konto unter /settings/<uid> (Abgleich in backup/BackupSync,
 * gleiche Regeln wie in der Web-App): [updatedAt] ist der Moment der letzten Änderung auf dem
 * Gerät, die jüngere Änderung gewinnt; [pendingUpload] = noch nicht im Konto angekommen.
 */
class CategoryPrefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    val settings: CategorySettings get() = read(prefs)

    /** Zeitpunkt der letzten Änderung (0 = hier wurde nie etwas gewählt). */
    val updatedAt: Long get() = prefs.getLong(UPDATED_AT, 0L)

    val pendingUpload: Boolean get() = prefs.getBoolean(DIRTY, false) && updatedAt > 0

    /** Neue Auswahl auf diesem Gerät. Liefert false, wenn sich nichts ändert. */
    fun set(value: CategorySettings, now: Long = System.currentTimeMillis()): Boolean {
        val next = CategorySettings.of(value.pannen, value.batterien, value.mitglieder, value.mitgliederArten)
        if (next == settings) return false
        write(next, maxOf(now, updatedAt + 1), dirty = true)
        return true
    }

    /**
     * Stand aus dem Konto ([remote] = null: dort steht nichts). Die jüngere Änderung gewinnt.
     * Fehlt der Eintrag im Konto, wird die eigene Auswahl (falls es eine gibt) wieder gesichert.
     */
    fun applyRemote(remote: CategorySettings?, remoteUpdatedAt: Long) {
        val local = settings
        val dirty = prefs.getBoolean(DIRTY, false)
        if (remote == null || remoteUpdatedAt <= 0) {
            if (updatedAt > 0 && !dirty) prefs.edit().putBoolean(DIRTY, true).apply()
            return
        }
        if (remoteUpdatedAt > updatedAt || (remoteUpdatedAt == updatedAt && remote != local && !dirty)) {
            write(remote, remoteUpdatedAt, dirty = false)
        } else if (remoteUpdatedAt == updatedAt && dirty && remote == local) {
            prefs.edit().putBoolean(DIRTY, false).apply()
        }
    }

    /** Diese Auswahl ist im Konto angekommen (nur abhaken, wenn sie seitdem gleich geblieben ist). */
    fun confirm(sent: CategorySettings, sentAt: Long) {
        if (prefs.getBoolean(DIRTY, false) && sentAt == updatedAt && sent == settings) {
            prefs.edit().putBoolean(DIRTY, false).apply()
        }
    }

    /** Neues Konto (oder dasselbe nach dem Löschen): die eigene Auswahl gilt als noch nicht gesichert. */
    fun markForUpload() {
        if (updatedAt > 0) prefs.edit().putBoolean(DIRTY, true).apply()
    }

    private fun write(value: CategorySettings, at: Long, dirty: Boolean) {
        prefs.edit()
            .putStringSet(PANNEN, value.pannen.toSet())
            .putBoolean(BATTERIEN, value.batterien)
            .putBoolean(MITGLIEDER_AN, value.mitglieder)
            .putBoolean(MITGLIEDER_ARTEN, value.mitgliederArten)
            .remove(OLD_MITGLIEDER)
            .remove(OLD_SEPA)
            .putLong(UPDATED_AT, at)
            .putBoolean(DIRTY, dirty)
            .apply()
        synchronized(Companion) { shared?.value = value }
    }

    companion object {
        private const val FILE = "kategorien"
        private const val PANNEN = "pannen"
        private const val BATTERIEN = "batterien"
        private const val MITGLIEDER_AN = "mitgliederAn"
        private const val MITGLIEDER_ARTEN = "mitgliederArten"
        /** Version 1.7.0: Unterkategorien der Mitgliedschaften einzeln angehakt, SEPA eigener Haken. */
        private const val OLD_MITGLIEDER = "mitglieder"
        private const val OLD_SEPA = "sepa"
        private const val UPDATED_AT = "updatedAt"
        private const val DIRTY = "dirty"

        private var shared: MutableStateFlow<CategorySettings>? = null

        /**
         * Liest die Auswahl – auch in der Form von Version 1.7.0: „Batterien“ unter den Pannen
         * schaltet den Zähler für Batterien ein, einzeln angehakte Unterkategorien der
         * Mitgliedschaften (oder SEPA) schalten Mitgliedschaften mit Unterkategorien ein.
         */
        private fun read(prefs: SharedPreferences): CategorySettings {
            val oldArten = prefs.getStringSet(OLD_MITGLIEDER, null).orEmpty().isNotEmpty() || prefs.getBoolean(OLD_SEPA, false)
            return CategorySettings.of(
                pannen = prefs.getStringSet(PANNEN, null) ?: emptySet(),
                batterien = prefs.getBoolean(BATTERIEN, false),
                mitglieder = prefs.getBoolean(MITGLIEDER_AN, false),
                mitgliederArten = prefs.getBoolean(MITGLIEDER_ARTEN, false) || oldArten,
            )
        }

        /** Die aktuelle Auswahl zum Beobachten (Startseite, Aufschlüsselung, Historie, Benachrichtigung). */
        fun flow(context: Context): StateFlow<CategorySettings> = synchronized(this) {
            shared ?: MutableStateFlow(CategoryPrefs(context).settings).also { shared = it }
        }

        /** Die aktuelle Auswahl (ohne zu beobachten). */
        fun current(context: Context): CategorySettings = flow(context).value
    }
}
