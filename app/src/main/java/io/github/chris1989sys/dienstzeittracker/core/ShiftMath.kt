package io.github.chris1989sys.dienstzeittracker.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import kotlin.math.abs

/** Reine Rechenregeln der Schicht – ohne Android, damit sie einfach testbar sind. */
object ShiftMath {
    const val MINUTE_MS = 60_000L

    /** 100 % = 8 Stunden (die 30 Minuten Pause sind darin schon enthalten). */
    const val TARGET_MIN = 480L

    /** Hinweis "Die Hälfte hast du geschafft". */
    const val HALF_MIN = 240L

    /** Hinweis "Nur noch 1 Stunde". */
    const val LAST_HOUR_MIN = 420L

    /** Erinnerung an die zweite Pause: 8:45 Stunden nach Dienstbeginn. */
    const val SECOND_BREAK_MIN = 525L

    /** Danach käme sie zu spät: 9 Stunden Arbeitszeit sind 9:30 Stunden nach Dienstbeginn erreicht. */
    const val SECOND_BREAK_UNTIL_MIN = 570L

    /**
     * Automatisches Dienstende nach 10 Stunden Arbeitszeit. Gezählt wird ab Dienstbeginn, also samt
     * Pausen (30 Minuten bis 9 Stunden Arbeitszeit, 45 Minuten darüber): 10:00 + 0:45 = 10:45 Stunden.
     */
    const val AUTO_END_MIN = 645L

    const val TARGET_MS = TARGET_MIN * MINUTE_MS
    const val HALF_MS = HALF_MIN * MINUTE_MS
    const val LAST_HOUR_MS = LAST_HOUR_MIN * MINUTE_MS
    const val SECOND_BREAK_MS = SECOND_BREAK_MIN * MINUTE_MS
    const val SECOND_BREAK_UNTIL_MS = SECOND_BREAK_UNTIL_MIN * MINUTE_MS
    const val AUTO_END_MS = AUTO_END_MIN * MINUTE_MS

    /**
     * Den Dienstbeginn kann man beim Start auf die nächste volle oder halbe Stunde aufrunden –
     * er liegt dann bis zu 30 Minuten in der Zukunft.
     */
    const val START_FUTURE_MS = 30 * MINUTE_MS

    /** So weit zurück lässt sich der Dienstbeginn höchstens legen – sonst wäre der Dienst schon vorbei. */
    const val START_PAST_MS = AUTO_END_MS - MINUTE_MS

    fun elapsedMs(startMillis: Long, nowMillis: Long): Long = (nowMillis - startMillis).coerceAtLeast(0L)

    /** Prozent von 8 Stunden, abgerundet. Darf über 100 gehen (Überstunden). */
    fun percent(elapsedMs: Long): Int = (elapsedMs.coerceAtLeast(0L) * 100L / TARGET_MS).toInt()

    /** Füllstand des Balkens: 0..1, bleibt bei 100 % stehen. */
    fun barFraction(elapsedMs: Long): Float = (elapsedMs.toFloat() / TARGET_MS.toFloat()).coerceIn(0f, 1f)

    /** Ab 100 % wechselt der Balken die Farbe. */
    fun isOvertime(elapsedMs: Long): Boolean = elapsedMs >= TARGET_MS

    /** Dauer als "8:05" (Stunden:Minuten). */
    fun formatDuration(ms: Long): String {
        val totalMin = ms.coerceAtLeast(0L) / MINUTE_MS
        return String.format(Locale.GERMANY, "%d:%02d", totalMin / 60, totalMin % 60)
    }

    /**
     * Ergebnis einer Prüfung des laufenden Dienstes.
     * "mark" = Schwelle ist erreicht und wird als erledigt gespeichert,
     * "send" = die Benachrichtigung wird auch wirklich gezeigt.
     */
    data class Tick(
        val autoEnd: Boolean,
        val markHalf: Boolean,
        val sendHalf: Boolean,
        val markLastHour: Boolean,
        val sendLastHour: Boolean,
        val markSecondBreak: Boolean,
        val sendSecondBreak: Boolean,
    )

    /**
     * Entscheidet, was bei [elapsedMs] seit Dienstbeginn zu tun ist.
     * Veraltete Hinweise (z. B. Handy war lange aus) werden nur abgehakt, nicht mehr gezeigt:
     * "Halbzeit" nicht mehr ab 420 Minuten, "Nur noch 1 Stunde" nicht mehr ab 100 %, die zweite
     * Pause nicht mehr ab 9:30 Stunden.
     */
    fun evaluate(
        elapsedMs: Long,
        notifiedHalf: Boolean,
        notifiedLastHour: Boolean,
        notifiedSecondBreak: Boolean = false,
    ): Tick {
        if (elapsedMs >= AUTO_END_MS) {
            return Tick(
                autoEnd = true,
                markHalf = false,
                sendHalf = false,
                markLastHour = false,
                sendLastHour = false,
                markSecondBreak = false,
                sendSecondBreak = false,
            )
        }
        val markHalf = !notifiedHalf && elapsedMs >= HALF_MS
        val markLastHour = !notifiedLastHour && elapsedMs >= LAST_HOUR_MS
        val markSecondBreak = !notifiedSecondBreak && elapsedMs >= SECOND_BREAK_MS
        return Tick(
            autoEnd = false,
            markHalf = markHalf,
            sendHalf = markHalf && elapsedMs < LAST_HOUR_MS,
            markLastHour = markLastHour,
            sendLastHour = markLastHour && elapsedMs < TARGET_MS,
            markSecondBreak = markSecondBreak,
            sendSecondBreak = markSecondBreak && elapsedMs < SECOND_BREAK_UNTIL_MS,
        )
    }

    // ------------------------------------------------------------- Dienstbeginn korrigieren

    /** Warum ein gewünschter Dienstbeginn nicht geht. */
    enum class StartProblem { ZUKUNFT, ZU_FRUEH, UEBERSCHNEIDUNG, KEIN_DIENST }

    enum class StartKind { EXACT, UP, DOWN }

    data class StartChoice(val kind: StartKind, val time: Long)

    fun floorMinute(ms: Long): Long = Math.floorDiv(ms, MINUTE_MS) * MINUTE_MS

    private fun local(t: Long, zone: ZoneId): ZonedDateTime =
        ZonedDateTime.ofInstant(Instant.ofEpochMilli(floorMinute(t)), zone)

    /** Nächste volle oder halbe Stunde (Ortszeit); liegt die Minute schon darauf, bleibt sie. */
    fun roundUpHalfHour(t: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val time = local(t, zone)
        if (time.minute % 30 == 0) return time.toInstant().toEpochMilli()
        val target = if (time.minute < 30) time.withMinute(30) else time.withMinute(0).plusHours(1)
        return target.toInstant().toEpochMilli()
    }

    /** Vorherige volle oder halbe Stunde (Ortszeit); liegt die Minute schon darauf, bleibt sie. */
    fun roundDownHalfHour(t: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val time = local(t, zone)
        return time.withMinute(if (time.minute < 30) 0 else 30).toInstant().toEpochMilli()
    }

    /**
     * Schnellauswahl zum Dienstbeginn [t]: genau so, aufgerundet, abgerundet. Doppelte Uhrzeiten
     * fallen weg (wer um 06:00 tippt, bekommt nur „06:00“).
     */
    fun startChoices(t: Long, zone: ZoneId = ZoneId.systemDefault()): List<StartChoice> {
        val minute = floorMinute(t)
        val out = mutableListOf(StartChoice(StartKind.EXACT, t))
        val up = roundUpHalfHour(t, zone)
        val down = roundDownHalfHour(t, zone)
        if (up != minute) out += StartChoice(StartKind.UP, up)
        if (down != minute) out += StartChoice(StartKind.DOWN, down)
        return out
    }

    /**
     * Uhrzeit der freien Eingabe → Zeitpunkt: der Tag (gestern, heute, morgen), an dem diese
     * Uhrzeit [now] am nächsten liegt. So wird nach Mitternacht aus „22:00“ der Abend davor.
     */
    fun resolveClock(hour: Int, minute: Int, now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        val today = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), zone).toLocalDate()
        return listOf(-1L, 0L, 1L)
            .map { today.plusDays(it).atTime(hour, minute).atZone(zone).toInstant().toEpochMilli() }
            .minBy { abs(it - now) }
    }

    /**
     * Könnte ein beendeter Dienst mit Beginn [start] noch weiterlaufen? Nur wenn er nicht
     * automatisch beendet wurde und seit seinem Beginn weniger als 10:45 Stunden vergangen sind.
     * Dann fragt die App beim nächsten Dienstbeginn, ob er zum vorherigen Dienst gehört
     * („Dienstende“ versehentlich getippt).
     */
    fun canContinue(start: Long, autoEnded: Boolean, now: Long): Boolean = !autoEnded && now - start < AUTO_END_MS

    /** Darf [start] der Dienstbeginn sein? null = ja, sonst der Grund. */
    fun checkStart(start: Long, now: Long, previousEnd: Long?): StartProblem? = when {
        start > now + START_FUTURE_MS -> StartProblem.ZUKUNFT
        start < now - START_PAST_MS -> StartProblem.ZU_FRUEH
        previousEnd != null && start < previousEnd -> StartProblem.UEBERSCHNEIDUNG
        else -> null
    }
}
