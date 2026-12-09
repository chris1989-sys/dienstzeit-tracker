package io.github.chris1989sys.dienstzeittracker.debug

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.Logger
import io.github.chris1989sys.dienstzeittracker.backup.BackupPrefs
import io.github.chris1989sys.dienstzeittracker.friends.CloudRest
import io.github.chris1989sys.dienstzeittracker.friends.GoogleEndpoints
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * NUR IN TEST-BUILDS (Ordner src/debug) – in der veröffentlichten APK gibt es diese Klassen nicht.
 *
 * Im Emulator ist kein Google-Konto eingerichtet, die echte Anmeldung lässt sich dort also nicht
 * durchspielen. Zwei Hilfen, um trotzdem alles prüfen zu können:
 *
 * 1. Test-Konto gegen das echte Backend anmelden. Das dafür nötige Token kann nur ausstellen,
 *    wer den Dienstschlüssel des Firebase-Projekts hat:
 *
 *      adb shell am broadcast -n <paket>/.debug.DebugLoginReceiver -a <paket>.debug.SIGN_IN --es token "<Test-Token>"
 *
 *    Zusatz "--ez informed false": angemeldet wie vor Version 1.5, also ohne den Vermerk, dass
 *    der Nutzer von der Sicherung der Schichten weiß.
 *
 * 2. Die ganze App gegen eine Testumgebung auf dem Entwicklungsrechner richten: nachgebaute
 *    Google-Anmeldung (Seite, Token-Endpunkt) und/oder die lokalen Firebase-Emulatoren für
 *    Anmeldekonten und Datenbank. Die Einstellung wird gespeichert und gilt ab dem nächsten
 *    Start der App (danach also "am force-stop" und neu öffnen):
 *
 *      adb shell am broadcast -n <paket>/.debug.DebugLoginReceiver -a <paket>.debug.BACKEND \
 *          --es authorize http://10.0.2.2:8791/authorize --es token http://10.0.2.2:8791/token \
 *          --es revoke http://10.0.2.2:8791/revoke \
 *          --es host 10.0.2.2 --ei authPort 9099 --ei dbPort 9000
 *
 *    Ohne Angaben aufgerufen, stellt derselbe Befehl wieder auf die echten Dienste zurück.
 *    Mit "--ei dbLog 1" schreibt die Datenbank-Verbindung ein ausführliches Protokoll (logcat).
 */
class DebugLoginReceiver : BroadcastReceiver() {

    @SuppressLint("ApplySharedPref")
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val auth = FirebaseAuth.getInstance()
                when (intent.action) {
                    ACTION_SIGN_IN -> {
                        val token = intent.getStringExtra("token").orEmpty()
                        // Wie bei der echten Anmeldung, deren Seite die Sicherung ankündigt. Mit
                        // "--ez informed false" lässt sich nachstellen, dass jemand schon vor
                        // Version 1.5 angemeldet war – dann erscheint zuerst der Hinweis.
                        if (intent.getBooleanExtra("informed", true)) BackupPrefs(context).informed = true
                        auth.signInWithCustomToken(token).await()
                        Log.i(TAG, "Test-Anmeldung: ${auth.currentUser?.uid}")
                    }
                    ACTION_STATE -> Log.i(TAG, "Angemeldet als: ${auth.currentUser?.uid}")
                    ACTION_PUSH -> {
                        // Push-Nachricht nachstellen (ohne Google): alle Zusätze (--es) sind ihre Daten.
                        val extras = intent.extras
                        val data = extras?.keySet()?.associateWith { extras.getString(it).orEmpty() }.orEmpty()
                        io.github.chris1989sys.dienstzeittracker.friends.FriendPush.handle(context.applicationContext, data)
                        Log.i(TAG, "Push nachgestellt: ${data["type"]}")
                    }
                    ACTION_AUTOSTART_DEVICE -> {
                        // Gerät für den automatischen Dienstbeginn festlegen (ohne echtes Bluetooth)
                        val address = intent.getStringExtra("address")
                        val prefs = io.github.chris1989sys.dienstzeittracker.core.AutoStartPrefs(context)
                        if (address == null) prefs.clear() else prefs.set(address, intent.getStringExtra("name") ?: address)
                        Log.i(TAG, "Gerät für den automatischen Dienstbeginn: $address")
                    }
                    ACTION_BT_CONNECTED -> {
                        // Bluetooth-Verbindung nachstellen
                        val started = io.github.chris1989sys.dienstzeittracker.core.AutoStart.onConnected(context, intent.getStringExtra("address"))
                        Log.i(TAG, "Bluetooth-Verbindung nachgestellt: Dienst begonnen = $started")
                    }
                    ACTION_BACKEND -> {
                        val edit = context.getSharedPreferences(DebugBackend.PREFS, Context.MODE_PRIVATE).edit().clear()
                        for (key in DebugBackend.TEXT_KEYS) intent.getStringExtra(key)?.let { edit.putString(key, it) }
                        for (key in DebugBackend.NUMBER_KEYS) if (intent.hasExtra(key)) edit.putInt(key, intent.getIntExtra(key, 0))
                        edit.commit()
                        Log.i(TAG, "Testumgebung gespeichert – gilt ab dem nächsten Start der App")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Test-Befehl fehlgeschlagen", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "DebugLogin"
        const val ACTION_SIGN_IN = "io.github.chris1989sys.dienstzeittracker.debug.SIGN_IN"
        const val ACTION_STATE = "io.github.chris1989sys.dienstzeittracker.debug.STATE"
        const val ACTION_PUSH = "io.github.chris1989sys.dienstzeittracker.debug.PUSH"
        const val ACTION_BACKEND = "io.github.chris1989sys.dienstzeittracker.debug.BACKEND"
        const val ACTION_AUTOSTART_DEVICE = "io.github.chris1989sys.dienstzeittracker.debug.AUTOSTART_DEVICE"
        const val ACTION_BT_CONNECTED = "io.github.chris1989sys.dienstzeittracker.debug.BT_CONNECTED"
    }
}

/**
 * NUR IN TEST-BUILDS. Wendet beim Start der App die gespeicherte Testumgebung an – als
 * "ContentProvider", weil das vor allem anderen in der App laufen muss (die Datenbank lässt
 * sich nur umstellen, bevor sie zum ersten Mal benutzt wird).
 */
class DebugBackend : ContentProvider() {

    override fun onCreate(): Boolean {
        val prefs = context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE) ?: return true
        try {
            if (prefs.getInt("dbLog", 0) == 1) {
                // Ausführliches Protokoll der Datenbank-Verbindung (logcat), zur Fehlersuche.
                FirebaseDatabase.getInstance().setLogLevel(Logger.Level.DEBUG)
            }
            val host = prefs.getString("host", null)
            if (host != null) {
                FirebaseAuth.getInstance().useEmulator(host, prefs.getInt("authPort", 9099))
                FirebaseDatabase.getInstance().useEmulator(host, prefs.getInt("dbPort", 9000))
                // Auch die einzelnen HTTPS-Aufrufe (Status, Sicherung) gehen an die Testumgebung.
                CloudRest.overrideForTests("http://$host:${prefs.getInt("dbPort", 9000)}")
                Log.i(TAG, "Firebase: lokale Testumgebung auf $host")
            }
            val authorize = prefs.getString("authorize", null)
            if (authorize != null) {
                GoogleEndpoints.overrideForTests(
                    authorize = authorize,
                    token = prefs.getString("token", null).orEmpty(),
                    revoke = prefs.getString("revoke", null).orEmpty(),
                )
                Log.i(TAG, "Google-Anmeldung: Nachbau unter $authorize")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Testumgebung konnte nicht eingestellt werden", e)
        }
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val PREFS = "debug_backend"
        val TEXT_KEYS = listOf("authorize", "token", "revoke", "host")
        val NUMBER_KEYS = listOf("authPort", "dbPort", "dbLog")
        private const val TAG = "DebugBackend"
    }
}
