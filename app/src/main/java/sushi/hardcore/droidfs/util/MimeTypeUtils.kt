package sushi.hardcore.droidfs.util

import android.webkit.MimeTypeMap
import java.io.File
import java.util.Locale

/**
 * MIME detection that is case-insensitive and has fallbacks for common
 * extensions which are not always present in Android's MimeTypeMap.
 */
object MimeTypeUtils {
    private val fallbackTypes = mapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "bmp" to "image/bmp",
        "heic" to "image/heic",
        "heif" to "image/heic",
        "avif" to "image/avif",
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "3gp" to "video/3gpp",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "ogg" to "audio/ogg",
        "opus" to "audio/ogg",
        "wav" to "audio/wav",
        "flac" to "audio/flac",
        "aac" to "audio/aac",
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "log" to "text/plain",
        "md" to "text/markdown",
        "markdown" to "text/markdown",
        "json" to "application/json",
        "xml" to "application/xml",
        "csv" to "text/csv",
        "html" to "text/html",
        "htm" to "text/html",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "apk" to "application/vnd.android.package-archive",
    )

    fun fromFileName(fileName: String, fallback: String = "*/*"): String {
        val extension = File(fileName).extension.lowercase(Locale.ROOT)
        if (extension.isEmpty()) return fallback
        val fromAndroid = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        if (!fromAndroid.isNullOrBlank() && fromAndroid != "application/octet-stream") {
            return fromAndroid
        }
        return fallbackTypes[extension] ?: fallback
    }
}
