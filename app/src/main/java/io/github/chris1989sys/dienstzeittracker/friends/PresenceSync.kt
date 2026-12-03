package io.github.chris1989sys.dienstzeittracker.friends

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import io.github.chris1989sys.dienstzeittracker.App
import io.github.chris1989sys.dienstzeittracker.friends.CloudRest.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Gleicht ab, was von diesem Handy in der Datenbank stehen soll:
 *  - der eigene Status "im Dienst" (nur bei laufender Schicht UND Schalter "Für Freunde sichtbar"),
 *  - die Einstellungen, die der Push-Dienst bzw. ein weiteres Gerät braucht,
 *  - dieses Handy als Empfänger für Benachrichtigungen.
 *
 * Maßgeblich ist immer der Stand auf dem Handy (laufende Schicht in der Room-Datenbank, Schalter
 * in den Einstellungen). Der Abgleich rechnet daraus jedes Mal neu aus, was gelten soll – deshalb
 * darf er beliebig oft und in beliebiger Reihenfolge laufen.
 *
 * Ausgelöst wird er bei Dienstbeginn, Dienstende (auch dem automatischen), "Rückgängig",
 * beim Umlegen des Schalters und beim Öffnen der App: einmal sofort und zusätzlich als Auftrag
 * an Androids WorkManager, der es nachholt, sobald wieder Internet da ist.
 */
object PresenceSync {

    private const val TAG = "PresenceSync"
    private const val WORK_NAME = "freunde_abgleich"
    private const val REGISTER_TIMEOUT_MS = 30_000L

    /** So oft wird der Geräte-Eintrag in der Datenbank aufgefrischt. */
    private const val DEVICE_REFRESH_MS = 24 * 60 * 60 * 1000L

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _changes = MutableStateFlow(0)

    /** Zählt nach jedem Abgleich hoch, damit die Oberfläche den neuen Stand anzeigen kann. */
    val changes: StateFlow<Int> = _changes

    /** Abgleich anstoßen. Ohne Anmeldung passiert nichts – dann kostet der Aufruf auch nichts. */
    fun request(context: Context) {
        val app = context.applicationContext
        try {
            if (Cloud.uid == null || !FriendsPrefs(app).registered) return
            enqueue(app)
            scope.launch {
                try {
                    run(app)
                } catch (e: Exception) {
                    Log.w(TAG, "Abgleich fehlgeschlagen", e)
                }
            }
        } catch (e: Exception) {
            // Darf den Dienstbeginn bzw. das Dienstende nie stören.
            Log.w(TAG, "Abgleich konnte nicht gestartet werden", e)
        }
    }

    /**
     * Führt den Abgleich aus. Liefert false, wenn etwas offen geblieben ist und später noch
     * einmal versucht werden soll (kein Internet, Server nicht erreichbar).
     */
    suspend fun run(context: Context): Boolean = mutex.withLock {
        // Nicht mittendrin abbrechen: Ein angefangener Schreibzugriff soll zu Ende laufen,
        // bevor der nächste Abgleich den Stand neu bewertet.
        withContext(NonCancellable) {
            val done = sync(context.applicationContext)
            _changes.value += 1
            done
        }
    }

    /**
     * Vor dem Abmelden: alles zurücknehmen, was dieses Handy gesetzt hat (Status, Geräte-Eintrag).
     * Liefert false, wenn das gerade nicht geht (kein Internet) – dann bleibt man angemeldet.
     */
    suspend fun retire(context: Context): Boolean = mutex.withLock {
        withContext(NonCancellable) {
            val app = context.applicationContext
            val uid = Cloud.uid ?: return@withContext true
            val prefs = FriendsPrefs(app)

            val status = prefs.syncedStatus
            if (status != null) {
                if (status.startsWith("$uid/") && CloudRest.delete("status/$uid") == Outcome.RETRY) return@withContext false
                prefs.syncedStatus = null
            }
            val device = prefs.uploadedDevice
            if (device != null) {
                val fid = device.substringAfter('/')
                if (device.startsWith("$uid/") && CloudRest.delete("users/$uid/devices/$fid") == Outcome.RETRY) return@withContext false
                prefs.uploadedDevice = null
            }
            prefs.registered = false
            cancel(app)
            true
        }
    }

    /** Führt [block] aus, während garantiert kein Abgleich läuft (beim Löschen des Kontos). */
    suspend fun <T> paused(block: suspend () -> T): T = mutex.withLock { block() }

    /** Offenen Auftrag verwerfen (nach Abmelden oder Löschen des Kontos). */
    fun cancel(context: Context) {
        try {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME)
        } catch (e: Exception) {
            Log.w(TAG, "Auftrag konnte nicht verworfen werden", e)
        }
    }

    /**
     * Niemand angemeldet, aber das Handy ist noch bei Googles Push-Dienst registriert (das Abmelden
     * dort hat beim letzten Mal nicht geklappt): jetzt nachholen. Ohne solche Registrierung
     * passiert nichts – wer die Funktion nie benutzt hat, kommt hier gar nicht erst vorbei.
     */
    fun dropStrayRegistration(context: Context) {
        val prefs = FriendsPrefs(context.applicationContext)
        if (Cloud.uid != null || prefs.pushId == null) return
        try {
            val messaging = FirebaseMessaging.getInstance()
            messaging.isAutoInitEnabled = false
            messaging.unregister()
            prefs.pushId = null
        } catch (e: Exception) {
            Log.w(TAG, "Abmelden vom Push-Dienst nicht möglich", e)
        }
    }

    /** Hat dieses Handy den Status für den Dienstbeginn [since] schon übertragen? */
    fun isPublished(context: Context, since: Long): Boolean {
        val uid = Cloud.uid ?: return false
        return FriendsPrefs(context).syncedStatus == "$uid/$since"
    }

    /** Wartet der Status für Freunde noch auf die Übertragung (z. B. weil kein Internet da ist)? */
    suspend fun pending(context: Context): Boolean {
        val app = context.applicationContext
        val uid = Cloud.uid ?: return false
        val prefs = FriendsPrefs(app)
        if (!prefs.registered) return false
        val shiftStart = (app as App).database.shiftDao().getActive()?.startMillis
        val wanted = FriendsMath.desiredStatus(prefs.visible, shiftStart, System.currentTimeMillis())?.let { "$uid/$it" }
        return wanted != prefs.syncedStatus
    }

    private fun enqueue(app: Context) {
        val request = OneTimeWorkRequestBuilder<PresenceWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    private suspend fun sync(app: Context): Boolean {
        val uid = Cloud.uid ?: return true
        val prefs = FriendsPrefs(app)
        if (!prefs.registered) return true
        var done = true

        // 1. Der Status – das Eiligste zuerst.
        val shiftStart = (app as App).database.shiftDao().getActive()?.startMillis
        val since = FriendsMath.desiredStatus(prefs.visible, shiftStart, System.currentTimeMillis())
        val wanted = since?.let { "$uid/$it" }
        val published = prefs.syncedStatus
        if (wanted != null && wanted != published) {
            val body = JSONObject().put("state", "onDuty").put("since", since).toString()
            when (CloudRest.put("status/$uid", body)) {
                Outcome.OK -> prefs.syncedStatus = wanted
                Outcome.RETRY -> done = false
                Outcome.DENIED -> Log.w(TAG, "Status wurde vom Server nicht angenommen")
            }
        } else if (wanted == null && published != null) {
            // Entfernt wird nur, was dieses Handy selbst gesetzt hat – so nimmt ein zweites
            // Gerät desselben Kontos dem ersten nicht den Status weg.
            if (published.startsWith("$uid/") && CloudRest.delete("status/$uid") == Outcome.RETRY) {
                done = false
            } else {
                prefs.syncedStatus = null
            }
        }

        // 2. Einstellungen: "notify" liest der Push-Dienst, "visible" ein weiteres Gerät beim Anmelden.
        val notify = prefs.notifyMode.key
        if (prefs.syncedNotify != "$uid/$notify") {
            when (CloudRest.put("users/$uid/notify", JSONObject.quote(notify))) {
                Outcome.OK -> prefs.syncedNotify = "$uid/$notify"
                Outcome.RETRY -> done = false
                Outcome.DENIED -> Log.w(TAG, "Einstellung wurde vom Server nicht angenommen")
            }
        }
        val visible = prefs.visible
        if (prefs.syncedVisible != "$uid/$visible") {
            when (CloudRest.put("users/$uid/visible", visible.toString())) {
                Outcome.OK -> prefs.syncedVisible = "$uid/$visible"
                Outcome.RETRY -> done = false
                Outcome.DENIED -> Log.w(TAG, "Einstellung wurde vom Server nicht angenommen")
            }
        }

        // 3. Dieses Handy als Empfänger für Benachrichtigungen.
        if (!syncDevice(app, uid, prefs)) done = false
        return done
    }

    /**
     * Trägt dieses Handy als Empfänger für Benachrichtigungen ein. Adresse ist die
     * Installations-Kennung (FID), die Firebase dem Handy gibt – sie löst die früheren
     * Geräte-Token ab und ist zugleich der Schlüssel des Eintrags unter /users/<uid>/devices.
     */
    private suspend fun syncDevice(app: Context, uid: String, prefs: FriendsPrefs): Boolean {
        // Ohne Google-Dienste gibt es keine Push-Nachrichten – dann auch nichts nachzuholen.
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(app) != ConnectionResult.SUCCESS) return true

        val messaging = FirebaseMessaging.getInstance()
        // Ab jetzt hält Firebase die Registrierung selbst aktuell (bis zum Abmelden).
        if (!messaging.isAutoInitEnabled) messaging.isAutoInitEnabled = true

        val now = System.currentTimeMillis()
        val uploaded = prefs.uploadedDevice
        val known = prefs.pushId
        // Eingetragen ist das Handy schon – dann wird der Eintrag nur noch einmal am Tag
        // aufgefrischt. So heilt er sich von selbst, falls er auf dem Server verloren ging oder
        // Google die Registrierung verworfen hat.
        val entered = known != null && uploaded == "$uid/$known"
        if (entered && now - prefs.uploadedDeviceAt in 0 until DEVICE_REFRESH_MS) return true

        // Bei Googles Push-Dienst anmelden (darf beliebig oft geschehen) und die Kennung
        // abholen. Ändert sie sich später, meldet Firebase das von selbst (PushService.onRegistered).
        val fid = withTimeoutOrNull(REGISTER_TIMEOUT_MS) {
            try {
                messaging.register().await()
                FirebaseInstallations.getInstance().id.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Registrierung für Benachrichtigungen fehlgeschlagen", e)
                null
            }
        } ?: return entered // das bloße Auffrischen darf scheitern, der erste Eintrag wird nachgeholt
        prefs.pushId = fid

        val wanted = "$uid/$fid"
        val body = JSONObject()
            .put("platform", "android")
            // Fassung der App: welche Push-Nachrichten sie kennt (2 = auch "nicht mehr im Dienst")
            .put("v", 2)
            .put("updatedAt", JSONObject().put(".sv", "timestamp"))
            .toString()
        return when (CloudRest.put("users/$uid/devices/$fid", body)) {
            Outcome.OK -> {
                prefs.uploadedDevice = wanted
                prefs.uploadedDeviceAt = now
                // Das Handy hat eine neue Kennung bekommen: den alten Eintrag wegräumen.
                if (uploaded != null && uploaded != wanted && uploaded.startsWith("$uid/")) {
                    CloudRest.delete("users/$uid/devices/${uploaded.substringAfter('/')}")
                }
                true
            }
            Outcome.RETRY -> uploaded == wanted
            Outcome.DENIED -> {
                Log.w(TAG, "Geräte-Eintrag wurde vom Server nicht angenommen")
                true
            }
        }
    }
}

/** Holt den Abgleich nach, sobald wieder Internet da ist (auch wenn die App inzwischen beendet wurde). */
class PresenceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        if (PresenceSync.run(applicationContext)) Result.success() else Result.retry()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("PresenceSync", "Abgleich im Hintergrund fehlgeschlagen", e)
        Result.retry()
    }
}
