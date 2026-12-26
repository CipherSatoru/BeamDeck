package com.beamdeck.app.cast

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.beamdeck.app.net.CastMediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LocalMediaEntry(
    val uri: Uri,
    val title: String,
    val fileName: String,
    val mimeType: String,
    val mediaType: CastMediaType,
    val sizeBytes: Long,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0
) {
    val resolutionLabel: String?
        get() = when {
            height >= 2000 || width >= 3800 -> "4K"
            height >= 1000 -> "1080p"
            height >= 700 -> "720p"
            height > 0 -> "${height}p"
            else -> null
        }

    val readableSize: String
        get() = when {
            sizeBytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(sizeBytes / (1024.0 * 1024.0 * 1024.0))
            sizeBytes >= 1024L * 1024L -> "%.0f MB".format(sizeBytes / (1024.0 * 1024.0))
            sizeBytes >= 1024L -> "%.0f KB".format(sizeBytes / 1024.0)
            sizeBytes > 0L -> "$sizeBytes B"
            else -> ""
        }
}

object PhoneMediaRepository {

    suspend fun loadVideos(context: Context): List<LocalMediaEntry> = withContext(Dispatchers.IO) {
        val result = ArrayList<LocalMediaEntry>()
        val uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${MediaStore.Video.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = c.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME)
                val mimeCol = c.getColumnIndex(MediaStore.Video.Media.MIME_TYPE)
                val sizeCol = c.getColumnIndex(MediaStore.Video.Media.SIZE)
                val durCol = c.getColumnIndex(MediaStore.Video.Media.DURATION)
                val wCol = c.getColumnIndex(MediaStore.Video.Media.WIDTH)
                val hCol = c.getColumnIndex(MediaStore.Video.Media.HEIGHT)

                var count = 0
                while (c.moveToNext() && count < 120) {
                    val id = c.getLong(idCol)
                    val fileName = if (nameCol >= 0) c.getString(nameCol).orEmpty() else "Video"
                    val title = fileName.substringBeforeLast('.').ifBlank { "Video" }
                    val mime = if (mimeCol >= 0) c.getString(mimeCol).orEmpty() else "video/mp4"
                    result.add(
                        LocalMediaEntry(
                            uri = ContentUris.withAppendedId(uri, id),
                            title = title,
                            fileName = fileName.ifBlank { "video.mp4" },
                            mimeType = mime.ifBlank { "video/mp4" },
                            mediaType = CastMediaType.VIDEO,
                            sizeBytes = if (sizeCol >= 0) c.getLong(sizeCol) else 0L,
                            durationMs = if (durCol >= 0) c.getLong(durCol) else 0L,
                            width = if (wCol >= 0) c.getInt(wCol) else 0,
                            height = if (hCol >= 0) c.getInt(hCol) else 0
                        )
                    )
                    count++
                }
            }
        }
        result
    }

    suspend fun loadPhotos(context: Context): List<LocalMediaEntry> = withContext(Dispatchers.IO) {
        val result = ArrayList<LocalMediaEntry>()
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val mimeCol = c.getColumnIndex(MediaStore.Images.Media.MIME_TYPE)
                val sizeCol = c.getColumnIndex(MediaStore.Images.Media.SIZE)
                val wCol = c.getColumnIndex(MediaStore.Images.Media.WIDTH)
                val hCol = c.getColumnIndex(MediaStore.Images.Media.HEIGHT)

                var count = 0
                while (c.moveToNext() && count < 120) {
                    val id = c.getLong(idCol)
                    val fileName = if (nameCol >= 0) c.getString(nameCol).orEmpty() else "Photo"
                    result.add(
                        LocalMediaEntry(
                            uri = ContentUris.withAppendedId(uri, id),
                            title = fileName.substringBeforeLast('.').ifBlank { "Photo" },
                            fileName = fileName.ifBlank { "photo.jpg" },
                            mimeType = (if (mimeCol >= 0) c.getString(mimeCol) else null) ?: "image/jpeg",
                            mediaType = CastMediaType.PHOTO,
                            sizeBytes = if (sizeCol >= 0) c.getLong(sizeCol) else 0L,
                            width = if (wCol >= 0) c.getInt(wCol) else 0,
                            height = if (hCol >= 0) c.getInt(hCol) else 0
                        )
                    )
                    count++
                }
            }
        }
        result
    }

    suspend fun loadAudio(context: Context): List<LocalMediaEntry> = withContext(Dispatchers.IO) {
        val result = ArrayList<LocalMediaEntry>()
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DURATION
        )
        runCatching {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val titleCol = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val mimeCol = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val sizeCol = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val durCol = c.getColumnIndex(MediaStore.Audio.Media.DURATION)

                var count = 0
                while (c.moveToNext() && count < 120) {
                    val id = c.getLong(idCol)
                    val fileName = if (nameCol >= 0) c.getString(nameCol).orEmpty() else "Audio"
                    val title = (if (titleCol >= 0) c.getString(titleCol) else null)
                        ?.takeIf { it.isNotBlank() } ?: fileName.substringBeforeLast('.')
                    result.add(
                        LocalMediaEntry(
                            uri = ContentUris.withAppendedId(uri, id),
                            title = title.ifBlank { "Audio" },
                            fileName = fileName.ifBlank { "audio.mp3" },
                            mimeType = (if (mimeCol >= 0) c.getString(mimeCol) else null) ?: "audio/mpeg",
                            mediaType = CastMediaType.AUDIO,
                            sizeBytes = if (sizeCol >= 0) c.getLong(sizeCol) else 0L,
                            durationMs = if (durCol >= 0) c.getLong(durCol) else 0L
                        )
                    )
                    count++
                }
            }
        }
        result
    }

    fun inspectPickedUri(context: Context, uri: Uri, forcedType: CastMediaType? = null): LocalMediaEntry {
        var fileName = "shared_file"
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) fileName = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        val mime = context.contentResolver.getType(uri) ?: guessMimeFromName(fileName)
        val type = forcedType ?: when {
            mime.startsWith("video/") -> CastMediaType.VIDEO
            mime.startsWith("image/") -> CastMediaType.PHOTO
            mime.startsWith("audio/") -> CastMediaType.AUDIO
            else -> CastMediaType.APK_FILE
        }
        return LocalMediaEntry(
            uri = uri,
            title = fileName.substringBeforeLast('.').ifBlank { fileName },
            fileName = fileName,
            mimeType = mime,
            mediaType = type,
            sizeBytes = size
        )
    }

    private fun guessMimeFromName(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
            lower.endsWith(".mkv") -> "video/x-matroska"
            lower.endsWith(".webm") -> "video/webm"
            lower.endsWith(".mov") -> "video/quicktime"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".flac") -> "audio/flac"
            lower.endsWith(".wav") -> "audio/wav"
            lower.endsWith(".apk") -> "application/vnd.android.package-archive"
            else -> "application/octet-stream"
        }
    }
}
