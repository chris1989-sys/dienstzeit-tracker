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

    suspend fun put(path: String, json: String): Outcome = request("PUT", path, json)

    suspend fun delete(path: String): Outcome = request("DELETE", path, null)

    private suspend fun request(method: String, path: String, body: String?): Outcome = withContext(Dispatchers.IO) {
        val user = Cloud.auth.currentUser ?: return@withContext Outcome.DENIED
        var outcome = Outcome.RETRY
        // Zweiter Durchlauf nur, falls der Server das Anmelde-Token nicht (mehr) annimmt.
        for (attempt in 0..1) {
            val token = try {
                user.getIdToken(attempt == 1).await().token
            } catch (e: FirebaseNetworkException) {
                return@withContext Outcome.RETRY
            } catch (e: Exception) {
                return@withContext Outcome.DENIED
            } ?: return@withContext Outcome.DENIED

            outcome = try {
                send(method, path, body, token)
            } catch (e: IOException) {
                Outcome.RETRY
            }
            if (outcome != Outcome.DENIED) break
        }
        outcome
    }

    private fun send(method: String, path: String, body: String?, token: String): Outcome {
        val url = URL("${Cloud.databaseUrl}/$path.json?print=silent&auth=${URLEncoder.encode(token, "UTF-8")}")
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            return when {
                status in 200..299 -> Outcome.OK
                status == 429 || status >= 500 -> Outcome.RETRY
                else -> Outcome.DENIED
            }
        } finally {
            connection.disconnect()
        }
    }
}
