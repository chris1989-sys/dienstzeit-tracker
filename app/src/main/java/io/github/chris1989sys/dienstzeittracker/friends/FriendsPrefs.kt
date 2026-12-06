package io.github.chris1989sys.dienstzeittracker.friends

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Lokale Einstellungen der Funktion "Freunde im Dienst". Maßgeblich für dieses Handy ist,
 * was hier steht; die Datenbank bekommt davon nur, was Freunde bzw. der Push-Dienst brauchen.
 *
 * Die "synced"-Merker halten fest, was dieses Handy zuletzt erfolgreich übertragen hat
 * (jeweils mit der Nutzer-Kennung davor, damit ein Kontowechsel nichts durcheinanderbringt).
 */
class FriendsPrefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("friends", Context.MODE_PRIVATE)

    /** Das Konto ist eingerichtet (Freundescode und Name vorhanden). Erst dann wird abgeglichen. */
    var registered: Boolean
        get() = prefs.getBoolean(KEY_REGISTERED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_REGISTERED, value).apply()
            _changes.value += 1
        }

    /** Schalter "Für Freunde sichtbar". */
    var visible: Boolean
        get() = prefs.getBoolean(KEY_VISIBLE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_VISIBLE, value).apply()
            _changes.value += 1
        }

    var notifyMode: NotifyMode
        get() = NotifyMode.fromKey(prefs.getString(KEY_NOTIFY, null))
        set(value) = prefs.edit().putString(KEY_NOTIFY, value.key).apply()

    /** Zuletzt übertragener eigener Status: "uid/dienstbeginn" – oder null, wenn keiner gesetzt ist. */
    var syncedStatus: String?
        get() = prefs.getString(KEY_SYNCED_STATUS, null)
        set(value) = prefs.edit().putString(KEY_SYNCED_STATUS, value).apply()

    /** Zuletzt übertragene Benachrichtigungs-Einstellung: "uid/wert". */
    var syncedNotify: String?
        get() = prefs.getString(KEY_SYNCED_NOTIFY, null)
        set(value) = prefs.edit().putString(KEY_SYNCED_NOTIFY, value).apply()

    /** Zuletzt übertragene Schalterstellung "sichtbar": "uid/true" bzw. "uid/false". */
    var syncedVisible: String?
        get() = prefs.getString(KEY_SYNCED_VISIBLE, null)
        set(value) = prefs.edit().putString(KEY_SYNCED_VISIBLE, value).apply()

    /**
     * Kennung, unter der dieses Handy Push-Nachrichten empfängt (Firebase-Installations-Kennung,
     * kurz FID). Firebase meldet sie nach der Registrierung und bei jeder Änderung.
     */
    var pushId: String?
        get() = prefs.getString(KEY_PUSH_ID, null)
        set(value) = prefs.edit().putString(KEY_PUSH_ID, value).apply()

    /** Zuletzt in die Datenbank eingetragenes Gerät: "uid/kennung". */
    var uploadedDevice: String?
        get() = prefs.getString(KEY_UPLOADED_DEVICE, null)
        set(value) = prefs.edit().putString(KEY_UPLOADED_DEVICE, value).apply()

    /** Wann dieser Eintrag zuletzt geschrieben wurde (er wird regelmäßig aufgefrischt). */
    var uploadedDeviceAt: Long
        get() = prefs.getLong(KEY_UPLOADED_DEVICE_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_UPLOADED_DEVICE_AT, value).apply()

    /**
     * Einstellungen übernehmen, wie sie gerade in der Datenbank stehen (nach dem Einrichten
     * oder wenn sich jemand mit einem bestehenden Konto auf diesem Handy anmeldet).
     */
    fun adopt(uid: String, visible: Boolean, notify: NotifyMode) {
        prefs.edit()
            .putBoolean(KEY_REGISTERED, true)
            .putBoolean(KEY_VISIBLE, visible)
            .putString(KEY_NOTIFY, notify.key)
            .putString(KEY_SYNCED_VISIBLE, "$uid/$visible")
            .putString(KEY_SYNCED_NOTIFY, "$uid/${notify.key}")
            .apply()
        _changes.value += 1
    }

    /** Dienstbeginn, zu dem für diesen Freund zuletzt eine Meldung gezeigt wurde. */
    fun lastNotified(friendUid: String): Long = prefs.getLong(KEY_NOTIFIED_PREFIX + friendUid, 0L)

    fun setLastNotified(friendUid: String, since: Long) =
        prefs.edit().putLong(KEY_NOTIFIED_PREFIX + friendUid, since).apply()

    /** Dienstbeginn, zu dem für diesen Freund zuletzt "nicht mehr im Dienst" gezeigt wurde. */
    fun lastOffNotified(friendUid: String): Long = prefs.getLong(KEY_OFF_NOTIFIED_PREFIX + friendUid, 0L)

    fun setLastOffNotified(friendUid: String, since: Long) =
        prefs.edit().putLong(KEY_OFF_NOTIFIED_PREFIX + friendUid, since).apply()

    /** Alles vergessen, was zu einem Konto gehört (Abmelden / Konto löschen). */
    fun clearAccount() {
        prefs.edit().clear().apply()
    }

    companion object {
        private val _changes = MutableStateFlow(0)

        /**
         * Zählt hoch, sobald sich "eingerichtet" oder "sichtbar" ändert – egal wo (App, Freunde-Seite,
         * Knopf in der Dauerbenachrichtigung). Die Benachrichtigung und die Schalter zeichnen dann neu.
         */
        val changes: StateFlow<Int> = _changes

        private const val KEY_REGISTERED = "registered"
        private const val KEY_VISIBLE = "visible"
        private const val KEY_NOTIFY = "notify"
        private const val KEY_SYNCED_STATUS = "synced_status"
        private const val KEY_SYNCED_NOTIFY = "synced_notify"
        private const val KEY_SYNCED_VISIBLE = "synced_visible"
        private const val KEY_PUSH_ID = "push_id"
        private const val KEY_UPLOADED_DEVICE = "uploaded_device"
        private const val KEY_UPLOADED_DEVICE_AT = "uploaded_device_at"
        private const val KEY_NOTIFIED_PREFIX = "notified_"
        private const val KEY_OFF_NOTIFIED_PREFIX = "off_notified_"
    }
}
