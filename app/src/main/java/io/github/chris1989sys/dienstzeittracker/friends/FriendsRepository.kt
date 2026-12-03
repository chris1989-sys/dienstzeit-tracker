package io.github.chris1989sys.dienstzeittracker.friends

import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseException
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.ServerValue
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Eigenes Konto, wie es in der Datenbank steht. */
data class Account(
    val uid: String,
    val code: String?,
    val name: String?,
    val notify: NotifyMode,
    val visible: Boolean?,
    /** Codes, an die eine noch offene Anfrage geschickt wurde. */
    val outgoing: List<String>,
) {
    /** Erst mit Code und Name ist das Konto eingerichtet. */
    val complete: Boolean get() = code != null && !name.isNullOrEmpty()
}

/** Bestätigter Freund. [since] = Dienstbeginn, falls er gerade sichtbar im Dienst ist. */
data class Friend(val uid: String, val name: String?, val since: Long?)

/** Anfrage, die an meinen Code geschickt wurde. */
data class IncomingRequest(val fromUid: String, val name: String, val code: String, val ts: Long)

/** Das Ziel einer Anfrage gibt es nicht – oder man ist mit ihm schon befreundet. */
class RequestRejectedException : Exception()

/**
 * Lese- und Schreibzugriffe der Oberfläche auf die Datenbank. Der Aufbau der Daten und die
 * Regeln dazu sind in docs/FREUNDE-BACKEND.md beschrieben – hier steht nur die Android-Seite.
 */
class FriendsRepository {

    private val root: DatabaseReference get() = Cloud.database.reference

    // ------------------------------------------------------------------ Beobachten

    fun observeAccount(uid: String): Flow<Account> = combine(
        root.child("users").child(uid).values(),
        root.child("profiles").child(uid).child("name").values(),
    ) { user, name -> account(uid, user, name) }

    /** Liest das eigene Konto ein einziges Mal (ohne es weiter zu beobachten). */
    suspend fun loadAccount(uid: String): Account = account(
        uid,
        read(root.child("users").child(uid)),
        read(root.child("profiles").child(uid).child("name")),
    )

    private fun account(uid: String, user: DataSnapshot, name: DataSnapshot) = Account(
        uid = uid,
        code = user.child("code").value as? String,
        name = name.value as? String,
        notify = NotifyMode.fromKey(user.child("notify").value as? String),
        visible = user.child("visible").value as? Boolean,
        outgoing = user.child("outgoing").children.mapNotNull { it.key }.sorted(),
    )

    /** Eingang der Anfragen an meinen Code. */
    fun observeIncoming(code: String): Flow<List<IncomingRequest>> =
        root.child("requests").child(code).values().map { snapshot ->
            snapshot.children.mapNotNull { child ->
                val from = child.key ?: return@mapNotNull null
                IncomingRequest(
                    fromUid = from,
                    name = child.child("name").value as? String ?: return@mapNotNull null,
                    code = child.child("code").value as? String ?: return@mapNotNull null,
                    ts = (child.child("ts").value as? Number)?.toLong() ?: 0L,
                )
            }.sortedBy { it.ts }
        }

    /**
     * Freundesliste mit Name und Status. Die Liste der Freunde liegt beim Nutzer selbst; Name
     * und Status jedes Freundes werden einzeln gelesen (einen Sammelzugriff gibt es bewusst nicht).
     */
    fun observeFriends(uid: String): Flow<List<Friend>> = callbackFlow {
        val names = HashMap<String, String?>()
        val since = HashMap<String, Long?>()
        val detachers = HashMap<String, () -> Unit>()
        var ids: Set<String> = emptySet()

        fun emit() {
            trySend(ids.map { Friend(it, names[it], since[it]) })
        }

        fun attach(friend: String) {
            val nameRef = root.child("profiles").child(friend).child("name")
            val statusRef = root.child("status").child(friend)
            val nameListener = nameRef.addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    names[friend] = snapshot.value as? String
                    emit()
                }

                // Kommt, wenn die Freundschaft gerade gelöst wurde – die Liste räumt gleich auf.
                override fun onCancelled(error: DatabaseError) = Unit
            })
            val statusListener = statusRef.addValueEventListener(object : ValueEventListener {
                override fun onDataChange(snapshot: DataSnapshot) {
                    val onDuty = snapshot.child("state").value == "onDuty"
                    since[friend] = if (onDuty) (snapshot.child("since").value as? Number)?.toLong() else null
                    emit()
                }

                override fun onCancelled(error: DatabaseError) = Unit
            })
            detachers[friend] = {
                nameRef.removeEventListener(nameListener)
                statusRef.removeEventListener(statusListener)
            }
        }

        fun detach(friend: String) {
            detachers.remove(friend)?.invoke()
            names.remove(friend)
            since.remove(friend)
        }

        val listRef = root.child("friends").child(uid)
        val listListener = listRef.addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val now = snapshot.children.filter { it.value == true }.mapNotNull { it.key }.toSet()
                (ids - now).forEach { detach(it) }
                val added = now - ids
                ids = now
                added.forEach { attach(it) }
                emit()
            }

            override fun onCancelled(error: DatabaseError) {
                close(error.toException())
            }
        })

        awaitClose {
            listRef.removeEventListener(listListener)
            detachers.values.forEach { it() }
            detachers.clear()
        }
    }

    /** true, solange die App mit der Datenbank verbunden ist. */
    fun observeConnected(): Flow<Boolean> =
        Cloud.database.getReference(".info/connected").values().map { it.value == true }

    // ------------------------------------------------------------------ Konto

    /**
     * Richtet das Konto ein: zufälligen freien Freundescode reservieren, Name und Einstellungen
     * speichern – alles in einem Schritt. Ist der gewürfelte Code vergeben, lehnt die Datenbank
     * ab und es wird neu gewürfelt.
     */
    suspend fun createAccount(uid: String, name: String, visible: Boolean, notify: NotifyMode): String {
        var lastError: Exception? = null
        repeat(CODE_ATTEMPTS) {
            val code = FriendsMath.randomCode()
            try {
                write(
                    mapOf(
                        "codes/$code" to uid,
                        "users/$uid/code" to code,
                        "users/$uid/notify" to notify.key,
                        "users/$uid/visible" to visible,
                        "profiles/$uid/name" to name,
                    )
                )
                return code
            } catch (e: DatabaseException) {
                if (!e.isPermissionDenied()) throw e
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Kein freier Code gefunden")
    }

    suspend fun setName(uid: String, name: String) = write(mapOf("profiles/$uid/name" to name))

    suspend fun setNotify(uid: String, mode: NotifyMode) = write(mapOf("users/$uid/notify" to mode.key))

    suspend fun setVisible(uid: String, visible: Boolean) = write(mapOf("users/$uid/visible" to visible))

    // ------------------------------------------------------------------ Anfragen und Freunde

    /**
     * Schickt eine Anfrage an den Inhaber von [targetCode]. Wem der Code gehört, erfährt man
     * dabei nicht. Wirft [RequestRejectedException], wenn es den Code nicht gibt oder man mit
     * dem Inhaber schon befreundet ist.
     */
    suspend fun sendRequest(account: Account, targetCode: String) {
        val uid = account.uid
        try {
            write(
                mapOf(
                    "requests/$targetCode/$uid" to mapOf(
                        "name" to account.name,
                        "code" to account.code,
                        "ts" to ServerValue.TIMESTAMP,
                    ),
                    "users/$uid/outgoing/$targetCode" to ServerValue.TIMESTAMP,
                )
            )
        } catch (e: DatabaseException) {
            if (e.isPermissionDenied()) throw RequestRejectedException()
            throw e
        }
    }

    /** Eigene, noch offene Anfrage zurückziehen. */
    suspend fun cancelRequest(uid: String, targetCode: String) = write(
        mapOf(
            "requests/$targetCode/$uid" to null,
            "users/$uid/outgoing/$targetCode" to null,
        )
    )

    /** Anfrage annehmen: Die Freundschaft entsteht in beide Richtungen zugleich. */
    suspend fun accept(account: Account, request: IncomingRequest) {
        val uid = account.uid
        val changes = mutableMapOf<String, Any?>(
            "friends/$uid/${request.fromUid}" to true,
            "friends/${request.fromUid}/$uid" to true,
            "requests/${account.code}/${request.fromUid}" to null,
        )
        // Hatte ich derselben Person auch eine Anfrage geschickt, ist die damit erledigt.
        if (request.code in account.outgoing) {
            changes["requests/${request.code}/$uid"] = null
            changes["users/$uid/outgoing/${request.code}"] = null
        }
        write(changes)
    }

    suspend fun decline(account: Account, request: IncomingRequest) =
        write(mapOf("requests/${account.code}/${request.fromUid}" to null))

    /** Freundschaft lösen – verschwindet auf beiden Seiten. */
    suspend fun removeFriend(uid: String, friendUid: String) = write(
        mapOf(
            "friends/$uid/$friendUid" to null,
            "friends/$friendUid/$uid" to null,
        )
    )

    /**
     * Liegt meine Anfrage an [targetCode] noch vor? Sobald sie angenommen oder abgelehnt wurde,
     * gibt es sie nicht mehr (welches von beiden, erfährt man bewusst nicht).
     */
    fun observeRequestOpen(uid: String, targetCode: String): Flow<Boolean> =
        root.child("requests").child(targetCode).child(uid).values().map { it.exists() }

    /** Eintrag aus der Merkliste eigener Anfragen streichen (die Anfrage ist erledigt). */
    suspend fun forgetOutgoing(uid: String, targetCode: String) =
        write(mapOf("users/$uid/outgoing/$targetCode" to null))

    // ------------------------------------------------------------------ Konto löschen

    /**
     * Entfernt alles, was dem Nutzer in der Datenbank gehört: Status, Name, Einstellungen samt
     * Geräte-Einträgen, Freundescode, alle Freundschaften (auf beiden Seiten), offene Anfragen
     * in beide Richtungen, die Sicherung der Schichten und einen laufenden Dienst der Web-App.
     * Das Anmeldekonto selbst löscht der Aufrufer danach.
     */
    suspend fun deleteAccountData(uid: String) {
        val user = read(root.child("users").child(uid))
        val code = user.child("code").value as? String
        val outgoing = user.child("outgoing").children.mapNotNull { it.key }

        val changes = mutableMapOf<String, Any?>(
            "status/$uid" to null,
            "profiles/$uid" to null,
            "users/$uid" to null,
            "history/$uid" to null,
            "settings/$uid" to null,
            "shift/$uid" to null,
        )
        if (code != null) {
            changes["codes/$code"] = null
            changes["requests/$code"] = null
        }
        outgoing.forEach { changes["requests/$it/$uid"] = null }
        friendIds(uid).forEach {
            changes["friends/$uid/$it"] = null
            changes["friends/$it/$uid"] = null
        }
        write(changes)

        // Falls genau in diesem Moment jemand eine meiner Anfragen angenommen hat.
        val late = friendIds(uid)
        if (late.isNotEmpty()) {
            write(late.flatMap { listOf("friends/$uid/$it" to null, "friends/$it/$uid" to null) }.toMap())
        }
    }

    private suspend fun friendIds(uid: String): List<String> =
        read(root.child("friends").child(uid)).children.mapNotNull { it.key }

    // ------------------------------------------------------------------ Hilfen

    /** Schreibt mehrere Stellen in einem Schritt (alles oder nichts). */
    private suspend fun write(changes: Map<String, Any?>) {
        val done = withTimeoutOrNull(TIMEOUT_MS) {
            root.updateChildren(changes).await()
            true
        }
        if (done == null) {
            // Ohne Verbindung würde die Änderung sonst irgendwann später doch noch abgeschickt,
            // obwohl die App längst "hat nicht geklappt" gemeldet hat.
            Cloud.database.purgeOutstandingWrites()
            throw IOException("Zeitüberschreitung beim Schreiben")
        }
    }

    private suspend fun read(ref: DatabaseReference): DataSnapshot =
        withTimeoutOrNull(TIMEOUT_MS) { ref.get().await() } ?: throw IOException("Zeitüberschreitung beim Lesen")

    private fun DatabaseReference.values(): Flow<DataSnapshot> = callbackFlow {
        val listener = addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                trySend(snapshot)
            }

            override fun onCancelled(error: DatabaseError) {
                close(error.toException())
            }
        })
        awaitClose { removeEventListener(listener) }
    }

    private fun DatabaseException.isPermissionDenied(): Boolean =
        message?.contains("Permission denied", ignoreCase = true) == true

    private companion object {
        const val CODE_ATTEMPTS = 5

        /** Ohne Netz warten Schreibzugriffe sonst endlos. */
        const val TIMEOUT_MS = 20_000L
    }
}
