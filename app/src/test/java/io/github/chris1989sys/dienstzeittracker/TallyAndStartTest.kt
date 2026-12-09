package io.github.chris1989sys.dienstzeittracker

import io.github.chris1989sys.dienstzeittracker.backup.BackupMath
import io.github.chris1989sys.dienstzeittracker.backup.LocalShift
import io.github.chris1989sys.dienstzeittracker.backup.RemoteShift
import io.github.chris1989sys.dienstzeittracker.core.Area
import io.github.chris1989sys.dienstzeittracker.core.Categories
import io.github.chris1989sys.dienstzeittracker.core.CategorySettings
import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.core.Tally
import io.github.chris1989sys.dienstzeittracker.core.TallyMath
import io.github.chris1989sys.dienstzeittracker.friends.FriendsMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Zähler mit Unterkategorien, Batterien, Mitgliedschaften, SEPA – und die Zeitkorrektur beim Dienstbeginn. */
class TallyAndStartTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val min = 60_000L
    private val hour = 60 * min

    private fun at(h: Int, m: Int, s: Int = 0, day: Int = 3): Long =
        LocalDateTime.of(2026, 12, day, h, m, s).atZone(zone).toInstant().toEpochMilli()

    private fun clock(t: Long): String {
        val time = java.time.Instant.ofEpochMilli(t).atZone(zone)
        return String.format("%02d:%02d", time.hour, time.minute)
    }

    // ------------------------------------------------------------- Zähler

    @Test
    fun `jede Erfassung in einer Unterkategorie zaehlt in die Gesamtsumme`() {
        var t = Tally()
        t = TallyMath.change(t, Area.PANNEN, "weiterfahrt", +1)!!
        t = TallyMath.change(t, Area.PANNEN, "weiterfahrt", +1)!!
        t = TallyMath.change(t, Area.PANNEN, "blSchutzbrief", +1)!!
        assertEquals(3, t.pannen)
        assertEquals(mapOf("weiterfahrt" to 2, "blSchutzbrief" to 1), t.pannenDetail)
        t = TallyMath.change(t, Area.PANNEN, "weiterfahrt", -1)!!
        assertEquals(2, t.pannen)
        assertNull("nie unter 0", TallyMath.change(t, Area.PANNEN, "fehlfahrt", -1))
        assertNull("Mitgliedschaft gehört nicht zu den Pannen", TallyMath.change(t, Area.PANNEN, "kind", +1))
        assertNull("Batterien sind keine Pannen", TallyMath.change(t, Area.PANNEN, "batterien", +1))
    }

    @Test
    fun `Batterien sind eine eigene Zahl`() {
        var t = TallyMath.change(Tally(), Area.BATTERIEN, null, +1)!!
        t = TallyMath.change(t, Area.BATTERIEN, null, +1)!!
        t = TallyMath.change(t, Area.PANNEN, null, +1)!!
        assertEquals(2, t.batterien)
        assertEquals(1, t.pannen)
        assertNull(TallyMath.change(Tally(), Area.BATTERIEN, null, -1))
        assertNull(TallyMath.change(Tally(batterien = 999), Area.BATTERIEN, null, +1))
    }

    @Test
    fun `Batterien aus Version 1_7_0 werden umgerechnet`() {
        // 5 Pannen, davon 2 Batterien und 1 Fehlfahrt -> 3 Pannen und 2 Batterien
        val old = Tally(pannen = 5, pannenDetail = mapOf("batterien" to 2, "fehlfahrt" to 1))
        val t = TallyMath.normalize(old)
        assertEquals(3, t.pannen)
        assertEquals(mapOf("fehlfahrt" to 1), t.pannenDetail)
        assertEquals(2, t.batterien)
        assertEquals("einmal umgerechnet bleibt es dabei", t, TallyMath.normalize(t))
        val stored = TallyMath.decode("batterien:2,fehlfahrt:1", Categories.PANNEN + Categories.LEGACY_BATTERIEN)
        assertEquals(t, TallyMath.normalize(Tally(pannen = 5, pannenDetail = stored)))
    }

    @Test
    fun `Upgrades zaehlen zu den Mitgliedschaften, SEPA nicht`() {
        var t = Tally()
        for (key in listOf("kind", "plusPartner", "upgradePlus", "upgradePremium")) t = TallyMath.change(t, Area.MITGLIEDER, key, +1)!!
        t = TallyMath.change(t, Area.SEPA, null, +1)!!
        assertEquals(4, t.mitglieder)
        assertEquals(1, t.sepa)
        assertEquals(0, t.pannen)
        assertNull(TallyMath.change(Tally(), Area.SEPA, null, -1))
    }

    @Test
    fun `ohne Unterkategorie abziehen haelt die Summe stimmig`() {
        var t = TallyMath.change(Tally(), Area.PANNEN, null, +1)!!
        t = TallyMath.change(t, Area.PANNEN, "fehlfahrt", +1)!!
        t = TallyMath.change(t, Area.PANNEN, "abschleppenPhz", +1)!!
        assertEquals(1, TallyMath.uncategorized(t, Area.PANNEN))
        t = TallyMath.change(t, Area.PANNEN, null, -1)!!
        assertEquals(2, t.pannen)
        assertEquals(mapOf("fehlfahrt" to 1, "abschleppenPhz" to 1), t.pannenDetail)
        t = TallyMath.change(t, Area.PANNEN, null, -1)!! // dann von der letzten Unterkategorie mit Inhalt
        assertEquals(mapOf("fehlfahrt" to 1), t.pannenDetail)
        assertNull(TallyMath.change(Tally(pannen = 999), Area.PANNEN, "fehlfahrt", +1))
    }

    @Test
    fun `Ablage im Handy und Aufraeumen`() {
        assertEquals("weiterfahrt:2,fehlfahrt:1", TallyMath.encode(linkedMapOf("weiterfahrt" to 2, "fehlfahrt" to 1)))
        assertNull(TallyMath.encode(emptyMap()))
        assertEquals(mapOf("weiterfahrt" to 2, "fehlfahrt" to 1), TallyMath.decode("fehlfahrt:1,werkstatt:4,weiterfahrt:2,kaputt", Categories.PANNEN))
        val clean = TallyMath.normalize(Tally(pannen = 1, pannenDetail = mapOf("fehlfahrt" to 3), sepa = -2))
        assertEquals(3, clean.pannen)
        assertEquals(0, clean.sepa)
    }

    @Test
    fun `Aufschluesselung zeigt Eingeschaltetes, Gezaehltes, Rest und SEPA`() {
        val settings = CategorySettings.of(listOf("fehlfahrt", "weiterfahrt"), batterien = false, mitglieder = true, mitgliederArten = true)
        assertEquals(listOf("weiterfahrt", "fehlfahrt"), settings.pannen)
        assertTrue(settings.detailMode(Area.PANNEN))
        assertTrue(settings.detailMode(Area.MITGLIEDER))
        assertFalse(settings.detailMode(Area.BATTERIEN))
        assertFalse(CategorySettings().detailMode(Area.PANNEN))
        val t = Tally(pannen = 4, pannenDetail = mapOf("weiterfahrt" to 1, "blSchutzbrief" to 1), mitglieder = 3, mitgliederDetail = mapOf("kind" to 1), sepa = 1)
        val rows = TallyMath.rows(t, settings, Area.PANNEN)
        assertEquals(listOf("weiterfahrt=1", "fehlfahrt=0", "blSchutzbrief=1(aus)", "null=2"), rows.map { "${it.key}=${it.value}" + if (it.off) "(aus)" else "" })
        val mitglieder = TallyMath.rows(t, settings, Area.MITGLIEDER)
        assertEquals("alle neun auf einmal", 9, mitglieder.count { it.kind == TallyMath.Row.Kind.ART })
        assertEquals(listOf(TallyMath.Row.Kind.OHNE, TallyMath.Row.Kind.SEPA), mitglieder.takeLast(2).map { it.kind })
    }

    @Test
    fun `Startseite zeigt Batterien und Mitgliedschaften nur mit Haken`() {
        val none = CategorySettings()
        assertTrue(none.shown(Area.PANNEN))
        assertFalse(none.shown(Area.BATTERIEN))
        assertFalse(none.shown(Area.MITGLIEDER))
        val gesamt = CategorySettings.of(emptyList(), batterien = true, mitglieder = true, mitgliederArten = false)
        assertTrue(gesamt.shown(Area.BATTERIEN))
        assertTrue(gesamt.shown(Area.MITGLIEDER))
        assertFalse("nur Gesamtzahl: nichts zum Antippen", gesamt.detailMode(Area.MITGLIEDER))
        // Auswahl aus Version 1.7.0: Batterien unter den Pannen schaltet den Batterien-Zähler ein
        val old = CategorySettings.of(listOf("batterien", "fehlfahrt"), batterien = false, mitglieder = false, mitgliederArten = true)
        assertEquals(listOf("fehlfahrt"), old.pannen)
        assertTrue(old.batterien)
        assertTrue("Unterkategorien nur zusammen mit den Mitgliedschaften", old.mitglieder && old.mitgliederArten)
    }

    // ------------------------------------------------------------- Zeitkorrektur

    @Test
    fun `Schnellauswahl erst volle Stunde, dann genau`() {
        fun show(t: Long) = ShiftMath.startChoices(t, zone).map { "${it.kind} ${clock(it.time)}" }
        assertEquals(listOf("HOUR 06:00", "EXACT 06:12"), show(at(6, 12, 40)))
        assertEquals(listOf("HOUR 06:00", "EXACT 05:47"), show(at(5, 47)))
        assertEquals(listOf("HOUR 10:00", "EXACT 09:30"), show(at(9, 30)))
        assertEquals(listOf("HOUR 10:00", "EXACT 10:29"), show(at(10, 29, 59)))
        assertEquals(listOf("HOUR 10:00", "EXACT 10:01"), show(at(10, 1)))
        assertEquals(listOf("EXACT 06:00"), show(at(6, 0, 20)))
        assertEquals(at(0, 0, day = 4), ShiftMath.roundToHour(at(23, 45), zone))
        assertEquals(at(0, 0, day = 4), ShiftMath.roundToHour(at(0, 20, day = 4), zone))
        for (m in 0..59) for (choice in ShiftMath.startChoices(at(6, m), zone)) assertTrue(choice.time - at(6, m) <= ShiftMath.START_FUTURE_MS)
    }

    @Test
    fun `automatischer Dienstbeginn - Knoepfe und Ruhezeit`() {
        fun show(t: Long) = ShiftMath.autoStartChoices(t, zone).map { clock(it) }
        assertEquals(listOf("09:00", "09:47", "10:00"), show(at(9, 47, 30)))
        assertEquals(listOf("09:00", "09:30", "10:00"), show(at(9, 30)))
        assertEquals("naechste volle Stunde mehr als 30 Minuten voraus: noch eine vorherige", listOf("08:00", "09:00", "09:10"), show(at(9, 10)))
        assertEquals("genau zur vollen Stunde", listOf("08:00", "09:00", "10:00"), show(at(10, 0, 20)))
        assertEquals("ueber Mitternacht zurueck", listOf("23:00", "00:00", "00:10"), show(at(0, 10, day = 4)))
        assertEquals(at(0, 0, day = 4), ShiftMath.autoStartChoices(at(23, 50), zone).last())
        assertTrue(ShiftMath.autoStartAllowed(null, at(6, 0)))
        assertFalse("Heimfahrt nach Dienstende", ShiftMath.autoStartAllowed(at(15, 0), at(15, 20)))
        assertFalse(ShiftMath.autoStartAllowed(at(15, 0), at(22, 59)))
        assertTrue(ShiftMath.autoStartAllowed(at(15, 0), at(23, 0)))
    }

    @Test
    fun `freie Uhrzeit wird dem naechstgelegenen Tag zugeordnet`() {
        assertEquals(at(22, 0, day = 3), ShiftMath.resolveClock(22, 0, at(0, 30, day = 4), zone))
        assertEquals(at(0, 50, day = 4), ShiftMath.resolveClock(0, 50, at(0, 30, day = 4), zone))
        assertEquals(at(4, 10), ShiftMath.resolveClock(4, 10, at(6, 20), zone))
    }

    @Test
    fun `erlaubter Dienstbeginn`() {
        val now = at(8, 0)
        assertNull(ShiftMath.checkStart(now - 2 * hour, now, null))
        assertNull(ShiftMath.checkStart(now + 29 * min, now, null))
        assertEquals(ShiftMath.StartProblem.ZUKUNFT, ShiftMath.checkStart(now + 31 * min, now, null))
        assertEquals(ShiftMath.StartProblem.ZU_FRUEH, ShiftMath.checkStart(now - ShiftMath.AUTO_END_MS, now, null))
        assertEquals(ShiftMath.StartProblem.UEBERSCHNEIDUNG, ShiftMath.checkStart(now - hour, now, now - 30 * min))
        assertNull(ShiftMath.checkStart(now - hour, now, now - hour))
    }

    @Test
    fun `vorheriger Dienst kann weiterlaufen, solange er nicht automatisch beendet waere`() {
        val start = at(6, 0)
        assertTrue(ShiftMath.canContinue(start, autoEnded = false, now = at(9, 30)))
        assertTrue(ShiftMath.canContinue(start, autoEnded = false, now = start + ShiftMath.AUTO_END_MS - min))
        assertFalse(ShiftMath.canContinue(start, autoEnded = false, now = start + ShiftMath.AUTO_END_MS))
        assertFalse("automatisch beendet", ShiftMath.canContinue(start, autoEnded = true, now = at(9, 30)))
        assertFalse("am nächsten Tag", ShiftMath.canContinue(start, autoEnded = false, now = at(6, 0, day = 4)))
    }

    @Test
    fun `aufgerundeter Beginn gilt fuer Freunde schon als im Dienst`() {
        val now = at(5, 47)
        assertTrue(FriendsMath.isOnDuty(now + 13 * min, now))
        assertTrue(FriendsMath.isOnDuty(now + 44 * min, now))
        assertFalse(FriendsMath.isOnDuty(now + 46 * min, now))
        assertEquals(now + 13 * min, FriendsMath.desiredStatus(true, now + 13 * min, now))
    }

    // ------------------------------------------------------------- Sicherung

    @Test
    fun `Sicherung vergleicht auch die Zaehler`() {
        val start = 1_796_000_000_000L
        val mine = LocalShift(1, start, start + 8 * hour, 2, false, "anna", Tally(pannen = 2, pannenDetail = mapOf("fehlfahrt" to 1)))
        val same = RemoteShift(start, start + 8 * hour, 2, false, Tally(pannen = 2, pannenDetail = mapOf("fehlfahrt" to 1)))
        val other = RemoteShift(start, start + 8 * hour, 2, false, Tally(pannen = 2, pannenDetail = mapOf("fehlfahrt" to 1), mitglieder = 1, sepa = 1))
        assertTrue(BackupMath.plan(listOf(mine), listOf(same), "anna").update.isEmpty())
        assertEquals(1, BackupMath.plan(listOf(mine), listOf(other), "anna").update.size)
        // Ende bis 45 Minuten in der Zukunft: sofort beendeter Dienst mit aufgerundetem Beginn
        val now = start
        assertTrue(BackupMath.isValid(now + 25 * min, now + 25 * min, 0, now))
        assertFalse(BackupMath.isValid(now + 50 * min, now + 50 * min, 0, now))
    }
}
