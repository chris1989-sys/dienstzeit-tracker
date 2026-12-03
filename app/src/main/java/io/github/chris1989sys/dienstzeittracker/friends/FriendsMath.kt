package io.github.chris1989sys.dienstzeittracker.friends

import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import java.util.Base64
import kotlin.random.Random

/** Wann man über den Dienstbeginn eines Freundes benachrichtigt werden möchte. */
enum class NotifyMode(val key: String) {
    OFF("off"),
    ALWAYS("always"),
    ON_DUTY("onDuty");

    companion object {
        fun fromKey(key: String?): NotifyMode = entries.firstOrNull { it.key == key } ?: ALWAYS
    }
}

/** Reine Regeln der Funktion "Freunde im Dienst" – ohne Android und ohne Firebase, damit sie testbar sind. */
object FriendsMath {

    const val NAME_MAX = 30

    /** Toleranz zwischen der Uhr des Handys und der des Servers. */
    const val CLOCK_SKEW_MS = 15 * ShiftMath.MINUTE_MS

    private val codePattern = Regex("^[1-9][0-9]{5}$")

    /** Freundescode: sechs Ziffern, keine führende Null. */
    fun isValidCode(code: String): Boolean = codePattern.matches(code)

    fun randomCode(random: Random = Random.Default): String = random.nextInt(100_000, 1_000_000).toString()

    /** Eingabe aufräumen: nur Ziffern behalten ("123 456" oder "123-456" werden zu "123456"). */
    fun normalizeCode(input: String): String = input.filter { it.isDigit() }

    /** "123456" -> "123 456" (besser lesbar und diktierbar). */
    fun formatCode(code: String): String = if (code.length == 6) code.substring(0, 3) + " " + code.substring(3) else code

    /** Anzeigename aufräumen: Leerraum außen weg, innen zusammenfassen, höchstens [NAME_MAX] Zeichen. */
    fun cleanName(input: String): String =
        input.trim().replace(Regex("\\s+"), " ").take(NAME_MAX).trim()

    fun isValidName(name: String): Boolean = name.isNotEmpty() && name.length <= NAME_MAX

    /**
     * Angaben zur Person, die bei der Anmeldung nicht abgefragt werden – und nicht ankommen dürfen:
     * alles, was der Anmelde-Standard (OpenID Connect) über einen Menschen vorsieht, dazu "hd"
     * (bei Google die Organisation eines Firmenkontos).
     */
    private val personalClaimNames = listOf(
        "email", "name", "given_name", "family_name", "middle_name", "nickname", "preferred_username",
        "picture", "profile", "website", "gender", "birthdate", "zoneinfo", "locale", "phone_number",
        "address", "hd",
    )

    /**
     * Prüft ein Google-ID-Token, bevor es an Firebase weitergegeben wird (Firebase speichert, was
     * darin steht). Ergebnis: die Angaben zur Person, die es entgegen der Anfrage enthält – eine
     * leere Liste heißt "nur die Kennnummer". null, wenn sich das Token nicht lesen lässt.
     */
    fun personalClaims(idToken: String): List<String>? {
        val parts = idToken.split('.')
        if (parts.size != 3) return null
        val payload = try {
            String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8).trim()
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (!payload.startsWith("{") || !payload.endsWith("}")) return null
        // Schlüssel der obersten Ebene stehen als "name": im Text; in Werten wären die
        // Anführungszeichen maskiert und passen deshalb nicht auf das Muster.
        return personalClaimNames.filter { Regex("\"" + it + "\"\\s*:").containsMatchIn(payload) }
    }

    /**
     * Ist jemand mit Dienstbeginn [since] jetzt im Dienst? Ein Dienst endet spätestens 10:45 Stunden
     * nach Beginn von selbst – ältere Einträge gelten als beendet, auch wenn sie noch in der
     * Datenbank stehen (z. B. weil das Handy beim Dienstende aus war).
     */
    fun isOnDuty(since: Long?, now: Long): Boolean =
        since != null && since > now - ShiftMath.AUTO_END_MS && since <= now + ShiftMath.START_FUTURE_MS + CLOCK_SKEW_MS

    /** Ausblick zu einem Freund im Dienst, siehe [dutyOutlook]. [minutes] = Restzeit bzw. Überstunden. */
    data class Outlook(val endMillis: Long, val overtime: Boolean, val minutes: Long)

    /**
     * Wann hat ein Freund mit Dienstbeginn [since] voraussichtlich Feierabend (100 % = 8 Stunden
     * nach Dienstbeginn, die Pause ist darin enthalten), und wie lange dauert das noch – danach:
     * seit wann macht er Überstunden? Gerechnet wird in ganzen Minuten der Uhr, damit die Restzeit
     * zu den angezeigten Uhrzeiten passt.
     */
    fun dutyOutlook(since: Long, now: Long): Outlook {
        val end = since + ShiftMath.TARGET_MS
        val minutes = Math.floorDiv(end, ShiftMath.MINUTE_MS) - Math.floorDiv(now, ShiftMath.MINUTE_MS)
        return if (minutes > 0) Outlook(end, overtime = false, minutes = minutes) else Outlook(end, overtime = true, minutes = -minutes)
    }

    /**
     * Was soll für mich in der Datenbank stehen? Dienstbeginn der laufenden Schicht, wenn ich
     * im Dienst UND für Freunde sichtbar bin – sonst nichts (null = Eintrag entfernen).
     */
    fun desiredStatus(visible: Boolean, activeShiftStart: Long?, now: Long): Long? {
        if (!visible || activeShiftStart == null) return null
        return if (isOnDuty(activeShiftStart, now)) activeShiftStart else null
    }

    /**
     * Freunde für die Anzeige ordnen: wer im Dienst ist zuerst (wer am längsten im Dienst ist
     * ganz oben), danach alle anderen nach Namen.
     */
    fun <T> sortForDisplay(items: List<T>, now: Long, since: (T) -> Long?, name: (T) -> String?): List<T> =
        items.sortedWith(
            compareBy<T> { if (isOnDuty(since(it), now)) 0 else 1 }
                .thenBy { if (isOnDuty(since(it), now)) since(it) ?: 0L else 0L }
                .thenBy { name(it).orEmpty().lowercase() }
        )

    /**
     * Soll eine eingetroffene Meldung "Freund ist im Dienst" angezeigt werden?
     * [lastNotifiedSince] verhindert, dass derselbe Dienst zweimal gemeldet wird.
     */
    fun shouldNotify(
        mode: NotifyMode,
        selfOnDuty: Boolean,
        since: Long,
        lastNotifiedSince: Long,
        now: Long,
    ): Boolean {
        if (!isOnDuty(since, now)) return false
        if (since == lastNotifiedSince) return false
        return when (mode) {
            NotifyMode.OFF -> false
            NotifyMode.ALWAYS -> true
            NotifyMode.ON_DUTY -> selfOnDuty
        }
    }

    /** Eine Meldung "nicht mehr im Dienst", die so spät ankommt, ist überholt. */
    const val OFF_DUTY_NOTIFY_MAX_MS = 2 * 60 * 60 * 1000L

    /**
     * Soll eine eingetroffene Meldung "Freund ist nicht mehr im Dienst" angezeigt werden? Dieselbe
     * Einstellung wie bei "im Dienst"; [lastOffSince] verhindert, dass dasselbe Dienstende zweimal
     * gemeldet wird.
     */
    fun shouldNotifyOffDuty(
        mode: NotifyMode,
        selfOnDuty: Boolean,
        since: Long,
        until: Long,
        lastOffSince: Long,
        now: Long,
    ): Boolean {
        if (since == lastOffSince) return false
        if (now - until > OFF_DUTY_NOTIFY_MAX_MS) return false
        return when (mode) {
            NotifyMode.OFF -> false
            NotifyMode.ALWAYS -> true
            NotifyMode.ON_DUTY -> selfOnDuty
        }
    }
}
