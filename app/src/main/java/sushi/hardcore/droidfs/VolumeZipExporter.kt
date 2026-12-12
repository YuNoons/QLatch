package sushi.hardcore.droidfs

import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.documentfile.provider.DocumentFile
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
        NO_SPACE,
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
        val parent = destination.parentFile ?: return Result(Error.CREATE_FAILED)
        if (!parent.exists() && !parent.mkdirs()) {
            return Result(Error.CREATE_FAILED)
        }
        val estimated = estimateSize(context, volume, filesDir)
        if (estimated > 0) {
            val available = runCatching { StatFs(parent.path).availableBytes }.getOrDefault(0L)
            if (available > 0 && available < (estimated * 11) / 10) {
                return Result(Error.NO_SPACE)
            }
        }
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

    private fun estimateSize(context: Context, volume: VolumeData, filesDir: String): Long {
        val rawPath = volume.getFullPath(filesDir)
        return if (rawPath.startsWith("content://", ignoreCase = true)) {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(rawPath)) ?: return 0L
            fun sizeOf(document: DocumentFile): Long {
                return if (document.isDirectory) {
                    document.listFiles().sumOf { child -> sizeOf(child) }
                } else {
                    document.length()
                }
            }
            sizeOf(root)
        } else {
            val root = File(rawPath)
            fun sizeOf(file: File): Long {
                return if (file.isDirectory) {
                    file.listFiles()?.sumOf { child -> sizeOf(child) } ?: 0L
                } else {
                    file.length()
                }
            }
            sizeOf(root)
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
