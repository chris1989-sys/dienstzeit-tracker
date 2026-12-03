package io.github.chris1989sys.dienstzeittracker

import io.github.chris1989sys.dienstzeittracker.core.ShiftMath
import io.github.chris1989sys.dienstzeittracker.friends.FriendsMath
import io.github.chris1989sys.dienstzeittracker.friends.NotifyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class FriendsMathTest {

    private val now = 1_800_000_000_000L
    private fun min(minutes: Long) = minutes * ShiftMath.MINUTE_MS

    // ------------------------------------------------------------------ Freundescode

    @Test
    fun freundescodeHatSechsZiffernOhneFuehrendeNull() {
        assertTrue(FriendsMath.isValidCode("100000"))
        assertTrue(FriendsMath.isValidCode("999999"))
        assertFalse(FriendsMath.isValidCode("012345"))
        assertFalse(FriendsMath.isValidCode("12345"))
        assertFalse(FriendsMath.isValidCode("1234567"))
        assertFalse(FriendsMath.isValidCode("12a456"))
        assertFalse(FriendsMath.isValidCode(""))
    }

    @Test
    fun zufaelligerCodeIstImmerGueltig() {
        val random = Random(42)
        repeat(2_000) { assertTrue(FriendsMath.isValidCode(FriendsMath.randomCode(random))) }
    }

    @Test
    fun eingabeUndAnzeigeDesCodes() {
        assertEquals("123456", FriendsMath.normalizeCode("123 456"))
        assertEquals("123456", FriendsMath.normalizeCode(" 123-456 "))
        assertEquals("123 456", FriendsMath.formatCode("123456"))
        assertEquals("12345", FriendsMath.formatCode("12345"))
    }

    // ------------------------------------------------------------------ Anzeigename

    @Test
    fun anzeigenameWirdAufgeraeumtUndBegrenzt() {
        assertEquals("Anna B.", FriendsMath.cleanName("  Anna   B.  "))
        assertEquals("", FriendsMath.cleanName("   "))
        assertEquals(30, FriendsMath.cleanName("x".repeat(50)).length)
        assertTrue(FriendsMath.isValidName("A"))
        assertTrue(FriendsMath.isValidName("x".repeat(30)))
        assertFalse(FriendsMath.isValidName(""))
        assertFalse(FriendsMath.isValidName("x".repeat(31)))
    }

    // ------------------------------------------------------------------ Status

    @Test
    fun imDienstBisZumAutomatischenDienstende() {
        assertTrue(FriendsMath.isOnDuty(now, now))
        assertTrue(FriendsMath.isOnDuty(now - min(600), now))
        assertTrue(FriendsMath.isOnDuty(now - min(644), now))
        assertFalse(FriendsMath.isOnDuty(now - min(645), now))
        assertFalse(FriendsMath.isOnDuty(now - min(2000), now))
        assertFalse(FriendsMath.isOnDuty(null, now))
    }

    @Test
    fun ausblickVoraussichtlichesEndeUndRestzeit() {
        val since = 1_800_000_000_000L + 42_000L // 42 Sekunden nach einer vollen Minute
        val end = since + min(480)
        // 280 Minuten nach Dienstbeginn: noch 200 Minuten (3:20 Std.)
        assertEquals(FriendsMath.Outlook(end, overtime = false, minutes = 200), FriendsMath.dutyOutlook(since, since - 42_000L + min(280)))
        // Gerechnet wird mit den angezeigten Minuten: 59 Sekunden später gilt dieselbe Restzeit.
        assertEquals(200L, FriendsMath.dutyOutlook(since, since - 42_000L + min(280) + 59_000L).minutes)
        assertEquals(FriendsMath.Outlook(end, overtime = false, minutes = 480), FriendsMath.dutyOutlook(since, since))
        assertEquals(FriendsMath.Outlook(end, overtime = false, minutes = 1), FriendsMath.dutyOutlook(since, end - min(1)))
    }

    @Test
    fun ausblickNachDemVoraussichtlichenEndeSindEsUeberstunden() {
        val since = 1_800_000_000_000L + 42_000L
        val end = since + min(480)
        assertEquals(FriendsMath.Outlook(end, overtime = true, minutes = 0), FriendsMath.dutyOutlook(since, end + 5_000L))
        assertEquals(FriendsMath.Outlook(end, overtime = true, minutes = 85), FriendsMath.dutyOutlook(since, end + min(85)))
    }

    @Test
    fun uhrenAbweichungWirdToleriertAberNichtBeliebig() {
        assertTrue(FriendsMath.isOnDuty(now + min(10), now))
        // aufgerundeter Dienstbeginn (bis 30 Minuten) plus 15 Minuten Uhren-Toleranz
        assertTrue(FriendsMath.isOnDuty(now + min(44), now))
        assertFalse(FriendsMath.isOnDuty(now + min(46), now))
    }

    @Test
    fun statusNurImDienstUndSichtbar() {
        val start = now - min(30)
        assertEquals(start, FriendsMath.desiredStatus(visible = true, activeShiftStart = start, now = now))
        assertNull(FriendsMath.desiredStatus(visible = false, activeShiftStart = start, now = now))
        assertNull(FriendsMath.desiredStatus(visible = true, activeShiftStart = null, now = now))
        // Schicht läuft laut Datenbank noch, ist aber längst abgelaufen (Handy war aus).
        assertNull(FriendsMath.desiredStatus(visible = true, activeShiftStart = now - min(700), now = now))
    }

    // ------------------------------------------------------------------ Benachrichtigung

    @Test
    fun benachrichtigungImmer() {
        val since = now - min(1)
        assertTrue(FriendsMath.shouldNotify(NotifyMode.ALWAYS, selfOnDuty = false, since, lastNotifiedSince = 0, now))
        assertTrue(FriendsMath.shouldNotify(NotifyMode.ALWAYS, selfOnDuty = true, since, lastNotifiedSince = 0, now))
    }

    @Test
    fun benachrichtigungNurWennSelbstImDienst() {
        val since = now - min(1)
        assertFalse(FriendsMath.shouldNotify(NotifyMode.ON_DUTY, selfOnDuty = false, since, lastNotifiedSince = 0, now))
        assertTrue(FriendsMath.shouldNotify(NotifyMode.ON_DUTY, selfOnDuty = true, since, lastNotifiedSince = 0, now))
    }

    @Test
    fun benachrichtigungAus() {
        val since = now - min(1)
        assertFalse(FriendsMath.shouldNotify(NotifyMode.OFF, selfOnDuty = true, since, lastNotifiedSince = 0, now))
    }

    @Test
    fun derselbeDienstWirdNurEinmalGemeldet() {
        val since = now - min(5)
        assertFalse(FriendsMath.shouldNotify(NotifyMode.ALWAYS, selfOnDuty = true, since, lastNotifiedSince = since, now))
        // Ein neuer Dienst desselben Freundes wird wieder gemeldet.
        assertTrue(FriendsMath.shouldNotify(NotifyMode.ALWAYS, selfOnDuty = true, since + min(3), lastNotifiedSince = since, now))
    }

    @Test
    fun veralteteMeldungWirdNichtMehrGezeigt() {
        // Die Nachricht kommt erst an, nachdem der Dienst längst vorbei sein muss.
        assertFalse(FriendsMath.shouldNotify(NotifyMode.ALWAYS, selfOnDuty = true, now - min(646), lastNotifiedSince = 0, now))
    }

    @Test
    fun `nicht mehr im Dienst - gleiche Einstellung, keine Doppel, nichts Ueberholtes`() {
        val since = now - min(480)
        val until = now - min(2)
        assertTrue(FriendsMath.shouldNotifyOffDuty(NotifyMode.ALWAYS, selfOnDuty = false, since, until, lastOffSince = 0, now))
        assertTrue(FriendsMath.shouldNotifyOffDuty(NotifyMode.ON_DUTY, selfOnDuty = true, since, until, lastOffSince = 0, now))
        assertFalse(FriendsMath.shouldNotifyOffDuty(NotifyMode.ON_DUTY, selfOnDuty = false, since, until, lastOffSince = 0, now))
        assertFalse(FriendsMath.shouldNotifyOffDuty(NotifyMode.OFF, selfOnDuty = true, since, until, lastOffSince = 0, now))
        assertFalse("schon gemeldet", FriendsMath.shouldNotifyOffDuty(NotifyMode.ALWAYS, selfOnDuty = true, since, until, lastOffSince = since, now))
        assertFalse("überholt", FriendsMath.shouldNotifyOffDuty(NotifyMode.ALWAYS, selfOnDuty = true, since, now - min(121), lastOffSince = 0, now))
    }

    @Test
    fun unbekannteEinstellungGiltAlsImmer() {
        assertEquals(NotifyMode.ALWAYS, NotifyMode.fromKey(null))
        assertEquals(NotifyMode.ALWAYS, NotifyMode.fromKey("quatsch"))
        assertEquals(NotifyMode.ON_DUTY, NotifyMode.fromKey("onDuty"))
        assertEquals(NotifyMode.OFF, NotifyMode.fromKey("off"))
    }

    // ------------------------------------------------------------------ Anmeldung

    private fun token(payload: String): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("""{"alg":"RS256","typ":"JWT"}""".toByteArray()) + "." +
            enc.encodeToString(payload.toByteArray()) + ".c2lnbmF0dXI"
    }

    @Test
    fun tokenNurMitKennnummerIstInOrdnung() {
        val onlyId = """{"iss":"https://accounts.google.com","azp":"a.apps","aud":"b.apps","sub":"1234567890","iat":1,"exp":2}"""
        assertEquals(emptyList<String>(), FriendsMath.personalClaims(token(onlyId)))
    }

    @Test
    fun tokenMitAngabenZurPersonWirdErkannt() {
        val withMail = """{"sub":"1","email":"a@example.org","email_verified":true}"""
        assertEquals(listOf("email"), FriendsMath.personalClaims(token(withMail)))

        val full = """{"sub":"1", "name" : "Anna A","given_name":"Anna","family_name":"A","picture":"https://example.org/p.jpg"}"""
        assertEquals(listOf("name", "given_name", "family_name", "picture"), FriendsMath.personalClaims(token(full)))

        // Auch seltenere Angaben zählen, etwa Sprache oder die Organisation eines Firmenkontos.
        val rare = """{"sub":"1","hd":"firma.example","locale":"de","phone_number":"+49"}"""
        assertEquals(listOf("locale", "phone_number", "hd"), FriendsMath.personalClaims(token(rare)))
    }

    @Test
    fun tokenWirdNichtDurchAehnlicheWorteVerdaechtig() {
        // Andere Schlüssel, die nur so ähnlich heißen, und Text in Werten zählen nicht.
        val harmless = """{"sub":"1","nonce":"name: picture","hd_name_hint":"x","note":"\"email\": nein"}"""
        assertEquals(emptyList<String>(), FriendsMath.personalClaims(token(harmless)))
    }

    @Test
    fun unlesbaresTokenWirdAlsUnlesbarGemeldet() {
        assertNull(FriendsMath.personalClaims(""))
        assertNull(FriendsMath.personalClaims("nur.zwei"))
        assertNull(FriendsMath.personalClaims("a.b.c.d"))
        assertNull(FriendsMath.personalClaims("kopf.%%%.signatur"))
        assertNull(FriendsMath.personalClaims(token("kein json")))
    }

    // ------------------------------------------------------------------ Sonstiges

    @Test
    fun reihenfolgeImDienstZuerstDannNachNamen() {
        data class F(val name: String?, val since: Long?)

        val list = listOf(
            F("Zoe", null),
            F("Ben", now - min(10)),
            F("anna", null),
            F("Cem", now - min(200)),
            F("Dora", now - min(700)), // abgelaufen, zählt als nicht im Dienst
            F(null, null),
        )
        val sorted = FriendsMath.sortForDisplay(list, now, { it.since }, { it.name }).map { it.name }
        assertEquals(listOf("Cem", "Ben", null, "anna", "Dora", "Zoe"), sorted)
    }
}
