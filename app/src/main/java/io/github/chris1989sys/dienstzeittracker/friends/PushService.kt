package io.github.chris1989sys.dienstzeittracker.friends

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.TaskStackBuilder
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import io.github.chris1989sys.dienstzeittracker.App
import io.github.chris1989sys.dienstzeittracker.R
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.ui.FriendsActivity
import io.github.chris1989sys.dienstzeittracker.ui.ShiftFormat
import kotlinx.coroutines.runBlocking

/**
 * Empfängt die Push-Nachricht "ein Freund ist in den Dienst gegangen" (Firebase Cloud Messaging).
 *
 * Die Nachricht enthält nur Daten. Ob daraus eine Benachrichtigung wird, entscheidet dieses
 * Handy: Bei der Einstellung "Nur wenn ich selbst im Dienst bin" weiß nur das Handy, ob gerade
 * eine Schicht läuft – wer unsichtbar im Dienst ist, steht ja in keiner Datenbank.
 *
 * Die Adresse des Handys ist die Installations-Kennung: Sie kommt über [onRegistered], das
 * frühere onNewToken() wird dabei nicht mehr aufgerufen (daher die Lint-Ausnahme).
 */
@SuppressLint("MissingFirebaseInstanceTokenRefresh")
class PushService : FirebaseMessagingService() {

    /**
     * Firebase meldet die Kennung, unter der dieses Handy Push-Nachrichten empfängt
     * (Installations-Kennung, FID) – nach der Registrierung und immer, wenn sie sich ändert.
     */
    override fun onRegistered(installationId: String) {
        val prefs = FriendsPrefs(this)
        if (Cloud.uid == null || !prefs.registered) {
            // Auf diesem Handy ist die Funktion gar nicht eingerichtet (etwa nach dem
            // Zurückspielen einer Sicherung, in der die Registrierung noch eingeschaltet war):
            // Dann soll es auch nicht bei Googles Push-Dienst angemeldet sein.
            try {
                val messaging = FirebaseMessaging.getInstance()
                messaging.isAutoInitEnabled = false
                messaging.unregister()
            } catch (e: Exception) {
                Log.w(TAG, "Abmelden vom Push-Dienst nicht möglich", e)
            }
            return
        }
        if (prefs.pushId == installationId) return
        prefs.pushId = installationId
        // In der Datenbank nachziehen (ohne Anmeldung passiert dabei nichts).
        PresenceSync.request(applicationContext)
    }

    override fun onUnregistered(installationId: String) {
        val prefs = FriendsPrefs(this)
        if (prefs.pushId == installationId) prefs.pushId = null
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        if (data["type"] != TYPE_FRIEND_ON_DUTY) return

        // Nur für das Konto anzeigen, das hier gerade angemeldet ist.
        val me = Cloud.uid ?: return
        if (data["to"] != me) return
        val prefs = FriendsPrefs(this)
        if (!prefs.registered) return

        val friendUid = data["uid"]?.takeIf { it.isNotEmpty() } ?: return
        val since = data["since"]?.toLongOrNull() ?: return
        val name = FriendsMath.cleanName(data["name"].orEmpty())

        val now = System.currentTimeMillis()
        val ownShiftStart = runBlocking { (applicationContext as App).database.shiftDao().getActive()?.startMillis }
        val selfOnDuty = FriendsMath.isOnDuty(ownShiftStart, now)
        if (!FriendsMath.shouldNotify(prefs.notifyMode, selfOnDuty, since, prefs.lastNotified(friendUid), now)) return

        prefs.setLastNotified(friendUid, since)
        FriendNotifications.showOnDuty(this, friendUid, name, since, now)
    }

    private companion object {
        const val TAG = "PushService"
        const val TYPE_FRIEND_ON_DUTY = "friendOnDuty"
    }
}

/** Benachrichtigung "… ist im Dienst" samt eigener Kategorie in den Android-Einstellungen. */
object FriendNotifications {

    private const val CHANNEL = "freunde"
    private const val ID = 20
    private const val REQUEST_OPEN = 300

    /** Legt die Kategorie an. Erst beim Einrichten der Funktion, damit sie sonst niemand sieht. */
    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(R.string.channel_friends_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.channel_friends_desc)
        }
        manager.createNotificationChannel(channel)
    }

    fun showOnDuty(context: Context, friendUid: String, name: String, since: Long, now: Long) {
        createChannel(context)
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return

        val title = if (name.isEmpty()) {
            context.getString(R.string.friends_notif_title_unknown)
        } else {
            context.getString(R.string.friends_notif_title, name)
        }
        val text = context.getString(R.string.friends_notif_text, ShiftFormat.time(since))
        val open = TaskStackBuilder.create(context)
            .addNextIntentWithParentStack(Intent(context, FriendsActivity::class.java))
            .getPendingIntent(REQUEST_OPEN, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setColor(ContextCompat.getColor(context, R.color.brand_yellow))
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            // Spätestens 10:45 Stunden nach Beginn ist der Dienst vorbei – dann verschwindet auch die Meldung.
            .setTimeoutAfter((since + ShiftMath.AUTO_END_MS - now).coerceAtLeast(ShiftMath.MINUTE_MS))
            .setContentIntent(open)
            .build()
        try {
            // Je Freund eine Meldung; eine neuere ersetzt die ältere.
            manager.notify(friendUid, ID, notification)
        } catch (e: SecurityException) {
            // Berechtigung wurde in genau diesem Moment entzogen – dann eben keine Meldung.
        }
    }

    /** Alle Freundes-Meldungen entfernen (nach Abmelden oder Löschen des Kontos). */
    fun cancelAll(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications
            .filter { it.id == ID && it.tag != null }
            .forEach { manager.cancel(it.tag, it.id) }
    }
}
