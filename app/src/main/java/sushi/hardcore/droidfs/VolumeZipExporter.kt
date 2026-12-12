package sushi.hardcore.droidfs

import android.content.Context
import android.net.Uri
import sushi.hardcore.droidfs.util.ZipUtils
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/** Streams only the raw encrypted volume files into a ZIP archive. */
object VolumeZipExporter {

    enum class Error {
        CREATE_FAILED,
        WRITE_FAILED,
        NOT_A_VOLUME,
        VERIFY_FAILED,
    }

    data class Result(
        val error: Error? = null,
        val stats: ZipUtils.ZipStats? = null,
    ) {
        val isSuccess: Boolean get() = error == null
    }

    fun exportToStream(
        context: Context,
        volume: VolumeData,
        filesDir: String,
        output: OutputStream,
    ): Result {
        val rawPath = volume.getFullPath(filesDir)
        val stats = if (rawPath.startsWith("content://", ignoreCase = true)) {
            ZipUtils.zipDocumentTreeToStream(context, Uri.parse(rawPath), output)
        } else {
            val source = File(rawPath)
            if (!source.isDirectory || !source.canRead()) {
                return Result(Error.NOT_A_VOLUME)
            }
            ZipUtils.zipFileTreeToStream(source, output)
        } ?: return Result(Error.WRITE_FAILED)

        if (!stats.hasVolumeConfig || stats.fileCount == 0) {
            return Result(Error.NOT_A_VOLUME, stats)
        }
        return Result(stats = stats)
    }

    fun exportToFile(
        context: Context,
        volume: VolumeData,
        filesDir: String,
        destination: File,
    ): Result {
        destination.parentFile?.mkdirs()
        var succeeded = false
        try {
            FileOutputStream(destination).use { output ->
                val result = exportToStream(context, volume, filesDir, output)
                if (!result.isSuccess) return result
            }
            val verified = ZipUtils.validateZipFile(destination)
                ?: return Result(Error.VERIFY_FAILED)
            if (!verified.hasVolumeConfig || verified.fileCount == 0) {
                return Result(Error.VERIFY_FAILED, verified)
            }
            succeeded = true
            return Result(stats = verified)
        } catch (_: Exception) {
            return Result(Error.WRITE_FAILED)
        } finally {
            if (!succeeded) {
                runCatching { destination.delete() }
            }
        }
    }

    fun verifyOutputUri(context: Context, uri: Uri): ZipUtils.ZipStats? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipUtils.validateZipStream(input)
            }
        }.getOrNull()
    }
}
