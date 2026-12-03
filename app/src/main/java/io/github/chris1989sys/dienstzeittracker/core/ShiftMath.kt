package io.github.chris1989sys.dienstzeittracker.core

import java.util.Locale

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
}
