package sushi.hardcore.droidfs

import android.content.Context
import android.net.Uri
import android.os.StatFs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sushi.hardcore.droidfs.filesystems.CryfsVolume
import sushi.hardcore.droidfs.filesystems.EncryptedVolume
import sushi.hardcore.droidfs.filesystems.GocryptfsVolume
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipFile

/** Imports a raw encrypted-volume ZIP into a new folder. */
object VolumeZipImporter {

    enum class Error {
        OPEN_FAILED,
        INVALID_ZIP,
        NOT_A_VOLUME,
        ZIP_SLIP,
        NO_SPACE,
        TARGET_EXISTS,
        FAILED,
    }

    data class Result(
        val path: String? = null,
        val volumeType: Byte = -1,
        val error: Error? = null,
    )

    suspend fun importZip(
        context: Context,
        input: InputStream,
        targetDir: File,
        displayName: String,
    ): Result = withContext(Dispatchers.IO) {
        val cacheFile = File(
            ZipCacheCleaner.importDir(context),
            "import-${UUID.randomUUID()}.zip",
        )
        var importingDir: File? = null
        try {
            cacheFile.outputStream().use { output -> input.copyTo(output) }
            val zip = runCatching { ZipFile(cacheFile) }.getOrNull()
                ?: return@withContext Result(error = Error.INVALID_ZIP)
            zip.use {
                val entries = it.entries().toList()
                if (entries.isEmpty()) return@withContext Result(error = Error.INVALID_ZIP)
                entries.forEach { entry ->
                    if (entry.name.contains('\\') ||
                        entry.name.startsWith("/") ||
                        entry.name.split('/').any { part -> part == ".." }
                    ) {
                        return@withContext Result(error = Error.ZIP_SLIP)
                    }
                }
                val usefulEntries = entries.filterNot { entry ->
                    val name = entry.name
                    name.startsWith("__MACOSX/") ||
                        name.endsWith(".DS_Store") ||
                        name.endsWith("Thumbs.db")
                }
                if (usefulEntries.size > MAX_ENTRIES) {
                    return@withContext Result(error = Error.INVALID_ZIP)
                }
                val configs = usefulEntries.filter { entry ->
                    !entry.isDirectory &&
                        entry.size > 0 &&
                        isConfigName(File(entry.name).name)
                }
                if (configs.isEmpty()) return@withContext Result(error = Error.NOT_A_VOLUME)

                val rootConfig = configs.any { !it.name.contains('/') }
                val topLevel = usefulEntries.map { it.name.substringBefore('/') }.distinct()
                val prefix = if (rootConfig) {
                    ""
                } else {
                    if (topLevel.size != 1 ||
                        configs.any { !it.name.startsWith("${topLevel.first()}/") }
                    ) {
                        return@withContext Result(error = Error.NOT_A_VOLUME)
                    }
                    "${topLevel.first()}/"
                }

                val parent = targetDir.parentFile
                    ?: return@withContext Result(error = Error.FAILED)
                if (!parent.exists() && !parent.mkdirs()) {
                    return@withContext Result(error = Error.FAILED)
                }
                if (targetDir.exists()) {
                    return@withContext Result(error = Error.TARGET_EXISTS)
                }
                val requiredBytes = entries.sumOf { entry ->
                    if (entry.isDirectory) 0L else entry.size.coerceAtLeast(0L)
                }
                if (requiredBytes > MAX_TOTAL_UNPACKED_BYTES) {
                    return@withContext Result(error = Error.NO_SPACE)
                }
                val freeBytes = runCatching { StatFs(parent.path).availableBytes }.getOrDefault(0L)
                if (freeBytes in 1 until requiredBytes) {
                    return@withContext Result(error = Error.NO_SPACE)
                }

                val temp = File(parent, ".${targetDir.name}.importing-${System.currentTimeMillis()}")
                importingDir = temp
                temp.deleteRecursively()
                if (!temp.mkdirs()) return@withContext Result(error = Error.FAILED)
                val canonicalRoot = temp.canonicalPath

                var extractedConfig = false
                var actualExtractedBytes = 0L
                for (entry in usefulEntries) {
                    val relative = if (prefix.isEmpty()) {
                        entry.name
                    } else {
                        if (!entry.name.startsWith(prefix)) continue
                        entry.name.removePrefix(prefix)
                    }
                    if (relative.isEmpty() ||
                        relative.startsWith("__MACOSX/") ||
                        relative.endsWith(".DS_Store") ||
                        relative.endsWith("Thumbs.db")
                    ) {
                        continue
                    }
                    val outFile = File(temp, relative)
                    if (outFile.canonicalPath != canonicalRoot &&
                        !outFile.canonicalPath.startsWith(canonicalRoot + File.separator)
                    ) {
                        return@withContext Result(error = Error.ZIP_SLIP)
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        it.getInputStream(entry).use { entryInput ->
                            outFile.outputStream().use { entryOutput ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val read = entryInput.read(buffer)
                                    if (read <= 0) break
                                    entryOutput.write(buffer, 0, read)
                                    actualExtractedBytes += read
                                    if (actualExtractedBytes > MAX_TOTAL_UNPACKED_BYTES ||
                                        (freeBytes > 0 && actualExtractedBytes > freeBytes)
                                    ) {
                                        return@withContext Result(error = Error.NO_SPACE)
                                    }
                                }
                            }
                        }
                        if (isConfigName(outFile.name) && outFile.length() > 0) {
                            extractedConfig = true
                        }
                    }
                }

                if (!extractedConfig) return@withContext Result(error = Error.NOT_A_VOLUME)
                val volumeType = EncryptedVolume.getVolumeType(temp.path)
                if (volumeType < 0) return@withContext Result(error = Error.NOT_A_VOLUME)
                if (targetDir.exists() || !temp.renameTo(targetDir)) {
                    return@withContext Result(error = Error.FAILED)
                }
                importingDir = null
                return@withContext Result(path = targetDir.path, volumeType = volumeType)
            }
        } catch (_: Exception) {
            Result(error = Error.FAILED)
        } finally {
            importingDir?.deleteRecursively()
            cacheFile.delete()
        }
    }

    suspend fun importUri(
        context: Context,
        uri: Uri,
        targetDir: File,
        displayName: String,
    ): Result {
        val input = context.contentResolver.openInputStream(uri)
            ?: return Result(error = Error.OPEN_FAILED)
        return input.use { importZip(context, it, targetDir, displayName) }
    }

    private const val MAX_ENTRIES = 100_000
    private const val MAX_TOTAL_UNPACKED_BYTES = 32L * 1024 * 1024 * 1024

    private fun isConfigName(name: String): Boolean {
        return name == GocryptfsVolume.CONFIG_FILE_NAME ||
            name == CryfsVolume.CONFIG_FILE_NAME
    }

    private fun <T> java.util.Enumeration<T>.toList(): List<T> {
        val result = mutableListOf<T>()
        while (hasMoreElements()) result.add(nextElement())
        return result
    }
}
