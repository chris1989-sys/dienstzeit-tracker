// Bewusst die ältere Schnittstelle "GoogleSignIn" – Begründung im Kommentar der Klasse.
@file:Suppress("DEPRECATION")

package io.github.chris1989sys.dienstzeittracker.friends

import android.util.Log
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import io.github.chris1989sys.dienstzeittracker.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Anmeldung mit Google – abgefragt wird AUSSCHLIESSLICH der Umfang "openid".
 *
 * Damit gibt Google nur die Kennnummer des Kontos heraus (den "sub"-Wert): keine E-Mail-Adresse,
 * keinen Namen, kein Profilbild. Firebase verknüpft diese Kennnummer mit einer eigenen,
 * zufälligen Nutzer-Kennung; nur die steht später in der Datenbank.
 *
 * Firebase bekommt dafür immer ein ID-Token und NIE ein Zugriffstoken: Mit einem Zugriffstoken
 * fragt Firebase selbst bei Google nach und speichert dann zusätzlich die Adresse des
 * Profilbilds – die gibt Google sogar für "openid" allein heraus (nachgemessen im Dezember 2026).
 *
 * Deshalb die ältere Schnittstelle "GoogleSignIn": Nur sie liefert ein ID-Token für "openid"
 * allein. Die neueren taugen hier nicht – der Credential Manager fragt immer auch Name,
 * E-Mail-Adresse und Bild an, und die "Authorization"-Schnittstelle liefert nur ein Zugriffstoken.
 *
 * Achtung beim Ändern: Weder [GoogleSignInOptions.DEFAULT_SIGN_IN] noch requestEmail() oder
 * requestProfile() verwenden – das würde zusätzlich Name, Bild bzw. E-Mail-Adresse anfordern.
 * Als Sicherung wird jedes Token vor der Weitergabe geprüft ([FriendsMath.personalClaims]):
 * Enthält es mehr als die Kennnummer, wird es verworfen statt gespeichert.
 */
class GoogleLogin(private val activity: AppCompatActivity, private val listener: Listener) {

    interface Listener {
        /** Anmeldung läuft / ist beendet (Knopf sperren bzw. freigeben). */
        fun onLoginBusy(busy: Boolean)

        /** Anmeldung endgültig gescheitert; [message] ist der fertige Text für den Nutzer. */
        fun onLoginFailed(message: String)

        /** Die Identität wurde erneut bestätigt (nötig, bevor ein Konto gelöscht werden darf). */
        fun onReauthenticated()
    }

    private enum class Mode { SIGN_IN, REAUTHENTICATE }

    private sealed interface Outcome {
        data object Done : Outcome
        data object NoNetwork : Outcome
        data object WrongAccount : Outcome
        data class Rejected(val error: Exception) : Outcome
    }

    private val prefs = FriendsPrefs(activity)
    private var mode = Mode.SIGN_IN

    /** Kurzprotokoll der Fehlschläge, damit sich ein Problem aus der Ferne eingrenzen lässt. */
    private val notes = ArrayList<String>()

    private val launcher =
        activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { onResult(it) }

    fun signIn() = begin(Mode.SIGN_IN)

    fun reauthenticate() = begin(Mode.REAUTHENTICATE)

    /** Beim Abmelden: Google soll beim nächsten Mal wieder die Kontoauswahl zeigen. */
    fun forgetAccount(revoke: Boolean) {
        try {
            val client = client()
            if (revoke) client.revokeAccess() else client.signOut()
        } catch (e: Exception) {
            Log.w(TAG, "Google-Abmeldung nicht möglich", e)
        }
    }

    private fun begin(newMode: Mode) {
        mode = newMode
        notes.clear()
        listener.onLoginBusy(true)
        try {
            val client = client()
            if (mode == Mode.SIGN_IN && prefs.chooseAccountNext) {
                // Nach einem Abmelden nicht stillschweigend dasselbe Konto nehmen.
                client.signOut().addOnCompleteListener(activity) { launch(client) }
            } else {
                launch(client)
            }
        } catch (e: Exception) {
            note("G0", e)
            failed()
        }
    }

    private fun client(): GoogleSignInClient {
        // Leerer Builder + requestIdToken: Die Bibliothek ergänzt dafür genau einen Umfang, "openid".
        val options = GoogleSignInOptions.Builder()
            .requestIdToken(activity.getString(R.string.default_web_client_id))
            .build()
        return GoogleSignIn.getClient(activity, options)
    }

    private fun launch(client: GoogleSignInClient) {
        try {
            launcher.launch(client.signInIntent)
        } catch (e: Exception) {
            note("G1", e)
            failed()
        }
    }

    private fun onResult(result: ActivityResult) {
        val idToken = try {
            GoogleSignIn.getSignedInAccountFromIntent(result.data).getResult(ApiException::class.java)?.idToken
        } catch (e: ApiException) {
            if (isCancel(e.statusCode)) cancelled() else {
                note("G2", e)
                failed()
            }
            return
        } catch (e: Exception) {
            note("G2", e)
            failed()
            return
        }
        if (idToken.isNullOrEmpty()) {
            note("G3", "kein ID-Token")
            failed()
            return
        }
        // Sicherung: Firebase speichert, was im Token steht – also nur weitergeben, wenn wirklich
        // nichts außer der Kennnummer darin steht.
        val personal = FriendsMath.personalClaims(idToken)
        if (personal == null || personal.isNotEmpty()) {
            note("G4", personal?.joinToString(",", prefix = "Token mit ") ?: "Token unlesbar")
            forgetAccount(revoke = true)
            failed()
            return
        }
        activity.lifecycleScope.launch {
            when (val outcome = use(GoogleAuthProvider.getCredential(idToken, null))) {
                Outcome.Done -> finished()
                Outcome.NoNetwork -> failed(activity.getString(R.string.friends_login_no_network))
                Outcome.WrongAccount -> failed(activity.getString(R.string.friends_reauth_mismatch))
                is Outcome.Rejected -> {
                    note("G5", outcome.error)
                    failed()
                }
            }
        }
    }

    /** Meldet sich mit dem Google-Nachweis bei Firebase an bzw. bestätigt die Identität erneut. */
    private suspend fun use(credential: AuthCredential): Outcome = try {
        val user = Cloud.auth.currentUser
        if (mode == Mode.REAUTHENTICATE && user != null) {
            user.reauthenticate(credential).await()
        } else {
            Cloud.auth.signInWithCredential(credential).await()
        }
        Outcome.Done
    } catch (e: CancellationException) {
        throw e
    } catch (e: FirebaseNetworkException) {
        Outcome.NoNetwork
    } catch (e: FirebaseAuthException) {
        if (e.errorCode == "ERROR_USER_MISMATCH") Outcome.WrongAccount else Outcome.Rejected(e)
    } catch (e: Exception) {
        Outcome.Rejected(e)
    }

    private fun finished() {
        val wasReauthentication = mode == Mode.REAUTHENTICATE
        if (!wasReauthentication) prefs.chooseAccountNext = false
        listener.onLoginBusy(false)
        if (wasReauthentication) listener.onReauthenticated()
    }

    private fun cancelled() {
        // Abbruch durch den Nutzer ist kein Fehler.
        listener.onLoginBusy(false)
    }

    private fun failed(message: String? = null) {
        listener.onLoginBusy(false)
        listener.onLoginFailed(message ?: activity.getString(R.string.friends_login_failed, notes.joinToString("; ")))
    }

    private fun note(step: String, error: Exception) {
        Log.w(TAG, "Anmeldung, Schritt $step", error)
        val detail = when (error) {
            is ApiException -> "Google ${error.statusCode}"
            is FirebaseAuthException -> error.errorCode
            else -> error.javaClass.simpleName
        }
        notes += "$step $detail"
    }

    private fun note(step: String, detail: String) {
        Log.w(TAG, "Anmeldung, Schritt $step: $detail")
        notes += "$step $detail"
    }

    private fun isCancel(statusCode: Int): Boolean =
        statusCode == CommonStatusCodes.CANCELED || statusCode == GoogleSignInStatusCodes.SIGN_IN_CANCELLED

    private companion object {
        const val TAG = "GoogleLogin"
    }
}
