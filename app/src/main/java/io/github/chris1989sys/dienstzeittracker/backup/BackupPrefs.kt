package io.github.chris1989sys.dienstzeittracker.backup

import android.content.Context

/**
 * Kleine Merker der Sicherung, die nur für dieses Handy gelten (von der Android-Sicherung
 * ausgenommen, siehe res/xml/data_extraction_rules.xml).
 */
class BackupPrefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /**
     * Dienstbeginne, deren Sicherung im Konto wieder entfernt werden soll: Das Dienstende wurde
     * zurückgenommen („Rückgängig“), die Schicht läuft also wieder.
     */
    val pendingDeletes: Set<Long>
        get() = prefs.getStringSet(KEY_DELETES, emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()

    fun addDelete(start: Long) = synchronized(LOCK) { store(pendingDeletes + start) }

    fun removeDelete(start: Long) = synchronized(LOCK) { store(pendingDeletes - start) }

    private fun store(starts: Set<Long>) {
        prefs.edit().putStringSet(KEY_DELETES, starts.map { it.toString() }.toSet()).apply()
    }

    /** Ist es Zeit, die Sicherung wieder aus dem Konto zu holen? */
    fun downloadDue(uid: String, now: Long, everyMs: Long): Boolean {
        if (prefs.getString(KEY_DOWNLOAD_UID, null) != uid) return true
        val last = prefs.getLong(KEY_DOWNLOAD_AT, 0L)
        return now - last !in 0 until everyMs
    }

    fun markDownloaded(uid: String, now: Long) {
        prefs.edit().putString(KEY_DOWNLOAD_UID, uid).putLong(KEY_DOWNLOAD_AT, now).apply()
    }

    /**
     * Weiß der Nutzer, dass seine Schichten im Konto gesichert werden? Bei einer Anmeldung steht
     * es auf der Anmeldeseite. Wer ohne Anmeldung auf diesem Handy angemeldet ist – schon vor
     * Version 1.5 oder nach dem Umzug auf ein neues Handy –, bestätigt einmal einen Hinweis.
     * Vorher wird nichts übertragen.
     */
    var informed: Boolean
        get() = prefs.getBoolean(KEY_INFORMED, false)
        set(value) = prefs.edit().putBoolean(KEY_INFORMED, value).apply()

    fun clear() {
        prefs.edit().clear().apply()
    }

    private companion object {
        const val FILE = "backup"
        const val KEY_DELETES = "pendingDeletes"
        const val KEY_DOWNLOAD_UID = "downloadUid"
        const val KEY_DOWNLOAD_AT = "downloadAt"
        const val KEY_INFORMED = "informed"
        val LOCK = Any()
    }
}
