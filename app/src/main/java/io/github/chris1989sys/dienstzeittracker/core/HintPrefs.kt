package io.github.chris1989sys.dienstzeittracker.core

import android.content.Context

/** Merker für Hinweise, die nicht in der Schicht-Tabelle stehen. */
class HintPrefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("hinweise", Context.MODE_PRIVATE)

    /** Schicht (Kennung), zu der die Erinnerung an den Tagesabschluss am EC-Gerät schon kam. */
    var ecCloseShownFor: Long
        get() = prefs.getLong(KEY_EC_CLOSE, 0L)
        set(value) = prefs.edit().putLong(KEY_EC_CLOSE, value).apply()

    private companion object {
        const val KEY_EC_CLOSE = "ec_close_shift"
    }
}
