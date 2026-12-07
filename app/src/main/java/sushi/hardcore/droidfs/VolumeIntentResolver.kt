package sushi.hardcore.droidfs

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.util.Log
import sushi.hardcore.droidfs.filesystems.CryfsVolume
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.filesystems.GocryptfsVolume
import sushi.hardcore.droidfs.util.PathUtils
import java.io.File
import java.net.URLDecoder

/**
 * Resolves an incoming Android [android.content.Intent.ACTION_VIEW] URI pointing to a volume
 * config file (`gocryptfs.conf`, `cryfs.config`), a QLatch marker file (`*.qlatch`),
 * or any file inside a volume directory into the matching [VolumeData].
 *
 * Works across `file://`, SAF `content://com.android.externalstorage.documents/...`,
 * third-party FileProvider URIs, and opaque content URIs (via `.qlatch` marker content).
 */
object VolumeIntentResolver {

    private const val TAG = "VolumeIntentResolver"
    const val MARKER_FILE_NAME = "open.qlatch"
    private const val MARKER_HEADER = "qlatch-volume-marker=1"

    data class ResolvedVolume(
        val volumeData: VolumeData,
        val isSavedInDb: Boolean,
    )

    /**
     * Writes a lightweight `.qlatch` marker file into an external volume directory so tapping it
     * in any Android file manager reliably launches unlock for this exact volume—even through
     * opaque `content://` URIs on Android 11–16.
     */
    fun createMarkerFile(volume: VolumeData, filesDir: String): File? {
        if (volume.isHidden) return null
        val dir = File(volume.getFullPath(filesDir))
        if (!dir.isDirectory || !dir.canWrite()) return null
        return try {
            val markerFile = File(dir, MARKER_FILE_NAME)
            val content = buildString {
                appendLine(MARKER_HEADER)
                appendLine("uuid=${volume.uuid}")
                appendLine("path=${volume.name}")
                appendLine("name=${volume.shortName}")
            }
            markerFile.writeText(content, Charsets.UTF_8)
            markerFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create marker file", e)
            null
        }
    }

    fun resolve(context: Context, uri: Uri, volumeDatabase: VolumeDatabase): ResolvedVolume? {
        val savedVolumes = volumeDatabase.getVolumes()
        val displayName = PathUtils.getFilenameFromURI(context, uri)?.lowercase() ?: ""

        // Strategy 1: If this is a .qlatch marker file, read uuid/path directly from its InputStream.
        // This works even when a file manager provides a completely opaque content:// URI.
        if (displayName.endsWith(".qlatch") || uri.toString().lowercase().contains(".qlatch")) {
            resolveFromMarkerStream(context, uri, savedVolumes)?.let { return it }
        }

        // Strategy 2: Resolve physical filesystem path from URI (file://, SAF, or FileProvider path).
        val resolvedFilePath = extractFilePath(context, uri)
        if (resolvedFilePath != null) {
            val file = File(resolvedFilePath)
            val candidateDir = if (file.isDirectory) file else file.parentFile
            if (candidateDir != null) {
                resolveDirectoryToVolume(candidateDir, savedVolumes)?.let { return it }
            }
        }

        // Strategy 3: Match against saved volume names/paths if URI encodes the folder name
        val decodedUri = runCatching { URLDecoder.decode(uri.toString(), "UTF-8") }.getOrDefault(uri.toString())
        val isVolumeMarkerName = isRecognizedVolumeFileName(displayName) ||
            decodedUri.contains(GocryptfsVolume.CONFIG_FILE_NAME, ignoreCase = true) ||
            decodedUri.contains(CryfsVolume.CONFIG_FILE_NAME, ignoreCase = true) ||
            decodedUri.contains(".qlatch", ignoreCase = true)

        if (isVolumeMarkerName) {
            savedVolumes.firstOrNull { !it.isHidden && decodedUri.contains(it.name, ignoreCase = true) }
                ?.let { return ResolvedVolume(it, true) }

            val matchingByShortName = savedVolumes.filter {
                !it.isHidden && it.shortName.isNotEmpty() && decodedUri.contains("/${it.shortName}/", ignoreCase = true)
            }
            if (matchingByShortName.size == 1) {
                return ResolvedVolume(matchingByShortName.first(), true)
            }
        }

        return null
    }

    fun isRecognizedVolumeFileName(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower == GocryptfsVolume.CONFIG_FILE_NAME ||
            lower == CryfsVolume.CONFIG_FILE_NAME ||
            lower.endsWith(".qlatch")
    }

    private fun resolveFromMarkerStream(
        context: Context,
        uri: Uri,
        savedVolumes: List<VolumeData>,
    ): ResolvedVolume? {
        return try {
            val lines = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use {
                it.readLines().take(16)
            } ?: return null

            var uuid: String? = null
            var path: String? = null
            for (line in lines) {
                when {
                    line.startsWith("uuid=") -> uuid = line.substringAfter("uuid=").trim()
                    line.startsWith("path=") -> path = line.substringAfter("path=").trim()
                }
            }

            if (!uuid.isNullOrEmpty()) {
                savedVolumes.firstOrNull { it.uuid == uuid }?.let {
                    return ResolvedVolume(it, true)
                }
            }
            if (!path.isNullOrEmpty()) {
                resolveDirectoryToVolume(File(path), savedVolumes)?.let { return it }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read marker stream from $uri", e)
            null
        }
    }

    private fun resolveDirectoryToVolume(
        dir: File,
        savedVolumes: List<VolumeData>,
    ): ResolvedVolume? {
        val normalizedDir = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)

        // Exact match with a saved external volume
        savedVolumes.firstOrNull { saved ->
            !saved.isHidden && runCatching { File(saved.name).canonicalPath }.getOrDefault(saved.name) == normalizedDir
        }?.let { return ResolvedVolume(it, true) }

        // Check if directory itself is a valid gocryptfs/CryFS volume even if not yet saved
        val volumeType = EncryptedVolume.getVolumeType(normalizedDir)
        if (volumeType >= 0) {
            val unsaved = VolumeData(
                uuid = VolumeData.newUuid(),
                name = normalizedDir,
                isHidden = false,
                type = volumeType,
            )
            return ResolvedVolume(unsaved, false)
        }

        // Also check parent directory in case user tapped a nested file inside a saved volume
        savedVolumes.firstOrNull { saved ->
            !saved.isHidden && PathUtils.isChildOf(
                normalizedDir,
                runCatching { File(saved.name).canonicalPath }.getOrDefault(saved.name)
            )
        }?.let { return ResolvedVolume(it, true) }

        return null
    }

    /**
     * Public wrapper used by the "Select file" flow to resolve a picked
     * file to a real filesystem path (also handles third-party FileProvider URIs).
     */
    fun resolveFilePath(context: Context, uri: Uri): String? = extractFilePath(context, uri)

    /**
     * Best-effort extraction of an absolute filesystem path from `file://`, SAF `content://`,
     * and common third-party FileProvider URIs without crashing on any Android version.
     */
    private fun extractFilePath(context: Context, uri: Uri): String? {
        if ("file".equals(uri.scheme, ignoreCase = true)) {
            return uri.path
        }
        if (!"content".equals(uri.scheme, ignoreCase = true)) {
            return null
        }

        // 1. Standard SAF ExternalStorageProvider document URI
        try {
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val docId = DocumentsContract.getDocumentId(uri)
                if (docId.contains(":")) {
                    val split = docId.split(":", limit = 2)
                    val volumeId = split[0]
                    val relPath = split.getOrElse(1) { "" }
                    val volumeRoot = PathUtils.resolveStorageVolumePath(volumeId, context)
                    if (volumeRoot != null) {
                        val candidate = if (relPath.isNotEmpty()) PathUtils.pathJoin(volumeRoot, relPath) else volumeRoot
                        if (File(candidate).exists()) return candidate
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "SAF docId resolution skipped for $uri: ${e.message}")
        }

        // 2. Common FileProvider path heuristics (MiXplorer, Solid Explorer, Total Commander, Samsung, etc.)
        val rawPath = runCatching { URLDecoder.decode(uri.path ?: "", "UTF-8") }.getOrDefault(uri.path ?: "")
        if (rawPath.isNotEmpty()) {
            val directMarkers = listOf("/storage/emulated/", "/storage/", "/sdcard/", "/mnt/")
            for (marker in directMarkers) {
                val idx = rawPath.indexOf(marker)
                if (idx >= 0) {
                    val candidate = rawPath.substring(idx)
                    if (File(candidate).exists()) return candidate
                }
            }

            // Strip common FileProvider prefixes like /external_files/, /external_storage_root/, /root/
            val externalRoot = Environment.getExternalStorageDirectory().path
            val prefixes = listOf(
                "/external_files/",
                "/external_storage_root/",
                "/external/",
                "/root/",
                "/document/primary:",
            )
            for (prefix in prefixes) {
                val idx = rawPath.indexOf(prefix)
                if (idx >= 0) {
                    val rel = rawPath.substring(idx + prefix.length).trimStart('/')
                    val candidate = PathUtils.pathJoin(externalRoot, rel)
                    if (File(candidate).exists()) return candidate
                }
            }
        }

        return null
    }
}
