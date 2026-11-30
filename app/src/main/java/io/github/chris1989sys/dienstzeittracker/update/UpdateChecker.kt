package io.github.chris1989sys.dienstzeittracker.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import io.github.chris1989sys.dienstzeittracker.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * In-App-Update über die GitHub-Releases des Projekts: neueste Version abfragen, APK laden
 * und den normalen Android-Installationsdialog öffnen. Android installiert das Update nur,
 * wenn es mit demselben Schlüssel signiert ist wie die installierte App.
 */
object UpdateChecker {

    data class Release(
        val version: String,
        val apkUrl: String,
        val apkName: String,
        val pageUrl: String,
    )

    private const val APK_MIME = "application/vnd.android.package-archive"
    private val userAgent get() = "DienstzeitTracker/${BuildConfig.VERSION_NAME}"

    /**
     * Fragt die neueste Veröffentlichung ab. null = es gibt (noch) keine mit APK.
     * Wirft eine Exception, wenn GitHub nicht erreichbar ist.
     */
    suspend fun fetchLatest(repo: String = BuildConfig.GITHUB_REPO): Release? = withContext(Dispatchers.IO) {
        val connection = (URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection)
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", userAgent)
        try {
            when (val status = connection.responseCode) {
                HttpURLConnection.HTTP_OK ->
                    parseRelease(connection.inputStream.bufferedReader().use { it.readText() }, repo)
                HttpURLConnection.HTTP_NOT_FOUND -> null
                else -> throw IOException("GitHub antwortet mit Status $status")
            }
        } finally {
            connection.disconnect()
        }
    }

    /** Liest Version und APK-Adresse aus der Antwort der GitHub-API. */
    internal fun parseRelease(json: String, repo: String): Release? {
        val root = JSONObject(json)
        if (root.optBoolean("draft") || root.optBoolean("prerelease")) return null
        val version = normalizeVersion(root.optString("tag_name"))
        if (version.isEmpty()) return null
        val assets = root.optJSONArray("assets") ?: return null
        // Nur Dateien annehmen, die wirklich an diesem Repository hängen.
        val expectedPrefix = "https://github.com/$repo/releases/download/"
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            if (name.endsWith(".apk", ignoreCase = true) && url.startsWith(expectedPrefix, ignoreCase = true)) {
                return Release(version, url, name, root.optString("html_url"))
            }
        }
        return null
    }

    fun normalizeVersion(tag: String): String = tag.trim().removePrefix("v").removePrefix("V")

    /** true, wenn [remote] eine höhere Versionsnummer ist als [installed] (z. B. 1.10 > 1.9). */
    fun isNewer(remote: String, installed: String): Boolean {
        val a = versionParts(remote)
        val b = versionParts(installed)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun versionParts(version: String): List<Int> =
        normalizeVersion(version).split('.').map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }

    /** Lädt die APK in den App-Zwischenspeicher. [onProgress] bekommt 0..100 (im Haupt-Thread). */
    suspend fun download(context: Context, release: Release, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val safeVersion = release.version.replace(Regex("[^0-9A-Za-z._-]"), "_")
            val target = File(dir, "DienstzeitTracker-$safeVersion.apk")
            val partial = File(dir, "download.part")

            val connection = URL(release.apkUrl).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", userAgent)
            try {
                val status = connection.responseCode
                if (status != HttpURLConnection.HTTP_OK) throw IOException("Download antwortet mit Status $status")
                val total = connection.contentLengthLong
                connection.inputStream.use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        var lastPercent = -1
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (total > 0) {
                                val percent = (done * 100 / total).toInt()
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    withContext(Dispatchers.Main) { onProgress(percent) }
                                }
                            }
                        }
                    }
                }
                if (total > 0 && partial.length() != total) throw IOException("Download unvollständig")
                if (target.exists()) target.delete()
                if (!partial.renameTo(target)) throw IOException("Datei konnte nicht gespeichert werden")

                // Ist es wirklich ein Paket dieser App? Sonst gar nicht erst den Dialog öffnen.
                val info = context.packageManager.getPackageArchiveInfo(target.absolutePath, 0)
                if (info?.packageName != context.packageName) {
                    target.delete()
                    throw IOException("Heruntergeladene Datei gehört nicht zu dieser App")
                }
                target
            } finally {
                connection.disconnect()
            }
        }

    /** Öffnet den Standard-Installationsdialog von Android für die geladene APK. */
    fun install(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
