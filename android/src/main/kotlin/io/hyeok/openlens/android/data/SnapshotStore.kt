package io.hyeok.openlens.android.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File

enum class MediaItemType { PHOTO, VIDEO, AUDIO, SNAPSHOT }

data class OpenLensMediaItem(
    val id: String,
    val displayName: String,
    val type: MediaItemType,
    val timestampMs: Long,
    val sizeBytes: Long,
    val localPath: String? = null,
    val mediaStoreUri: Uri? = null,
)

/**
 * Manages local BLE snapshots and shared gallery media saved via MediaStore
 * (`Pictures/OpenLens`, `Movies/OpenLens`, `Recordings/OpenLens` — visible in Gallery and My Files).
 */
class SnapshotStore(context: Context) {
    private val appContext = context.applicationContext

    fun snapshotDir(): File = appContext.getExternalFilesDir("snapshots") ?: appContext.filesDir

    fun importedDir(): File = File(appContext.getExternalFilesDir("imported") ?: appContext.filesDir, "glasses").apply {
        mkdirs()
    }

    fun saveSnapshotJpeg(bytes: ByteArray): File {
        val dir = snapshotDir().apply { mkdirs() }
        val file = File(dir, "snap_${System.currentTimeMillis()}.jpg")
        file.writeBytes(bytes)
        return file
    }

    /** Copies a local JPEG snapshot into shared gallery (`Pictures/OpenLens`). */
    fun copySnapshotToGallery(src: File): Uri? {
        val bytes = runCatching { src.readBytes() }.getOrNull() ?: return null
        return savePhotoToGallery(
            bytes = bytes,
            displayName = "OpenLens_${src.nameWithoutExtension.removePrefix("snap_")}.jpg"
        )
    }

    /** Saves a JPEG photo into shared gallery (`Pictures/OpenLens`) so Gallery & My Files show it. */
    fun savePhotoToGallery(bytes: ByteArray, displayName: String): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM_NAME")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = appContext.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out -> out.write(bytes) } ?: error("openOutputStream null")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }.onFailure {
        Log.w(TAG, "savePhotoToGallery failed ($displayName): ${it.message}")
    }.getOrNull()

    /** Saves an MP4 video into shared gallery (`Movies/OpenLens`) so Gallery & My Files show it. */
    fun saveVideoToGallery(srcFile: File, displayName: String): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$ALBUM_NAME")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = appContext.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { input -> input.copyTo(out) }
            } ?: error("openOutputStream null")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }.onFailure {
        Log.w(TAG, "saveVideoToGallery failed ($displayName): ${it.message}")
    }.getOrNull()

    /** Saves an audio recording into `Download/OpenLens` so My Files can browse it cleanly. */
    fun saveAudioToDownloads(srcFile: File, displayName: String, mimeType: String = "audio/ogg"): Uri? = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$ALBUM_NAME")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = appContext.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { out ->
                srcFile.inputStream().use { input -> input.copyTo(out) }
            } ?: error("openOutputStream null")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }.onFailure {
        Log.w(TAG, "saveAudioToDownloads failed ($displayName): ${it.message}")
    }.getOrNull()

    fun listSnapshots(): List<File> =
        snapshotDir().listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    /** Lists photos and videos saved in `Pictures/OpenLens` and `Movies/OpenLens` via MediaStore. */
    fun listGalleryMedia(): List<OpenLensMediaItem> {
        val items = mutableListOf<OpenLensMediaItem>()
        val resolver = appContext.contentResolver

        // Photos in Pictures/OpenLens
        runCatching {
            val projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.RELATIVE_PATH,
            )
            val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("%$ALBUM_NAME%")
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dateIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    items += OpenLensMediaItem(
                        id = "img_$id",
                        displayName = c.getString(nameIdx) ?: "photo_$id.jpg",
                        type = MediaItemType.PHOTO,
                        timestampMs = c.getLong(dateIdx) * 1000L,
                        sizeBytes = c.getLong(sizeIdx),
                        mediaStoreUri = uri,
                    )
                }
            }
        }

        // Videos in Movies/OpenLens
        runCatching {
            val projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DATE_MODIFIED,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.RELATIVE_PATH,
            )
            val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
            val args = arrayOf("%$ALBUM_NAME%")
            resolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                args,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val dateIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                while (c.moveToNext()) {
                    val id = c.getLong(idIdx)
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
                    items += OpenLensMediaItem(
                        id = "vid_$id",
                        displayName = c.getString(nameIdx) ?: "video_$id.mp4",
                        type = MediaItemType.VIDEO,
                        timestampMs = c.getLong(dateIdx) * 1000L,
                        sizeBytes = c.getLong(sizeIdx),
                        mediaStoreUri = uri,
                    )
                }
            }
        }

        return items.sortedByDescending { it.timestampMs }
    }

    /** Deletes selected local snapshot files and/or MediaStore gallery items owned by this app. */
    fun deleteItems(items: List<OpenLensMediaItem>): Int {
        var deleted = 0
        val resolver = appContext.contentResolver
        for (item in items) {
            val ok = when {
                item.mediaStoreUri != null -> runCatching {
                    resolver.delete(item.mediaStoreUri, null, null) > 0
                }.getOrDefault(false)
                item.localPath != null -> runCatching {
                    File(item.localPath).delete()
                }.getOrDefault(false)
                else -> false
            }
            if (ok) deleted++
        }
        return deleted
    }

    fun deleteSnapshotFiles(files: List<File>): Int {
        var deleted = 0
        for (f in files) {
            if (runCatching { f.delete() }.getOrDefault(false)) deleted++
        }
        return deleted
    }

    /** Deletes local snapshots older than [retentionDays], preserving files linked to saved notes. */
    fun pruneOldSnapshots(retentionDays: Int, protectedPaths: Set<String>): Int {
        if (retentionDays <= 0) return 0
        val cutoff = System.currentTimeMillis() - retentionDays * 86_400_000L
        var removed = 0
        snapshotDir().listFiles { f ->
            f.isFile && f.extension.equals("jpg", ignoreCase = true) &&
                f.lastModified() < cutoff && f.absolutePath !in protectedPaths
        }?.forEach { file ->
            if (file.delete()) removed++
        }
        if (removed > 0) Log.i(TAG, "Pruned $removed snapshot(s) older than $retentionDays day(s)")
        return removed
    }

    companion object {
        private const val TAG = "SnapshotStore"
        const val ALBUM_NAME = "OpenLens"
    }
}
