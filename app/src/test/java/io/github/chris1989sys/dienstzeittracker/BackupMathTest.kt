package io.github.chris1989sys.dienstzeittracker

import io.github.chris1989sys.dienstzeittracker.backup.BackupMath
import io.github.chris1989sys.dienstzeittracker.backup.LocalShift
import io.github.chris1989sys.dienstzeittracker.backup.RemoteShift
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regeln der Sicherung im Konto: Was kommt aufs Handy, was wird (noch einmal) hochgeladen? */
class BackupMathTest {

    private val uid = "anna"
    private val hour = 60 * 60 * 1000L
    private val t0 = 1_796_000_000_000L

    private fun local(id: Long, start: Long, end: Long?, pannen: Int = 0, auto: Boolean = false, backupUid: String? = null) =
        LocalShift(id, start, end, pannen, auto, backupUid)

    private fun remote(start: Long, end: Long, pannen: Int = 0, auto: Boolean = false) = RemoteShift(start, end, pannen, auto)

    @Test
    fun `Schluessel ist der Dienstbeginn als 13 Ziffern`() {
        assertEquals("1796000000000", BackupMath.key(t0))
        assertEquals("0000000000042", BackupMath.key(42))
    }

    @Test
    fun `hochgeladen wird, was in diesem Konto noch nicht gesichert ist`() {
        assertTrue(BackupMath.needsUpload(null, uid))
        assertTrue("in einem anderen Konto gesichert", BackupMath.needsUpload("bernd", uid))
        assertTrue("in einem anderen Konto abgelehnt", BackupMath.needsUpload(BackupMath.rejectedMark("bernd"), uid))
        assertFalse(BackupMath.needsUpload(uid, uid))
        assertFalse("abgelehnte Eintraege nicht staendig neu", BackupMath.needsUpload(BackupMath.rejectedMark(uid), uid))
    }

    @Test
    fun `gueltig ist nur, was auch der Server annimmt`() {
        val now = t0 + 20 * hour
        assertTrue(BackupMath.isValid(t0, t0 + 8 * hour, 3, now))
        assertTrue("genau 10 Stunden", BackupMath.isValid(t0, t0 + 10 * hour, 0, now))
        assertTrue("genau 10:45 Stunden", BackupMath.isValid(t0, t0 + 10 * hour + 45 * 60 * 1000L, 0, now))
        assertTrue("Beginn gleich Ende", BackupMath.isValid(t0, t0, 0, now))
        assertFalse("laenger als 10:45 Stunden", BackupMath.isValid(t0, t0 + 10 * hour + 45 * 60 * 1000L + 1, 0, now))
        assertFalse("Ende vor Beginn", BackupMath.isValid(t0, t0 - 1, 0, now))
        assertFalse("Ende weit in der Zukunft", BackupMath.isValid(t0, t0 + 8 * hour, 0, t0))
        assertTrue("Uhr geht ein paar Minuten vor", BackupMath.isValid(t0, t0 + 8 * hour, 0, t0 + 8 * hour - 10 * 60 * 1000L))
        assertFalse(BackupMath.isValid(t0, t0 + hour, -1, now))
        assertFalse(BackupMath.isValid(t0, t0 + hour, 1000, now))
        assertFalse("kein Zeitstempel", BackupMath.isValid(42, 43, 0, now))
    }

    @Test
    fun `Zaehlerstand wird fuer das Konto begrenzt`() {
        assertEquals(0, BackupMath.pannenForBackup(-3))
        assertEquals(7, BackupMath.pannenForBackup(7))
        assertEquals(999, BackupMath.pannenForBackup(5000))
    }

    @Test
    fun `neues Handy - alles aus dem Konto kommt aufs Handy, aelteste zuerst`() {
        val plan = BackupMath.plan(
            local = emptyList(),
            remote = listOf(remote(t0 + 48 * hour, t0 + 56 * hour, 2), remote(t0, t0 + 10 * hour, 1, auto = true)),
            uid = uid,
        )
        assertEquals(listOf(remote(t0, t0 + 10 * hour, 1, auto = true), remote(t0 + 48 * hour, t0 + 56 * hour, 2)), plan.insert)
        assertTrue(plan.update.isEmpty())
        assertTrue(plan.reupload.isEmpty())
    }

    @Test
    fun `was schon da und gleich ist, bleibt unberuehrt`() {
        val plan = BackupMath.plan(
            local = listOf(local(1, t0, t0 + 8 * hour, 2, backupUid = uid)),
            remote = listOf(remote(t0, t0 + 8 * hour, 2)),
            uid = uid,
        )
        assertTrue(plan.insert.isEmpty())
        assertTrue(plan.update.isEmpty())
        assertTrue(plan.reupload.isEmpty())
    }

    @Test
    fun `eine Schicht, die hier noch auf die Sicherung wartet, gewinnt gegen das Konto`() {
        val plan = BackupMath.plan(
            local = listOf(local(1, t0, t0 + 8 * hour, 2, backupUid = null)),
            remote = listOf(remote(t0, t0 + 10 * hour, 0, auto = true)),
            uid = uid,
        )
        assertTrue(plan.insert.isEmpty())
        assertTrue(plan.update.isEmpty())
        assertTrue(plan.reupload.isEmpty())
    }

    @Test
    fun `gesichert, im Konto aber inzwischen anders - Stand des Kontos gilt`() {
        val changed = remote(t0, t0 + 9 * hour, 5)
        val plan = BackupMath.plan(
            local = listOf(local(7, t0, t0 + 8 * hour, 2, backupUid = uid)),
            remote = listOf(changed),
            uid = uid,
        )
        assertEquals(listOf(7L to changed), plan.update)
        assertTrue(plan.insert.isEmpty())
        assertTrue(plan.reupload.isEmpty())
    }

    @Test
    fun `eine hier wieder laufende Schicht wird nicht angefasst`() {
        // Dienstende zurückgenommen; der alte Eintrag steht noch kurz im Konto.
        val plan = BackupMath.plan(
            local = listOf(local(1, t0, null, 1)),
            remote = listOf(remote(t0, t0 + 2 * hour, 1)),
            uid = uid,
        )
        assertTrue(plan.insert.isEmpty())
        assertTrue(plan.update.isEmpty())
        assertTrue(plan.reupload.isEmpty())
    }

    @Test
    fun `gesichert vermerkt, fehlt aber im Konto - wird noch einmal hochgeladen`() {
        val plan = BackupMath.plan(
            local = listOf(
                local(1, t0, t0 + 8 * hour, backupUid = uid),
                local(2, t0 + 24 * hour, t0 + 32 * hour, backupUid = uid),
                local(3, t0 + 48 * hour, t0 + 56 * hour, backupUid = null), // wartet ohnehin
                local(4, t0 + 72 * hour, null), // läuft
                local(5, t0 + 96 * hour, t0 + 97 * hour, backupUid = BackupMath.rejectedMark(uid)), // abgelehnt
                local(6, t0 + 120 * hour, t0 + 121 * hour, backupUid = "bernd"), // anderes Konto
            ),
            remote = listOf(remote(t0, t0 + 8 * hour)),
            uid = uid,
        )
        assertEquals(listOf(2L), plan.reupload)
        assertTrue(plan.insert.isEmpty())
        assertTrue(plan.update.isEmpty())
    }

    @Test
    fun `doppelte Eintraege im Konto zaehlen nur einmal`() {
        val plan = BackupMath.plan(emptyList(), listOf(remote(t0, t0 + hour), remote(t0, t0 + 2 * hour)), uid)
        assertEquals(listOf(remote(t0, t0 + hour)), plan.insert)
    }
}
