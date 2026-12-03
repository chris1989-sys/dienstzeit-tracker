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
 * Empfängt die Push-Nachrichten "ein Freund ist in den Dienst gegangen" und (seit 1.7.3) "ein
 * Freund ist nicht mehr im Dienst" (Firebase Cloud Messaging); verarbeitet werden sie in [FriendPush].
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
        FriendPush.handle(applicationContext, message.data)
    }

    private companion object {
        const val TAG = "PushService"
    }
}

/**
 * Die Daten einer Push-Nachricht "Freund im Dienst" bzw. "nicht mehr im Dienst" – daraus wird
 * (oder nicht) eine Benachrichtigung. Im Test-Bau lässt sich das auch ohne Google nachstellen.
 */
object FriendPush {
    const val TYPE_FRIEND_ON_DUTY = "friendOnDuty"
    const val TYPE_FRIEND_OFF_DUTY = "friendOffDuty"

    fun handle(context: Context, data: Map<String, String>) {
        val type = data["type"]
        if (type != TYPE_FRIEND_ON_DUTY && type != TYPE_FRIEND_OFF_DUTY) return

        // Nur für das Konto anzeigen, das hier gerade angemeldet ist.
        val me = Cloud.uid ?: return
        if (data["to"] != me) return
        val prefs = FriendsPrefs(context)
        if (!prefs.registered) return

        val friendUid = data["uid"]?.takeIf { it.isNotEmpty() } ?: return
        val since = data["since"]?.toLongOrNull() ?: return
        val name = FriendsMath.cleanName(data["name"].orEmpty())

        val now = System.currentTimeMillis()
        val ownShiftStart = runBlocking { (context.applicationContext as App).database.shiftDao().getActive()?.startMillis }
        val selfOnDuty = FriendsMath.isOnDuty(ownShiftStart, now)
        if (type == TYPE_FRIEND_ON_DUTY) {
            if (!FriendsMath.shouldNotify(prefs.notifyMode, selfOnDuty, since, prefs.lastNotified(friendUid), now)) return
            prefs.setLastNotified(friendUid, since)
            prefs.setLastOffNotified(friendUid, 0L)
            FriendNotifications.showOnDuty(context, friendUid, name, since, now)
        } else {
            val until = data["until"]?.toLongOrNull() ?: return
            if (!FriendsMath.shouldNotifyOffDuty(prefs.notifyMode, selfOnDuty, since, until, prefs.lastOffNotified(friendUid), now)) return
            prefs.setLastOffNotified(friendUid, since)
            // Taucht derselbe Dienst wieder auf (wieder sichtbar), wird er wieder gemeldet.
            prefs.setLastNotified(friendUid, 0L)
            FriendNotifications.showOffDuty(context, friendUid, name, since, until)
        }
    }
}

/**
 * Benachrichtigungen "… ist im Dienst" / "… ist nicht mehr im Dienst" samt eigener Kategorie in
 * den Android-Einstellungen. Je Freund eine Meldung: die neuere ersetzt die ältere.
 */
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
        val title = if (name.isEmpty()) {
            context.getString(R.string.friends_notif_title_unknown)
        } else {
            context.getString(R.string.friends_notif_title, name)
        }
        val text = context.getString(R.string.friends_notif_text, ShiftFormat.time(since))
        // Spätestens 10:45 Stunden nach Beginn ist der Dienst vorbei – dann verschwindet auch die Meldung.
        post(context, friendUid, title, text, (since + ShiftMath.AUTO_END_MS - now).coerceAtLeast(ShiftMath.MINUTE_MS))
    }

    /** "… ist nicht mehr im Dienst" (Dienstende oder unsichtbar geschaltet) – ersetzt "… ist im Dienst". */
    fun showOffDuty(context: Context, friendUid: String, name: String, since: Long, until: Long) {
        val title = if (name.isEmpty()) {
            context.getString(R.string.friends_notif_off_title_unknown)
        } else {
            context.getString(R.string.friends_notif_off_title, name)
        }
        val text = context.getString(R.string.friends_notif_off_text, ShiftFormat.time(since), ShiftFormat.time(until))
        post(context, friendUid, title, text, OFF_DUTY_SHOW_MS)
    }

    private fun post(context: Context, friendUid: String, title: String, text: String, timeoutMs: Long) {
        createChannel(context)
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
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
            .setTimeoutAfter(timeoutMs)
            .setContentIntent(open)
            .build()
        try {
            // Je Freund eine Meldung; eine neuere ersetzt die ältere.
            manager.notify(friendUid, ID, notification)
        } catch (e: SecurityException) {
            // Berechtigung wurde in genau diesem Moment entzogen – dann eben keine Meldung.
        }
    }

    /** So lange bleibt "… ist nicht mehr im Dienst" stehen, wenn niemand sie wegwischt. */
    private const val OFF_DUTY_SHOW_MS = 8 * 60 * 60 * 1000L

    /** Alle Freundes-Meldungen entfernen (nach Abmelden oder Löschen des Kontos). */
    fun cancelAll(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.activeNotifications
            .filter { it.id == ID && it.tag != null }
            .forEach { manager.cancel(it.tag, it.id) }
    }
}
