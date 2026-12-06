package io.github.chris1989sys.dienstzeittracker

import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShiftMathTest {

    @Test
    fun `Tagesabschluss am EC-Geraet ab 7 Stunden 45, nur mit Batterie`() {
        val min = ShiftMath.MINUTE_MS
        assertEquals(465 * min, ShiftMath.EC_CLOSE_MS)
        assertFalse(ShiftMath.ecCloseDue(464 * min, 1, notified = false))
        assertTrue(ShiftMath.ecCloseDue(465 * min, 1, notified = false))
        assertFalse("ohne Batterie nie", ShiftMath.ecCloseDue(500 * min, 0, notified = false))
        assertFalse("schon gemeldet", ShiftMath.ecCloseDue(500 * min, 2, notified = true))
        assertTrue(ShiftMath.ecCloseDue(644 * min, 1, notified = false))
        assertFalse("nach dem automatischen Dienstende nicht mehr", ShiftMath.ecCloseDue(645 * min, 1, notified = false))
    }

    private fun min(minutes: Long) = minutes * ShiftMath.MINUTE_MS

    @Test
    fun prozentBeziehtSichAufAchtStunden() {
        assertEquals(0, ShiftMath.percent(0))
        assertEquals(50, ShiftMath.percent(min(240)))
        assertEquals(87, ShiftMath.percent(min(420)))
        assertEquals(99, ShiftMath.percent(min(480) - 1))
        assertEquals(100, ShiftMath.percent(min(480)))
    }

    @Test
    fun prozentZaehltUeberHundertWeiter() {
        assertEquals(106, ShiftMath.percent(min(510)))
        assertEquals(125, ShiftMath.percent(min(600)))
    }

    @Test
    fun balkenBleibtBeiHundertProzentStehen() {
        assertEquals(0f, ShiftMath.barFraction(0), 0.0001f)
        assertEquals(0.8f, ShiftMath.barFraction(min(384)), 0.0001f)
        assertEquals(1f, ShiftMath.barFraction(min(480)), 0.0001f)
        assertEquals(1f, ShiftMath.barFraction(min(590)), 0.0001f)
    }

    @Test
    fun farbwechselAbHundertProzent() {
        assertFalse(ShiftMath.isOvertime(min(480) - 1))
        assertTrue(ShiftMath.isOvertime(min(480)))
    }

    @Test
    fun verstricheneZeitWirdNieNegativ() {
        assertEquals(0L, ShiftMath.elapsedMs(startMillis = 10_000, nowMillis = 5_000))
        assertEquals(5_000L, ShiftMath.elapsedMs(startMillis = 5_000, nowMillis = 10_000))
    }

    @Test
    fun dauerAlsStundenUndMinuten() {
        assertEquals("0:00", ShiftMath.formatDuration(0))
        assertEquals("0:59", ShiftMath.formatDuration(min(59) + 59_000))
        assertEquals("8:05", ShiftMath.formatDuration(min(485)))
        assertEquals("10:00", ShiftMath.formatDuration(min(600)))
    }

    @Test
    fun vorDerHalbzeitPassiertNichts() {
        val tick = ShiftMath.evaluate(min(239), notifiedHalf = false, notifiedLastHour = false)
        assertFalse(tick.autoEnd)
        assertFalse(tick.markHalf)
        assertFalse(tick.sendHalf)
        assertFalse(tick.markLastHour)
        assertFalse(tick.sendLastHour)
    }

    @Test
    fun halbzeitHinweisGenauEinmal() {
        val first = ShiftMath.evaluate(min(240), notifiedHalf = false, notifiedLastHour = false)
        assertTrue(first.markHalf)
        assertTrue(first.sendHalf)
        assertFalse(first.sendLastHour)

        val second = ShiftMath.evaluate(min(241), notifiedHalf = true, notifiedLastHour = false)
        assertFalse(second.markHalf)
        assertFalse(second.sendHalf)
    }

    @Test
    fun letzteStundeBei420Minuten() {
        val before = ShiftMath.evaluate(min(419), notifiedHalf = true, notifiedLastHour = false)
        assertFalse(before.sendLastHour)

        val at = ShiftMath.evaluate(min(420), notifiedHalf = true, notifiedLastHour = false)
        assertTrue(at.markLastHour)
        assertTrue(at.sendLastHour)

        val again = ShiftMath.evaluate(min(430), notifiedHalf = true, notifiedLastHour = true)
        assertFalse(again.sendLastHour)
    }

    @Test
    fun veralteteHinweiseWerdenNurAbgehakt() {
        // Handy war aus und geht erst bei 7,5 Stunden wieder an: nur "noch 1 Stunde" zeigen.
        val late = ShiftMath.evaluate(min(450), notifiedHalf = false, notifiedLastHour = false)
        assertTrue(late.markHalf)
        assertFalse(late.sendHalf)
        assertTrue(late.sendLastHour)

        // Erst nach 100 % wieder da: beide Hinweise wären sinnlos.
        val veryLate = ShiftMath.evaluate(min(500), notifiedHalf = false, notifiedLastHour = false)
        assertTrue(veryLate.markHalf)
        assertTrue(veryLate.markLastHour)
        assertFalse(veryLate.sendHalf)
        assertFalse(veryLate.sendLastHour)
        assertFalse(veryLate.autoEnd)
    }

    @Test
    fun zweitePauseBei525MinutenGenauEinmal() {
        val before = ShiftMath.evaluate(min(524), notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = false)
        assertFalse(before.markSecondBreak)
        assertFalse(before.sendSecondBreak)

        val at = ShiftMath.evaluate(min(525), notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = false)
        assertTrue(at.markSecondBreak)
        assertTrue(at.sendSecondBreak)
        assertFalse(at.sendHalf)
        assertFalse(at.sendLastHour)
        assertFalse(at.autoEnd)

        val again = ShiftMath.evaluate(min(530), notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = true)
        assertFalse(again.markSecondBreak)
        assertFalse(again.sendSecondBreak)
    }

    @Test
    fun zweitePauseKommtNichtMehrWennNeunStundenArbeitszeitVorbeiSind() {
        // 9 Stunden Arbeitszeit + 30 Minuten Pause = 9:30 Stunden nach Dienstbeginn.
        val stillUseful = ShiftMath.evaluate(min(569), notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = false)
        assertTrue(stillUseful.sendSecondBreak)

        val tooLate = ShiftMath.evaluate(min(570), notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = false)
        assertTrue(tooLate.markSecondBreak)
        assertFalse(tooLate.sendSecondBreak)
    }

    @Test
    fun automatischesEndeNachZehnStundenArbeitszeitPlusPause() {
        // 10 Stunden Arbeitszeit + 45 Minuten Pause = 10:45 Stunden (645 Minuten) nach Dienstbeginn.
        assertEquals(645L, ShiftMath.AUTO_END_MIN)
        val tenHours = ShiftMath.evaluate(min(600), notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = true)
        assertFalse(tenHours.autoEnd)
        assertFalse(ShiftMath.evaluate(min(645) - 1, notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = true).autoEnd)
        assertTrue(ShiftMath.evaluate(min(645), notifiedHalf = true, notifiedLastHour = true, notifiedSecondBreak = true).autoEnd)
        val muchLater = ShiftMath.evaluate(min(2000), notifiedHalf = false, notifiedLastHour = false)
        assertTrue(muchLater.autoEnd)
        assertFalse(muchLater.sendHalf)
        assertFalse(muchLater.sendLastHour)
        assertFalse(muchLater.sendSecondBreak)
    }
}
