package io.hyeok.openlens.android.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import io.hyeok.openlens.BuildConfig
import io.hyeok.openlens.core.update.AppVersionComparator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class ReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data class UpToDate(val latestTag: String?) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

/**
 * Lightweight Obtainium-style in-app updater backed directly by GitHub Releases.
 * Checks `/releases/latest`, downloads the `.apk` asset with live progress into `cacheDir/updates/`,
 * and hands it off to Android's package installer via `FileProvider`.
 */
object AppUpdater {
    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/hyeok-yoo/openlens-glasses/releases/latest"
    private const val UPDATES_SUBDIR = "updates"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun checkLatestRelease(
        currentVersion: String = BuildConfig.VERSION_NAME,
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(LATEST_RELEASE_URL)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "OpenLens-Android/$currentVersion")
            .get()
            .build()
        runCatching {
            client.newCall(req).execute().use { resp ->
                if (resp.code == 404) {
                    // Repository has no published release yet.
                    return@withContext UpdateCheckResult.UpToDate(latestTag = null)
                }
                if (!resp.isSuccessful) {
                    return@withContext UpdateCheckResult.Error("GitHub HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                val root = Json.parseToJsonElement(body) as? JsonObject
                    ?: return@withContext UpdateCheckResult.Error("Invalid GitHub response")
                if (root.bool("draft") == true) {
                    return@withContext UpdateCheckResult.UpToDate(latestTag = null)
                }
                val tag = root.str("tag_name").orEmpty()
                if (tag.isBlank()) {
                    return@withContext UpdateCheckResult.UpToDate(latestTag = null)
                }
                if (!AppVersionComparator.isNewer(tag, currentVersion)) {
                    return@withContext UpdateCheckResult.UpToDate(latestTag = tag)
                }
                val apkAsset = findApkAsset(root["assets"] as? JsonArray)
                    ?: return@withContext UpdateCheckResult.Error("No APK asset attached to $tag")
                val info = ReleaseInfo(
                    tagName = tag,
                    title = root.str("name").orEmpty().ifBlank { tag },
                    notes = root.str("body").orEmpty().trim(),
                    htmlUrl = root.str("html_url").orEmpty()
                        .ifBlank { "https://github.com/hyeok-yoo/openlens-glasses/releases/tag/$tag" },
                    apkName = apkAsset.str("name").orEmpty().ifBlank { "OpenLens-$tag.apk" },
                    apkDownloadUrl = apkAsset.str("browser_download_url").orEmpty(),
                    apkSizeBytes = apkAsset.lng("size") ?: -1L,
                )
                if (info.apkDownloadUrl.isBlank()) {
                    return@withContext UpdateCheckResult.Error("Missing APK download URL for $tag")
                }
                UpdateCheckResult.UpdateAvailable(info)
            }
        }.getOrElse { e ->
            UpdateCheckResult.Error(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Streams the APK into `cacheDir/updates/` and reports `(downloadedBytes, totalBytes)` progress.
     */
    suspend fun downloadApk(
        context: Context,
        release: ReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, UPDATES_SUBDIR).apply { mkdirs() }
        // Clean stale APKs from older update attempts before downloading a new one.
        dir.listFiles()?.forEach { runCatching { it.delete() } }

        val safeName = release.apkName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
        val partFile = File(dir, "$safeName.part")
        val targetFile = File(dir, safeName)

        val req = Request.Builder()
            .url(release.apkDownloadUrl)
            .header("User-Agent", "OpenLens-Android/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Download failed: HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty APK response")
            val total = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
            var downloaded = 0L
            var lastReported = 0L

            body.byteStream().use { input ->
                partFile.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (!coroutineContext.isActive) {
                            partFile.delete()
                            throw IOException("Download cancelled")
                        }
                        val read = input.read(buf)
                        if (read == -1) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (downloaded - lastReported >= 64 * 1024L || (total > 0 && downloaded >= total)) {
                            lastReported = downloaded
                            onProgress(downloaded, total)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(downloaded, if (total > 0) total else downloaded)
        }

        if (targetFile.exists()) targetFile.delete()
        if (!partFile.renameTo(targetFile)) {
            partFile.copyTo(targetFile, overwrite = true)
            partFile.delete()
        }
        targetFile
    }

    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun findApkAsset(assets: JsonArray?): JsonObject? {
        val items = assets?.mapNotNull { it as? JsonObject }.orEmpty()
        return items.firstOrNull {
            it.str("name")?.endsWith(".apk", ignoreCase = true) == true
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.lng(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull
}
