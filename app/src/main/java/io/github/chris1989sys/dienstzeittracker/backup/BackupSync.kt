package io.github.chris1989sys.dienstzeittracker.backup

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
import io.github.chris1989sys.dienstzeittracker.App
import io.github.chris1989sys.dienstzeittracker.core.Categories
import io.github.chris1989sys.dienstzeittracker.core.CategoryPrefs
import io.github.chris1989sys.dienstzeittracker.core.CategorySettings
import io.github.chris1989sys.dienstzeittracker.core.Tally
import io.github.chris1989sys.dienstzeittracker.core.TallyMath
import io.github.chris1989sys.dienstzeittracker.data.Shift
import io.github.chris1989sys.dienstzeittracker.data.ShiftDao
import io.github.chris1989sys.dienstzeittracker.friends.Cloud
import io.github.chris1989sys.dienstzeittracker.friends.CloudRest
import io.github.chris1989sys.dienstzeittracker.friends.CloudRest.Outcome
import io.github.chris1989sys.dienstzeittracker.friends.PresenceSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sicherung der Schichthistorie im Konto des Nutzers (/history/<uid>) – nur wenn er angemeldet ist.
 *
 * Maßgeblich bleibt die Datenbank auf dem Handy: Jede Schicht wird dort sofort gespeichert, mit
 * den Zeiten der Handy-Uhr im Moment der Eingabe. Der Abgleich liefert sie danach ins Konto –
 * gleich, oder später, sobald wieder Internet da ist (auch wenn die App inzwischen beendet
 * wurde; dafür sorgt Androids WorkManager). Jede Schicht trägt einen Merker, in welchem Konto sie
 * gesichert ist; ohne ihn gilt sie als „wartet auf Übertragung“.
 *
 * Übertragen wird erst, wenn der Nutzer von der Sicherung weiß ([BackupPrefs.informed]).
 *
 * Umgekehrt holt der Abgleich die Sicherung aufs Handy zurück: nach der Anmeldung (neues Handy,
 * Neuinstallation) und danach gelegentlich, damit auch Schichten aus der Web-App erscheinen.
 * Die Regeln dafür stehen in [BackupMath.plan].
 *
 * Mit den Schichten wandern auch die Einstellungen der Unterkategorien (/settings/<uid>, siehe
 * [CategoryPrefs]): Die jüngere Änderung gewinnt, gemessen an der Uhr des Geräts.
 */
object BackupSync {

    private const val TAG = "BackupSync"
    private const val WORK_NAME = "sicherung_abgleich"

    /** So viele Schichten gehen höchstens in einen Schreibzugriff. */
    private const val CHUNK = 200

    /** So oft wird die Sicherung höchstens aus dem Konto geholt (außer nach der Anmeldung). */
    private const val DOWNLOAD_EVERY_MS = 10 * 60 * 1000L

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val downloadWanted = AtomicBoolean(false)
    private val rejectedRetried = AtomicBoolean(false)

    private val _changes = MutableStateFlow(0)

    /** Zählt nach jedem Abgleich hoch, damit die Oberfläche den neuen Stand anzeigen kann. */
    val changes: StateFlow<Int> = _changes

    private val _restored = MutableStateFlow(0)

    /** Anzahl der Schichten, die aus dem Konto übernommen und noch nicht gemeldet wurden. */
    val restored: StateFlow<Int> = _restored

    /** Die Oberfläche hat die Meldung „… Schichten übernommen“ gezeigt. */
    fun restoredShown() {
        _restored.value = 0
    }

    /**
     * Abgleich anstoßen. Ohne Anmeldung passiert nichts. [download]: die Sicherung auf jeden
     * Fall auch aus dem Konto holen (nach der Anmeldung).
     */
    fun request(context: Context, download: Boolean = false) {
        val app = context.applicationContext
        try {
            if (Cloud.uid == null) return
            if (download) downloadWanted.set(true)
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
     * Ein Dienstende wurde zurückgenommen: Die Sicherung dieser Schicht soll wieder aus dem Konto.
     * (Nur vermerken – erledigt wird es beim nächsten Abgleich.)
     */
    fun noteUndone(context: Context, start: Long) {
        try {
            if (Cloud.uid == null) return
            BackupPrefs(context).addDelete(start)
        } catch (e: Exception) {
            Log.w(TAG, "Merker konnte nicht gesetzt werden", e)
        }
    }

    /**
     * Führt den Abgleich aus. Liefert false, wenn etwas offen geblieben ist und später noch
     * einmal versucht werden soll (kein Internet, Server nicht erreichbar).
     */
    suspend fun run(context: Context): Boolean = mutex.withLock {
        // Nicht mittendrin abbrechen: Ein angefangener Schreibzugriff soll zu Ende laufen.
        withContext(NonCancellable) {
            val done = sync(context.applicationContext)
            _changes.value += 1
            done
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
     * Nach dem Abmelden: Von diesem Handy wird nichts mehr übertragen. Die Sicherung bleibt im
     * Konto, die Merker an den Schichten bleiben (sie gelten je Konto).
     */
    fun signedOut(context: Context) {
        cancel(context)
        BackupPrefs(context).clear()
        CategoryPrefs(context).markForUpload()
        downloadWanted.set(false)
    }

    /**
     * Nach dem Löschen des Kontos: Nichts gilt mehr als gesichert. Die Schichten selbst bleiben
     * auf dem Handy; wer sich später wieder anmeldet, bekommt sie neu gesichert.
     */
    suspend fun forget(context: Context) {
        val app = context.applicationContext
        cancel(app)
        BackupPrefs(app).clear()
        CategoryPrefs(app).markForUpload()
        (app as App).database.shiftDao().clearAllBackupMarks()
        _restored.value = 0
        _changes.value += 1
    }

    /**
     * Wartet gerade etwas auf die Übertragung ins Konto – eine Schicht, ein zurückgenommenes
     * Dienstende oder der Status für Freunde? Ohne Anmeldung nie. (Für den Hinweis „Wird
     * synchronisiert, sobald Verbindung besteht“.)
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun pending(context: Context): Flow<Boolean> {
        val app = context.applicationContext
        val dao = (app as App).database.shiftDao()
        return Cloud.authState().flatMapLatest { uid ->
            if (uid == null) {
                flowOf(false)
            } else {
                combine(
                    dao.observeUnsaved(uid, BackupMath.rejectedMark(uid)),
                    dao.observeActive(),
                    changes,
                    PresenceSync.changes,
                ) { unsaved, _, _, _ ->
                    val prefs = BackupPrefs(app)
                    (prefs.informed && (unsaved > 0 || prefs.pendingDeletes.isNotEmpty() || CategoryPrefs(app).pendingUpload)) ||
                        PresenceSync.pending(app)
                }
            }
        }.distinctUntilChanged()
    }

    private fun enqueue(app: Context) {
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }

    private suspend fun sync(app: Context): Boolean {
        val uid = Cloud.uid ?: return true
        val dao = (app as App).database.shiftDao()
        val prefs = BackupPrefs(app)
        // Erst wenn der Nutzer von der Sicherung weiß (siehe BackupPrefs.informed).
        if (!prefs.informed) return true
        val now = System.currentTimeMillis()

        // Einmal je Start der App bekommen abgelehnte Einträge eine neue Chance (z. B. ging die
        // Uhr des Handys vor).
        if (rejectedRetried.compareAndSet(false, true)) dao.clearRejectedMarks()

        // 1. Zurückgenommene Dienstenden: die Sicherung dazu wieder entfernen. Ist die Schicht
        //    inzwischen erneut beendet, wird sie ohnehin gleich neu gesichert.
        val finishedStarts = dao.getFinished().map { it.startMillis }.toSet()
        for (start in prefs.pendingDeletes) {
            if (start !in finishedStarts &&
                CloudRest.delete("history/$uid/${BackupMath.key(start)}") == Outcome.RETRY
            ) {
                return false
            }
            prefs.removeDelete(start)
        }

        // 2. Was noch nicht im Konto ist, hochladen.
        if (!upload(dao, uid)) return false

        // 2b. Einstellungen der Unterkategorien: nach der Anmeldung und gelegentlich holen, eigene
        //     Änderungen hochladen.
        if (!syncCategories(app, uid, downloadWanted.get() || prefs.downloadDue(uid, now, DOWNLOAD_EVERY_MS))) return false

        // 3. Die Sicherung aus dem Konto holen (nach der Anmeldung sofort, sonst gelegentlich).
        val forced = downloadWanted.getAndSet(false)
        if (!forced && !prefs.downloadDue(uid, now, DOWNLOAD_EVERY_MS)) return true
        val answer = CloudRest.get("history/$uid")
        when (answer.outcome) {
            Outcome.RETRY -> {
                if (forced) downloadWanted.set(true)
                return false
            }
            Outcome.DENIED -> {
                Log.w(TAG, "Sicherung konnte nicht gelesen werden")
                return true
            }
            Outcome.OK -> Unit
        }
        // Inzwischen abgemeldet oder jemand anderes angemeldet: Diese Antwort gehört nicht hierher.
        if (Cloud.uid != uid) return true
        val remote = parse(answer.body, now)
        val local = dao.getAll().map {
            LocalShift(it.id, it.startMillis, it.endMillis, it.pannen, it.autoEnded, it.backupUid, it.tally())
        }
        val plan = BackupMath.plan(local, remote, uid)
        for (entry in plan.insert) {
            dao.insert(
                Shift(
                    startMillis = entry.start,
                    endMillis = entry.end,
                    pannen = entry.pannen,
                    autoEnded = entry.auto,
                    notifiedHalf = true,
                    notifiedLastHour = true,
                    notifiedSecondBreak = true,
                    backupUid = uid,
                ).withTally(entry.tally)
            )
        }
        for ((id, entry) in plan.update) {
            val t = Shift(startMillis = entry.start).withTally(entry.tally)
            dao.replaceFinished(id, entry.end, t.pannen, t.pannenDetail, t.batterien, t.mitglieder, t.mitgliederDetail, t.sepa, entry.auto)
        }
        for (id in plan.reupload) dao.clearBackupMark(id)
        prefs.markDownloaded(uid, now)
        if (plan.insert.isNotEmpty()) {
            _restored.value += plan.insert.size
            Log.i(TAG, "${plan.insert.size} Schicht(en) aus dem Konto übernommen")
        }
        return plan.reupload.isEmpty() || upload(dao, uid)
    }

    /** Lädt alle Schichten hoch, die noch nicht im Konto [uid] gesichert sind. */
    private suspend fun upload(dao: ShiftDao, uid: String): Boolean {
        val open = dao.getFinished().filter { BackupMath.needsUpload(it.backupUid, uid) }
        for (chunk in open.chunked(CHUNK)) {
            val body = JSONObject()
            for (shift in chunk) body.put(BackupMath.key(shift.startMillis), json(shift))
            when (CloudRest.patch("history/$uid", body.toString())) {
                Outcome.OK -> for (shift in chunk) mark(dao, shift, uid)
                Outcome.RETRY -> return false
                Outcome.DENIED -> {
                    // Einzeln, damit ein unbrauchbarer Eintrag die anderen nicht aufhält.
                    for (shift in chunk) {
                        val path = "history/$uid/${BackupMath.key(shift.startMillis)}"
                        when (CloudRest.put(path, json(shift).toString())) {
                            Outcome.OK -> mark(dao, shift, uid)
                            Outcome.RETRY -> return false
                            Outcome.DENIED -> {
                                Log.w(TAG, "Eine Schicht wurde vom Server nicht angenommen")
                                mark(dao, shift, BackupMath.rejectedMark(uid))
                            }
                        }
                    }
                }
            }
        }
        return true
    }

    /** Vermerkt die Sicherung – aber nur, wenn die Schicht seit dem Hochladen unverändert ist. */
    private suspend fun mark(dao: ShiftDao, shift: Shift, mark: String) {
        dao.markBackedUp(
            shift.id,
            shift.endMillis ?: return,
            shift.pannen,
            shift.pannenDetail,
            shift.batterien,
            shift.mitglieder,
            shift.mitgliederDetail,
            shift.sepa,
            mark,
        )
    }

    /** Eine Schicht, wie sie im Konto steht: leere Zähler werden weggelassen (wie in der Web-App). */
    private fun json(shift: Shift): JSONObject {
        val t = shift.tally()
        val entry = JSONObject()
            .put("start", shift.startMillis)
            .put("end", shift.endMillis)
            .put("pannen", BackupMath.pannenForBackup(t.pannen))
        if (t.pannenDetail.isNotEmpty()) entry.put("pannenDetail", JSONObject(t.pannenDetail.toMap()))
        if (t.batterien > 0) entry.put("batterien", t.batterien)
        if (t.mitglieder > 0) entry.put("mitglieder", t.mitglieder)
        if (t.mitgliederDetail.isNotEmpty()) entry.put("mitgliederDetail", JSONObject(t.mitgliederDetail.toMap()))
        if (t.sepa > 0) entry.put("sepa", t.sepa)
        if (shift.autoEnded) entry.put("auto", true)
        return entry
    }

    private fun detailOf(json: JSONObject?): Map<String, Int> {
        if (json == null) return emptyMap()
        val out = HashMap<String, Int>()
        for (key in json.keys()) out[key] = json.optInt(key, 0)
        return out
    }

    // ------------------------------------------------------------- Einstellungen (Unterkategorien)

    /**
     * Gleicht die Auswahl der Unterkategorien mit /settings/<uid> ab. [read]: auf jeden Fall aus
     * dem Konto lesen (nach der Anmeldung und gelegentlich); sonst nur, wenn eine eigene Änderung
     * hochzuladen ist – gelesen wird vorher immer, damit eine jüngere Änderung von einem anderen
     * Gerät gewinnt.
     */
    private suspend fun syncCategories(app: Context, uid: String, read: Boolean): Boolean {
        val categories = CategoryPrefs(app)
        if (!read && !categories.pendingUpload) return true
        val answer = CloudRest.get("settings/$uid")
        when (answer.outcome) {
            Outcome.RETRY -> return false
            Outcome.DENIED -> {
                Log.w(TAG, "Einstellungen konnten nicht gelesen werden")
                return true
            }
            Outcome.OK -> Unit
        }
        if (Cloud.uid != uid) return true
        val remote = parseSettings(answer.body)
        categories.applyRemote(remote?.first, remote?.second ?: 0L)
        if (!categories.pendingUpload) return true
        val value = categories.settings
        val at = categories.updatedAt
        return when (CloudRest.put("settings/$uid", settingsJson(value, at).toString())) {
            Outcome.OK -> {
                categories.confirm(value, at)
                true
            }
            Outcome.RETRY -> false
            Outcome.DENIED -> {
                Log.w(TAG, "Einstellungen wurden vom Server nicht angenommen")
                true
            }
        }
    }

    private fun parseSettings(body: String?): Pair<CategorySettings, Long>? {
        if (body.isNullOrBlank() || body.trim() == "null") return null
        val json = try {
            JSONObject(body)
        } catch (e: JSONException) {
            return null
        }
        fun keys(name: String): List<String> {
            val node = json.optJSONObject(name) ?: return emptyList()
            return node.keys().asSequence().filter { node.optBoolean(it, false) }.toList()
        }
        val at = json.optLong("updatedAt", 0L)
        if (at <= 0) return null
        val zaehler = json.optJSONObject("zaehler")
        // Mit Unterkategorien stehen alle neun (und SEPA) da; Version 1.7.0 hakte sie einzeln an.
        val arten = keys("mitglieder").any { it in Categories.MITGLIEDER } || json.optBoolean("sepa", false)
        return CategorySettings.of(
            pannen = keys("pannen"),
            batterien = zaehler?.optBoolean("batterien", false) == true,
            mitglieder = zaehler?.optBoolean("mitglieder", false) == true,
            mitgliederArten = arten,
        ) to at
    }

    /**
     * So stehen die Einstellungen im Konto (wie in der Web-App): "zaehler" = Batterien und
     * Mitgliedschaften auf der Startseite; mit Unterkategorien alle neun und SEPA – so verstehen
     * es auch Geräte mit Version 1.7.0.
     */
    private fun settingsJson(value: CategorySettings, at: Long): JSONObject {
        val json = JSONObject()
        if (value.pannen.isNotEmpty()) json.put("pannen", JSONObject(value.pannen.associateWith { true }))
        val zaehler = JSONObject()
        if (value.batterien) zaehler.put("batterien", true)
        if (value.mitglieder) zaehler.put("mitglieder", true)
        if (zaehler.length() > 0) json.put("zaehler", zaehler)
        if (value.mitgliederArten) {
            json.put("mitglieder", JSONObject(Categories.MITGLIEDER.associateWith { true }))
            json.put("sepa", true)
        }
        json.put("updatedAt", at)
        return json
    }

    /** Liest die Antwort des Servers; unbrauchbare Einträge werden übergangen. */
    private fun parse(body: String?, now: Long): List<RemoteShift> {
        if (body.isNullOrBlank() || body.trim() == "null") return emptyList()
        val all = try {
            JSONObject(body)
        } catch (e: JSONException) {
            Log.w(TAG, "Sicherung hat eine unerwartete Form")
            return emptyList()
        }
        val result = ArrayList<RemoteShift>()
        for (key in all.keys()) {
            val entry = all.optJSONObject(key) ?: continue
            val start = entry.optLong("start", -1)
            val end = entry.optLong("end", -1)
            val pannen = entry.optInt("pannen", -1)
            if (key != BackupMath.key(start) || !BackupMath.isValid(start, end, pannen, now)) continue
            val tally = TallyMath.normalize(
                Tally(
                    pannen = pannen,
                    pannenDetail = detailOf(entry.optJSONObject("pannenDetail")),
                    batterien = entry.optInt("batterien", 0),
                    mitglieder = entry.optInt("mitglieder", 0),
                    mitgliederDetail = detailOf(entry.optJSONObject("mitgliederDetail")),
                    sepa = entry.optInt("sepa", 0),
                )
            )
            result += RemoteShift(start, end, tally.pannen, entry.optBoolean("auto", false), tally)
        }
        return result
    }
}

/** Holt die Sicherung nach, sobald wieder Internet da ist (auch wenn die App inzwischen beendet wurde). */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = try {
        if (BackupSync.run(applicationContext)) Result.success() else Result.retry()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("BackupSync", "Sicherung im Hintergrund fehlgeschlagen", e)
        Result.retry()
    }
}
