package io.github.chris1989sys.dienstzeittracker.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * NUR IN TEST-BUILDS (Ordner src/debug) – in der veröffentlichten APK gibt es diese Klasse nicht.
 *
 * Im Emulator ist kein Google-Konto eingerichtet, die echte Anmeldung lässt sich dort also nicht
 * durchspielen. Damit sich alles dahinter (Konto einrichten, Anfragen, Status, Push, Löschen)
 * trotzdem gegen das echte Backend testen lässt, meldet dieser Empfänger ein Test-Konto an.
 * Das dafür nötige Token kann nur ausstellen, wer den Dienstschlüssel des Firebase-Projekts hat:
 *
 *   adb shell am broadcast -n io.github.chris1989sys.dienstzeittracker/.debug.DebugLoginReceiver \
 *       -a io.github.chris1989sys.dienstzeittracker.debug.SIGN_IN --es token "<Test-Token>"
 */
class DebugLoginReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val auth = FirebaseAuth.getInstance()
                when (intent.action) {
                    ACTION_SIGN_IN -> {
                        val token = intent.getStringExtra("token").orEmpty()
                        auth.signInWithCustomToken(token).await()
                        Log.i(TAG, "Test-Anmeldung: ${auth.currentUser?.uid}")
                    }
                    ACTION_STATE -> Log.i(TAG, "Angemeldet als: ${auth.currentUser?.uid}")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Test-Anmeldung fehlgeschlagen", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "DebugLogin"
        const val ACTION_SIGN_IN = "io.github.chris1989sys.dienstzeittracker.debug.SIGN_IN"
        const val ACTION_STATE = "io.github.chris1989sys.dienstzeittracker.debug.STATE"
    }
}
