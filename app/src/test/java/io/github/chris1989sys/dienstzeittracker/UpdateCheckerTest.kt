package io.github.chris1989sys.dienstzeittracker

import io.github.chris1989sys.dienstzeittracker.update.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    private val repo = "chris1989-sys/dienstzeit-tracker"

    @Test
    fun hoehereVersionWirdErkannt() {
        assertTrue(UpdateChecker.isNewer("1.1", "1.0"))
        assertTrue(UpdateChecker.isNewer("v1.1", "1.0"))
        assertTrue(UpdateChecker.isNewer("2.0", "1.9"))
        assertTrue(UpdateChecker.isNewer("1.10", "1.9"))
        assertTrue(UpdateChecker.isNewer("1.0.1", "1.0"))
    }

    @Test
    fun gleicheOderAeltereVersionIstKeinUpdate() {
        assertFalse(UpdateChecker.isNewer("1.0", "1.0"))
        assertFalse(UpdateChecker.isNewer("v1.0", "1.0"))
        assertFalse(UpdateChecker.isNewer("1.0", "1.0.0"))
        assertFalse(UpdateChecker.isNewer("1.9", "1.10"))
        assertFalse(UpdateChecker.isNewer("0.9", "1.0"))
        assertFalse(UpdateChecker.isNewer("", "1.0"))
        assertFalse(UpdateChecker.isNewer("unsinn", "1.0"))
    }

    @Test
    fun antwortVonGitHubWirdGelesen() {
        val json = """
            {
              "tag_name": "v1.1",
              "html_url": "https://github.com/$repo/releases/tag/v1.1",
              "draft": false,
              "prerelease": false,
              "assets": [
                {"name": "notizen.txt", "browser_download_url": "https://github.com/$repo/releases/download/v1.1/notizen.txt"},
                {"name": "DienstzeitTracker-1.1.apk", "browser_download_url": "https://github.com/$repo/releases/download/v1.1/DienstzeitTracker-1.1.apk"}
              ]
            }
        """.trimIndent()
        val release = UpdateChecker.parseRelease(json, repo)
        assertNotNull(release)
        assertEquals("1.1", release!!.version)
        assertEquals("DienstzeitTracker-1.1.apk", release.apkName)
        assertEquals("https://github.com/$repo/releases/download/v1.1/DienstzeitTracker-1.1.apk", release.apkUrl)
    }

    @Test
    fun veroeffentlichungOhneApkZaehltNicht() {
        val json = """{"tag_name": "v1.1", "assets": []}"""
        assertNull(UpdateChecker.parseRelease(json, repo))
    }

    @Test
    fun entwurfUndVorabversionZaehlenNicht() {
        val asset = """{"name": "a.apk", "browser_download_url": "https://github.com/$repo/releases/download/v1.1/a.apk"}"""
        assertNull(UpdateChecker.parseRelease("""{"tag_name": "v1.1", "draft": true, "assets": [$asset]}""", repo))
        assertNull(UpdateChecker.parseRelease("""{"tag_name": "v1.1", "prerelease": true, "assets": [$asset]}""", repo))
    }

    @Test
    fun apkVonFremderAdresseWirdAbgelehnt() {
        val json = """
            {"tag_name": "v1.1", "assets": [
              {"name": "boese.apk", "browser_download_url": "https://example.com/boese.apk"},
              {"name": "fremd.apk", "browser_download_url": "https://github.com/jemand-anders/projekt/releases/download/v9/fremd.apk"}
            ]}
        """.trimIndent()
        assertNull(UpdateChecker.parseRelease(json, repo))
    }
}
