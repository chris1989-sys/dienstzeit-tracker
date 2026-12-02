package io.github.chris1989sys.dienstzeittracker.friends

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import io.github.chris1989sys.dienstzeittracker.BuildConfig
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.backup.BackupPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Anmeldung mit Google – abgefragt wird AUSSCHLIESSLICH der Umfang "openid".
 *
 * Ablauf: Die App öffnet Googles Anmeldeseite im Browser. Nach der Kontoauswahl springt der
 * Browser mit einem Einmal-Code zurück in die App (Adresse mit dem eigenen Schema der App,
 * siehe LoginRedirectActivity). Den Code löst die App direkt bei Google gegen ein ID-Token ein,
 * und nur dieses ID-Token bekommt Firebase. Es enthält nichts als die Kennnummer des Kontos
 * (den "sub"-Wert): keine E-Mail-Adresse, keinen Namen, kein Profilbild.
 *
 * Warum über den Browser und nicht über Googles Anmeldung für Android (nachgemessen im
 * Dezember 2026 mit einem echten Konto)?
 *  - Die Android-Dienste von Google ("GoogleSignIn", Credential Manager) schreiben auch bei
 *    "openid" allein die Adresse des Profilbilds ins ID-Token, der Credential Manager zusätzlich
 *    Name und E-Mail-Adresse. Firebase speichert, was im Token steht.
 *  - Mit einem Zugriffstoken statt eines ID-Tokens fragt Firebase selbst bei Google nach und
 *    bekommt dort ebenfalls die Bildadresse.
 *  - Nur das ID-Token von Googles Token-Endpunkt enthält bei "openid" wirklich nur die Kennnummer.
 *
 * Als Sicherung wird jedes Token vor der Weitergabe geprüft ([GoogleOAuth.checkIdToken]):
 * Enthält es mehr als die Kennnummer, wird es verworfen statt gespeichert. Die Zugriffsrechte,
 * die Google der App bei der Anmeldung einräumt, gibt die App danach sofort wieder zurück –
 * sie behält keinerlei Zugang zum Google-Konto.
 *
 * Achtung beim Ändern: Den Umfang nie erweitern ("email", "profile") und Firebase nie ein
 * Zugriffstoken geben.
 *
 * Scheitert die Anmeldung, nennt die Meldung einen kurzen technischen Hinweis:
 *  G0 unerwarteter Fehler – G1 Browser ließ sich nicht öffnen – G2 Fehler von Googles
 *  Anmeldeseite – G3 Google löst den Code nicht ein – G4 Token verworfen (Angaben zur Person,
 *  für eine andere App oder nicht zu dieser Anmeldung gehörig) – G5 Firebase lehnt ab.
 */
object GoogleLogin {

    sealed interface State {
        data object Idle : State

        /** Der Browser ist offen oder die Anmeldung wird gerade abgeschlossen. */
        data object Busy : State

        /** Gescheitert; [message] ist der fertige Text für den Nutzer. Nach dem Anzeigen [acknowledge]. */
        data class Failed(val message: String) : State

        /** Die Identität wurde erneut bestätigt (Voraussetzung fürs Löschen des Kontos); abholen mit [consumeReauthentication]. */
        data object Reauthenticated : State
    }

    private sealed interface Outcome {
        data object Done : Outcome
        data object NoNetwork : Outcome
        data object WrongAccount : Outcome
        data class Rejected(val error: Exception) : Outcome
    }

    private class HttpResult(val status: Int, val body: String)

    /** Ergebnis des zweiten Versuchs: das Token oder eine Kurznotiz, woran es lag. */
    private class Fresh(val idToken: String?, val note: String)

    private const val TAG = "GoogleLogin"

    /** Länger gilt eine begonnene Anmeldung nicht (Googles Code ist ohnehin nur Minuten gültig). */
    private const val MAX_AGE_MS = 15 * 60_000L

    /** So lange darf nach einer erneuten Bestätigung von selbst weitergemacht (= gelöscht) werden. */
    private const val REAUTH_VALID_MS = 2 * 60_000L

    private val clientId get() = BuildConfig.GOOGLE_LOGIN_CLIENT_ID
    private val redirectUri get() = GoogleOAuth.redirectUri(BuildConfig.GOOGLE_LOGIN_SCHEME)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow<State>(State.Idle)

    /** true, sobald der Rücksprung aus dem Browser da ist und der Abschluss läuft. */
    private var finishing = false

    /** Zeitpunkt der letzten erneuten Bestätigung (Laufzeit-Uhr des Geräts). */
    private var reauthenticatedAt = 0L

    val state: StateFlow<State> = mutableState

    fun signIn(activity: Activity) = begin(activity, reauthenticate = false)

    /** Vor dem Löschen des Kontos verlangt Firebase eine frische Anmeldung mit demselben Konto. */
    fun reauthenticate(activity: Activity) = begin(activity, reauthenticate = true)

    /** Die Meldung ([State.Failed]) wurde angezeigt. */
    fun acknowledge() {
        if (mutableState.value is State.Failed) mutableState.value = State.Idle
    }

    /**
     * Holt das Ergebnis [State.Reauthenticated] ab. true = jetzt weitermachen. false, wenn die
     * Bestätigung schon länger her ist (die Seite war inzwischen nicht zu sehen) – dann soll
     * nichts mehr von selbst passieren.
     */
    fun consumeReauthentication(): Boolean {
        if (mutableState.value != State.Reauthenticated) return false
        mutableState.value = State.Idle
        return SystemClock.elapsedRealtime() - reauthenticatedAt < REAUTH_VALID_MS
    }

    /**
     * Die Freunde-Seite ist wieder zu sehen. Kam der Browser ohne Ergebnis zurück, hat der Nutzer
     * die Anmeldung dort abgebrochen – das ist kein Fehler.
     */
    fun onReturned() {
        if (mutableState.value == State.Busy && !finishing) mutableState.value = State.Idle
    }

    private fun begin(activity: Activity, reauthenticate: Boolean) {
        if (finishing) return
        val store = LoginStore(activity)
        try {
            val request = GoogleOAuth.newRequest()
            store.save(LoginStore.Pending(request, reauthenticate, System.currentTimeMillis()))
            val url = GoogleOAuth.authorizationUrl(GoogleEndpoints.authorize, clientId, redirectUri, request)
            val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
            // Gezielt einen Browser nehmen, der die Seite als Reiter über der App zeigt
            // ("Custom Tab"); gibt es keinen, entscheidet Android.
            CustomTabsClient.getPackageName(activity, null)?.let { tab.intent.setPackage(it) }
            mutableState.value = State.Busy
            tab.launchUrl(activity, Uri.parse(url))
        } catch (e: ActivityNotFoundException) {
            store.clear()
            mutableState.value = State.Failed(activity.getString(R.string.friends_login_no_browser))
        } catch (e: Exception) {
            Log.w(TAG, "Anmeldung konnte nicht gestartet werden", e)
            store.clear()
            fail(activity, listOf("G1 " + e.javaClass.simpleName))
        }
    }

    /**
     * Der Browser ist zurück (aufgerufen von LoginRedirectActivity). Ergebnis: true, wenn der
     * Aufruf zu einer von dieser App begonnenen Anmeldung gehört – alles andere wird ignoriert,
     * denn diese Adresse kann jede App auf dem Handy aufrufen.
     */
    fun onRedirect(context: Context, uri: Uri): Boolean {
        val app = context.applicationContext
        val store = LoginStore(app)
        val pending = store.load() ?: return false
        val result = GoogleOAuth.parseRedirect(uri.encodedQuery, pending.request.state)
        if (result == GoogleOAuth.Redirect.Foreign) return false
        // Jede Anmeldung wird genau einmal abgeschlossen.
        store.clear()
        if (finishing) return true
        if (System.currentTimeMillis() - pending.startedAt > MAX_AGE_MS) {
            mutableState.value = State.Idle
            return true
        }
        when (result) {
            is GoogleOAuth.Redirect.Code -> {
                finishing = true
                mutableState.value = State.Busy
                scope.launch { complete(app, pending, result.code) }
            }
            is GoogleOAuth.Redirect.Denied ->
                // "access_denied" = im Browser auf Abbrechen getippt.
                if (result.error == "access_denied") mutableState.value = State.Idle else fail(app, listOf("G2 " + result.error))
            GoogleOAuth.Redirect.Foreign -> Unit
        }
        return true
    }

    private suspend fun complete(app: Context, pending: LoginStore.Pending, code: String) {
        val notes = ArrayList<String>()
        var tokens: GoogleOAuth.TokenResponse? = null
        try {
            val response = post(
                GoogleEndpoints.token,
                GoogleOAuth.tokenRequestBody(clientId, redirectUri, code, pending.request.verifier),
            )
            tokens = GoogleOAuth.parseTokenResponse(response.body)
            var idToken = tokens.idToken
            if (response.status != HttpURLConnection.HTTP_OK || idToken == null) {
                notes += "G3 HTTP ${response.status} ${tokens.error ?: "kein ID-Token"}"
                return fail(app, notes)
            }

            // Sicherung: Firebase speichert, was im Token steht – also nur weitergeben, wenn
            // wirklich nichts außer der Kennnummer darin steht.
            var check = GoogleOAuth.checkIdToken(idToken, clientId, pending.request.nonce)
            if (check is GoogleOAuth.TokenCheck.Personal) {
                // Sicherheitsnetz: ein frisches ID-Token anfordern, das ausdrücklich nur für
                // "openid" gilt. Es muss zum selben Konto gehören wie das erste.
                notes += "G4 Token mit " + check.personal.joinToString(",")
                val fresh = tokens.refreshToken?.let { freshIdToken(it) } ?: Fresh(null, "nicht möglich")
                val second = fresh.idToken?.let { GoogleOAuth.checkIdToken(it, clientId, nonce = null) }
                if (second is GoogleOAuth.TokenCheck.Ok && second.subject == check.subject) {
                    idToken = fresh.idToken
                    check = second
                    notes.clear()
                } else {
                    notes += "zweiter Versuch: " + when (second) {
                        null -> fresh.note
                        is GoogleOAuth.TokenCheck.Ok -> "anderes Konto"
                        is GoogleOAuth.TokenCheck.Personal -> "wieder mit " + second.personal.joinToString(",")
                        is GoogleOAuth.TokenCheck.Bad -> second.reason
                    }
                    return fail(app, notes)
                }
            }
            if (check !is GoogleOAuth.TokenCheck.Ok) {
                notes += "G4 " + ((check as? GoogleOAuth.TokenCheck.Bad)?.reason ?: "Token abgelehnt")
                return fail(app, notes)
            }

            val reauthenticate = pending.reauthenticate && Cloud.auth.currentUser != null
            // Die Anmeldeseite hat es angekündigt: Mit der Anmeldung werden die Schichten im Konto
            // gesichert. Vor der Anmeldung setzen, weil der Abgleich gleich danach anläuft.
            if (!reauthenticate) BackupPrefs(app).informed = true
            when (val outcome = use(GoogleAuthProvider.getCredential(idToken, null), reauthenticate)) {
                Outcome.Done -> if (reauthenticate) {
                    reauthenticatedAt = SystemClock.elapsedRealtime()
                    mutableState.value = State.Reauthenticated
                } else {
                    mutableState.value = State.Idle
                }
                Outcome.NoNetwork -> mutableState.value = State.Failed(app.getString(R.string.friends_login_no_network))
                Outcome.WrongAccount -> mutableState.value = State.Failed(app.getString(R.string.friends_reauth_mismatch))
                is Outcome.Rejected -> {
                    Log.w(TAG, "Firebase lehnt die Anmeldung ab", outcome.error)
                    val detail = (outcome.error as? FirebaseAuthException)?.errorCode ?: outcome.error.javaClass.simpleName
                    notes += "G5 $detail"
                    fail(app, notes)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Google nicht erreichbar", e)
            mutableState.value = State.Failed(app.getString(R.string.friends_login_no_network))
        } catch (e: Exception) {
            Log.w(TAG, "Anmeldung abgebrochen", e)
            notes += "G0 " + e.javaClass.simpleName
            fail(app, notes)
        } finally {
            finishing = false
            tokens?.let { revoke(it) }
        }
    }

    /** Zweites ID-Token über den Token-Endpunkt; klappt das nicht, steht in [Fresh.note], warum. */
    private suspend fun freshIdToken(refreshToken: String): Fresh = try {
        val response = post(GoogleEndpoints.token, GoogleOAuth.refreshRequestBody(clientId, refreshToken))
        val parsed = GoogleOAuth.parseTokenResponse(response.body)
        if (response.status == HttpURLConnection.HTTP_OK && parsed.idToken != null) {
            Fresh(parsed.idToken, "")
        } else {
            Fresh(null, "HTTP ${response.status} ${parsed.error ?: "kein ID-Token"}")
        }
    } catch (e: IOException) {
        Fresh(null, "keine Verbindung")
    }

    /**
     * Gibt zurück, was Google der App bei der Anmeldung eingeräumt hat. Die App braucht davon
     * nichts mehr: Für Firebase zählt nur das ID-Token, und das wurde schon verwendet.
     */
    private fun revoke(tokens: GoogleOAuth.TokenResponse) {
        val token = tokens.refreshToken ?: tokens.accessToken ?: return
        scope.launch {
            try {
                post(GoogleEndpoints.revoke, GoogleOAuth.revokeRequestBody(token))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Nicht schlimm: Die Rechte umfassen nur "openid" und verfallen von selbst.
                Log.w(TAG, "Rückgabe der Google-Freigabe nicht möglich", e)
            }
        }
    }

    /** Meldet sich mit dem Google-Nachweis bei Firebase an bzw. bestätigt die Identität erneut. */
    private suspend fun use(credential: AuthCredential, reauthenticate: Boolean): Outcome = try {
        val user = Cloud.auth.currentUser
        if (reauthenticate && user != null) {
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

    /** [notes] ist ein Kurzprotokoll, mit dem sich ein Problem aus der Ferne eingrenzen lässt. */
    private fun fail(context: Context, notes: List<String>) {
        Log.w(TAG, "Anmeldung gescheitert: $notes")
        mutableState.value = State.Failed(context.getString(R.string.friends_login_failed, notes.joinToString("; ")))
    }

    private suspend fun post(url: String, body: String): HttpResult = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            HttpResult(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}

/** Adressen von Google für die Anmeldung. */
internal object GoogleEndpoints {
    var authorize = "https://accounts.google.com/o/oauth2/v2/auth"
        private set
    var token = "https://oauth2.googleapis.com/token"
        private set
    var revoke = "https://oauth2.googleapis.com/revoke"
        private set

    /**
     * Nur für Tests im Debug-Bau: Anmeldung gegen einen nachgebauten Google-Server. In der
     * veröffentlichten App gibt es keinen Aufrufer, und der Aufruf würde scheitern.
     */
    fun overrideForTests(authorize: String, token: String, revoke: String) {
        check(BuildConfig.DEBUG)
        this.authorize = authorize
        this.token = token
        this.revoke = revoke
    }
}

/**
 * Merkt sich die begonnene Anmeldung, bis der Browser zurückkommt – auf dem Speicher, weil
 * Android die App in der Zwischenzeit beenden darf. Geschrieben wird deshalb sofort ("commit"),
 * nicht irgendwann im Hintergrund.
 */
@SuppressLint("ApplySharedPref")
internal class LoginStore(context: Context) {

    class Pending(val request: GoogleOAuth.Request, val reauthenticate: Boolean, val startedAt: Long)

    private val prefs = context.applicationContext.getSharedPreferences("login", Context.MODE_PRIVATE)

    fun save(pending: Pending) {
        prefs.edit()
            .putString(KEY_STATE, pending.request.state)
            .putString(KEY_NONCE, pending.request.nonce)
            .putString(KEY_VERIFIER, pending.request.verifier)
            .putBoolean(KEY_REAUTHENTICATE, pending.reauthenticate)
            .putLong(KEY_STARTED_AT, pending.startedAt)
            .commit()
    }

    fun load(): Pending? {
        val state = prefs.getString(KEY_STATE, null) ?: return null
        val nonce = prefs.getString(KEY_NONCE, null) ?: return null
        val verifier = prefs.getString(KEY_VERIFIER, null) ?: return null
        return Pending(
            GoogleOAuth.Request(state, nonce, verifier),
            prefs.getBoolean(KEY_REAUTHENTICATE, false),
            prefs.getLong(KEY_STARTED_AT, 0L),
        )
    }

    fun clear() {
        prefs.edit().clear().commit()
    }

    private companion object {
        const val KEY_STATE = "state"
        const val KEY_NONCE = "nonce"
        const val KEY_VERIFIER = "verifier"
        const val KEY_REAUTHENTICATE = "reauthenticate"
        const val KEY_STARTED_AT = "started_at"
    }
}
