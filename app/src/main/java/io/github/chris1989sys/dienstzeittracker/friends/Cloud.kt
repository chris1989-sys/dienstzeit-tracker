package io.github.chris1989sys.dienstzeittracker.friends

import android.os.Handler
import android.os.Looper
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Zugang zum Firebase-Backend der Funktion "Freunde im Dienst".
 *
 * Zwei Wege, je nach Zweck:
 *  - Oberfläche (Freunde-Seite, Startseite): Firebase-Bibliothek mit Live-Aktualisierung. Die
 *    Verbindung besteht nur, solange eine Seite sie braucht ([acquire]/[release]) – nicht den
 *    ganzen Dienst über.
 *  - Hintergrund (Status und Geräte-Token abgleichen): einzelne HTTPS-Aufrufe ([CloudRest]),
 *    die eindeutig gelingen oder scheitern und keine Dauerverbindung brauchen.
 *
 * Ohne Anmeldung wird hier nichts aufgerufen – die App spricht dann gar nicht mit Firebase.
 */
object Cloud {

    val auth: FirebaseAuth get() = FirebaseAuth.getInstance()

    val uid: String? get() = auth.currentUser?.uid

    /** Startet getrennt: verbunden wird erst, wenn eine Seite die Live-Anzeige braucht. */
    val database: FirebaseDatabase by lazy { FirebaseDatabase.getInstance().also { it.goOffline() } }

    val databaseUrl: String
        get() = FirebaseApp.getInstance().options.databaseUrl.orEmpty().trimEnd('/')

    /** Angemeldeter Nutzer (uid) oder null – meldet jede Änderung. */
    fun authState(): Flow<String?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { trySend(it.currentUser?.uid) }
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }.distinctUntilChanged()

    // ------------------------------------------------- Verbindung nur bei Bedarf

    private val handler = Handler(Looper.getMainLooper())
    private var holders = 0
    private val disconnect = Runnable { if (holders == 0) database.goOffline() }

    /** Eine Seite braucht die Live-Verbindung (im Haupt-Thread aufrufen). */
    fun acquire() {
        handler.removeCallbacks(disconnect)
        holders += 1
        if (holders == 1) database.goOnline()
    }

    /** Seite braucht sie nicht mehr; getrennt wird kurz danach, falls keine andere sie hält. */
    fun release() {
        holders = (holders - 1).coerceAtLeast(0)
        if (holders == 0) handler.postDelayed(disconnect, DISCONNECT_DELAY_MS)
    }

    private const val DISCONNECT_DELAY_MS = 20_000L
}

/** Einzelne Schreibzugriffe über die REST-Schnittstelle der Datenbank (für den Hintergrund). */
object CloudRest {

    enum class Outcome {
        /** Geschrieben. */
        OK,

        /** Vom Server abgelehnt – ein neuer Versuch mit denselben Daten hilft nicht. */
        DENIED,

        /** Netz oder Server gerade nicht erreichbar – später noch einmal versuchen. */
        RETRY,
    }

    /** Antwort auf einen Lesezugriff: [body] ist nur bei [Outcome.OK] gefüllt (JSON-Text). */
    class Answer(val outcome: Outcome, val body: String?)

    suspend fun put(path: String, json: String): Outcome = request("PUT", path, json).outcome

    /** Ändert nur die genannten Kinder von [path] (alle zusammen oder gar nicht). */
    suspend fun patch(path: String, json: String): Outcome = request("PATCH", path, json).outcome

    suspend fun delete(path: String): Outcome = request("DELETE", path, null).outcome

    suspend fun get(path: String): Answer = request("GET", path, null)

    // ------------------------------------------------- nur für Tests

    @Volatile
    private var testBase: String? = null

    /**
     * NUR FÜR TESTS (siehe DebugBackend im Ordner src/debug): richtet die Zugriffe auf die lokale
     * Testumgebung statt auf die echte Datenbank.
     */
    fun overrideForTests(base: String?) {
        testBase = base?.trimEnd('/')
    }

    private fun urlFor(path: String, token: String, silent: Boolean): URL {
        val auth = "auth=" + URLEncoder.encode(token, "UTF-8")
        val quiet = if (silent) "print=silent&" else ""
        val base = testBase
            ?: return URL("${Cloud.databaseUrl}/$path.json?$quiet$auth")
        // Die Testumgebung unterscheidet Datenbanken über den Namen in der Adresse.
        val namespace = Cloud.databaseUrl.substringAfter("://").substringBefore('.')
        return URL("$base/$path.json?ns=$namespace&$quiet$auth")
    }

    private suspend fun request(method: String, path: String, body: String?): Answer = withContext(Dispatchers.IO) {
        val user = Cloud.auth.currentUser ?: return@withContext Answer(Outcome.DENIED, null)
        var outcome = Answer(Outcome.RETRY, null)
        // Zweiter Durchlauf nur, falls der Server das Anmelde-Token nicht (mehr) annimmt.
        for (attempt in 0..1) {
            val token = try {
                user.getIdToken(attempt == 1).await().token
            } catch (e: FirebaseNetworkException) {
                return@withContext Answer(Outcome.RETRY, null)
            } catch (e: Exception) {
                return@withContext Answer(Outcome.DENIED, null)
            } ?: return@withContext Answer(Outcome.DENIED, null)

            outcome = try {
                send(method, path, body, token)
            } catch (e: IOException) {
                Answer(Outcome.RETRY, null)
            }
            if (outcome.outcome != Outcome.DENIED) break
        }
        outcome
    }

    private fun send(method: String, path: String, body: String?, token: String): Answer {
        val read = method == "GET"
        val connection = urlFor(path, token, silent = !read).openConnection() as HttpURLConnection
        try {
            if (method == "PATCH") {
                // HttpURLConnection kennt PATCH nicht; die Datenbank nimmt es so entgegen.
                connection.requestMethod = "POST"
                connection.setRequestProperty("X-HTTP-Method-Override", "PATCH")
            } else {
                connection.requestMethod = method
            }
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            return when {
                status in 200..299 -> Answer(
                    Outcome.OK,
                    if (read) connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } else null,
                )
                status == 429 || status >= 500 -> Answer(Outcome.RETRY, null)
                else -> Answer(Outcome.DENIED, null)
            }
        } finally {
            connection.disconnect()
        }
    }
}
