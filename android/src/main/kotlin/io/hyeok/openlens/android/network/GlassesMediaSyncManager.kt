package io.hyeok.openlens.android.network

import android.content.Context
import android.util.Log
import io.hyeok.openlens.android.data.SnapshotStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class MediaSyncProgress(
    val running: Boolean = false,
    val phase: String = "",
    val current: Int = 0,
    val total: Int = 0,
    val importedCount: Int = 0,
    val failedCount: Int = 0,
)

/**
 * Downloads photos, videos, and audio recordings stored on the glasses over Wi-Fi Direct P2P
 * (`http://<glassesIp>/files/media.config` + `/files/<name>`) and saves them directly into
 * Android MediaStore (`Pictures/OpenLens`, `Movies/OpenLens`, `Download/OpenLens`) so they
 * immediately appear in Gallery and My Files.
 */
class GlassesMediaSyncManager(
    context: Context,
    private val snapshotStore: SnapshotStore,
) {
    private val appContext = context.applicationContext
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun downloadAllFromServer(
        glassesIp: String,
        onProgress: (MediaSyncProgress) -> Unit,
    ): MediaSyncProgress = withContext(Dispatchers.IO) {
        if (!glassesIp.matches(Regex("^192\\.168\\.(49|0)\\.\\d{1,3}$"))) {
            return@withContext MediaSyncProgress(
                running = false,
                phase = "안경 로컬 주소가 올바르지 않아요"
            )
        }
        val baseUrl = "http://$glassesIp/files"
        onProgress(MediaSyncProgress(running = true, phase = "안경 파일 목록 조회 중 ($glassesIp)..."))

        val fileNames = fetchMediaManifestWithRetry("$baseUrl/media.config")
        if (fileNames == null) {
            return@withContext MediaSyncProgress(
                running = false,
                phase = "안경 파일 서버($glassesIp)에 연결하지 못했습니다"
            )
        }
        if (fileNames.isEmpty()) {
            return@withContext MediaSyncProgress(
                running = false,
                phase = "안경에 새로 가져올 파일이 없습니다"
            )
        }

        val total = fileNames.size
        var imported = 0
        var failed = 0
        val tempDir = File(appContext.cacheDir, "media_sync_tmp").apply { mkdirs() }

        for ((index, rawName) in fileNames.withIndex()) {
            val fileName = rawName.trim()
            if (fileName.isEmpty()) continue
            onProgress(
                MediaSyncProgress(
                    running = true,
                    phase = "가져오는 중 (${index + 1}/$total): $fileName",
                    current = index + 1,
                    total = total,
                    importedCount = imported,
                    failedCount = failed,
                )
            )
            val ok = downloadAndSaveOne(baseUrl, fileName, tempDir)
            if (ok) imported++ else failed++
        }

        tempDir.listFiles()?.forEach { runCatching { it.delete() } }

        val summary = when {
            failed == 0 -> "${imported}개 파일을 갤러리(OpenLens)에 저장했습니다"
            imported > 0 -> "${imported}개 저장 완료, ${failed}개 실패"
            else -> "파일 가져오기에 실패했습니다 (${failed}개)"
        }
        val finalState = MediaSyncProgress(
            running = false,
            phase = summary,
            current = total,
            total = total,
            importedCount = imported,
            failedCount = failed,
        )
        onProgress(finalState)
        finalState
    }

    private suspend fun fetchMediaManifestWithRetry(url: String): List<String>? {
        repeat(5) { attempt ->
            runCatching {
                val req = Request.Builder().url(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body?.string().orEmpty()
                        val lines = body.lineSequence()
                            .map { it.trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("#") }
                            .toList()
                        Log.i(TAG, "Manifest loaded (${lines.size} items) on attempt ${attempt + 1}")
                        return lines
                    }
                    Log.w(TAG, "Manifest HTTP ${resp.code} on attempt ${attempt + 1}")
                }
            }.onFailure { e ->
                Log.w(TAG, "Manifest fetch attempt ${attempt + 1} failed: ${e.message}")
            }
            delay(1_000L)
        }
        return null
    }

    private fun downloadAndSaveOne(baseUrl: String, fileName: String, tempDir: File): Boolean {
        val safeName = File(fileName).name
        if (safeName.isBlank() || safeName != fileName || safeName.contains("..") || safeName.contains('/') || safeName.contains('\\')) {
            Log.w(TAG, "Skipping unsafe media filename: $fileName")
            return false
        }
        val url = "$baseUrl/$safeName"
        val ext = safeName.substringAfterLast('.', "").lowercase()
        val displayName = if (safeName.startsWith("OpenLens_", ignoreCase = true)) {
            safeName
        } else {
            "OpenLens_$safeName"
        }

        return runCatching {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Download failed HTTP ${resp.code}: $url")
                    return false
                }
                val body = resp.body ?: return false
                when (ext) {
                    "jpg", "jpeg" -> {
                        val bytes = body.bytes()
                        val uri = snapshotStore.savePhotoToGallery(bytes, displayName)
                        Log.i(TAG, "Saved photo $displayName (${bytes.size}B) -> $uri")
                        uri != null
                    }
                    "mp4", "mov" -> {
                        val tmp = File(tempDir, fileName)
                        body.byteStream().use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        }
                        val uri = snapshotStore.saveVideoToGallery(tmp, displayName)
                        Log.i(TAG, "Saved video $displayName (${tmp.length()}B) -> $uri")
                        runCatching { tmp.delete() }
                        uri != null
                    }
                    "opus", "wav", "m4a", "mp3" -> {
                        val tmp = File(tempDir, fileName)
                        body.byteStream().use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        }
                        val mime = when (ext) {
                            "wav" -> "audio/wav"
                            "m4a" -> "audio/mp4"
                            "mp3" -> "audio/mpeg"
                            else -> "audio/ogg"
                        }
                        val uri = snapshotStore.saveAudioToDownloads(tmp, displayName, mime)
                        Log.i(TAG, "Saved audio $displayName (${tmp.length()}B) -> $uri")
                        runCatching { tmp.delete() }
                        uri != null
                    }
                    else -> {
                        val tmp = File(tempDir, fileName)
                        body.byteStream().use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        }
                        val uri = snapshotStore.saveAudioToDownloads(tmp, displayName, "application/octet-stream")
                        runCatching { tmp.delete() }
                        uri != null
                    }
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Error downloading $fileName: ${e.message}")
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "GlassesMediaSync"
    }
}
