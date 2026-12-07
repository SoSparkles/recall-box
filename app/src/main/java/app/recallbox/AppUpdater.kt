package app.recallbox

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class ReleaseUpdateInfo(
    val tagName: String,
    val apkName: String,
    val apkUrl: String,
    val sha256Url: String?,
    val notes: String
)

object AppUpdater {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/SoSparkles/recall-box/releases/latest"

    fun currentVersionName(): String = BuildConfig.VERSION_NAME

    suspend fun checkForUpdate(): ReleaseUpdateInfo? = withContext(Dispatchers.IO) {
        val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "RecallBox-Android")
        }

        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            if (code == 404) return@withContext null
            throw IllegalStateException("Impossibile verificare aggiornamenti (HTTP $code)")
        }

        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        conn.disconnect()

        val json = JSONObject(body)
        if (json.optBoolean("draft", false)) return@withContext null

        val tagName = json.optString("tag_name", "").trim()
        if (tagName.isEmpty() || !isNewerVersion(tagName, currentVersionName())) {
            return@withContext null
        }

        val assets = json.optJSONArray("assets") ?: return@withContext null
        var apkName = ""
        var apkUrl = ""
        var shaUrl: String? = null

        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("https://")) {
                apkName = name
                apkUrl = url
            } else if (name == "SHA256SUMS.txt" && url.startsWith("https://")) {
                shaUrl = url
            }
        }

        if (apkUrl.isEmpty()) return@withContext null

        ReleaseUpdateInfo(
            tagName = tagName,
            apkName = apkName,
            apkUrl = apkUrl,
            sha256Url = shaUrl,
            notes = json.optString("body", "").trim().take(500)
        )
    }

    suspend fun downloadAndInstall(
        context: Context,
        update: ReleaseUpdateInfo,
        onProgress: (Float) -> Unit
    ) {
        val apkFile = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val target = File(dir, "RecallBox-update.apk")

            val conn = (URL(update.apkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "RecallBox-Android")
            }

            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                throw IllegalStateException("Download APK fallito (HTTP ${conn.responseCode})")
            }

            val totalBytes = conn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L

            conn.inputStream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0L) {
                            onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            conn.disconnect()

            if (update.sha256Url != null) {
                val expectedHash = fetchExpectedSha256(update.sha256Url, update.apkName)
                if (expectedHash != null) {
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                        target.delete()
                        throw IllegalStateException("Verifica SHA-256 fallita: file corrotto.")
                    }
                }
            }

            target
        }

        launchInstaller(context, apkFile)
    }

    private fun fetchExpectedSha256(shaUrl: String, apkName: String): String? {
        return runCatching {
            val conn = (URL(shaUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                setRequestProperty("User-Agent", "RecallBox-Android")
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()
            text.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.endsWith(apkName) }
                ?.split(Regex("\\s+"))
                ?.firstOrNull()
                ?.takeIf { it.length == 64 }
        }.getOrNull()
    }

    private fun launchInstaller(context: Context, apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            throw IllegalStateException("Consenti 'Installa app sconosciute' per RecallBox e premi di nuovo Aggiorna.")
        }

        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
    }

    fun isNewerVersion(remoteTag: String, localVersion: String): Boolean {
        val cleanRemote = remoteTag.trim().removePrefix("v").removePrefix("V")
        val cleanLocal = localVersion.trim().removePrefix("v").removePrefix("V").removeSuffix("-debug")

        val remoteSplit = cleanRemote.split("-", limit = 2)
        val localSplit = cleanLocal.split("-", limit = 2)

        val remoteParts = remoteSplit[0].split(".").map { it.toIntOrNull() ?: 0 }
        val localParts = localSplit[0].split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(remoteParts.size, localParts.size)

        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }

        val remotePre = remoteSplit.getOrNull(1)
        val localPre = localSplit.getOrNull(1)
        return when {
            remotePre == null && localPre != null -> true
            remotePre != null && localPre == null -> false
            remotePre != null && localPre != null -> remotePre > localPre
            else -> false
        }
    }
}